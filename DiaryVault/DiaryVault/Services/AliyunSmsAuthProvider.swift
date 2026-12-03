import Foundation
import FirebaseAuth
import FirebaseCore
import FirebaseFunctions

/// Mainland +86 SMS OTP via Cloud Functions → Aliyun Dysmsapi (server-side keys),
/// then Firebase Auth **custom token** so Firestore still uses `users/{uid}`.
///
/// No AccessKey in the app. No Google reCAPTCHA / APNs on this path.
///
/// Prefer Aliyun first for +86 (DEBUG and release — same as Android). When Functions
/// are missing / Aliyun secrets unset / CF returns stub mode: fall back to
/// [firebaseFallback] (Firebase Phone Auth) so Console **test phone numbers** still
/// work — never accept a server stub OTP that bypasses Console test codes.
///
/// Important: do **not** treat ambiguous transport errors as “not configured” and
/// silently fall back. Firebase Phone Auth for mainland numbers often returns a
/// verificationID with **no carrier SMS** (especially Console test numbers like
/// `+8615014531587`), which looks like “sent OK” in the UI while Aliyun never ran.
final class AliyunSmsAuthProvider: SMSAuthProviding, @unchecked Sendable {
    /// Must match `setGlobalOptions({ region })` / `FUNCTIONS_REGION` in firebase/functions.
    static let functionsRegion = "asia-east1"

    private let firebaseFallback: any SMSAuthProviding

    init(firebaseFallback: any SMSAuthProviding) {
        self.firebaseFallback = firebaseFallback
    }

    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession {
        let normalized = PhoneNumberNormalizer.normalizeToE164(phone)
        guard RoutingSMSAuthProvider.isChinaMainland(normalized),
              PhoneNumberNormalizer.isPlausibleE164(normalized) else {
            throw SMSAuthError.invalidPhone
        }

        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseBootstrap.hasGoogleServiceInfoPlist, FirebaseApp.app() != nil else {
            return try await sendViaFirebaseFallback(
                phoneE164: normalized,
                reason: "Firebase not configured for Aliyun path"
            )
        }

        do {
            let data = try await call("sendAliyunSmsOtp", payload: ["phoneE164": normalized])
            let sessionId = Self.stringValue(data["sessionId"]) ?? ""
            guard !sessionId.isEmpty else {
                throw SMSAuthError.underlying("Empty sessionId from sendAliyunSmsOtp")
            }
            // CF returns JSON bool; Firebase iOS often bridges it as NSNumber (0/1).
            if Self.boolValue(data["stub"]) == true {
                #if DEBUG
                print("DiaryVault Aliyun: CF stub mode (keys missing) — Firebase Phone Auth fallback")
                #endif
                return try await sendViaFirebaseFallback(
                    phoneE164: normalized,
                    reason: "Aliyun keys missing (CF stub mode)"
                )
            }
            #if DEBUG
            print("DiaryVault Aliyun send OK e164=\(normalized) sessionLen=\(sessionId.count)")
            #endif
            return SMSCodeSession(
                verificationID: sessionId,
                phoneE164: normalized,
                stubDebugHint: nil,
                path: .aliyun
            )
        } catch let error as SMSAuthError {
            // Match Android: rethrow mapped SMS errors; only fall back when Aliyun is
            // explicitly unavailable (notConfigured / Functions NOT_FOUND).
            if shouldFallbackToFirebase(error) {
                return try await sendViaFirebaseFallback(
                    phoneE164: normalized,
                    reason: error.errorDescription
                )
            }
            throw error
        } catch {
            let mapped = mapFunctionsError(error)
            if shouldFallbackToFirebase(mapped) {
                return try await sendViaFirebaseFallback(
                    phoneE164: normalized,
                    reason: mapped.errorDescription
                )
            }
            throw mapped
        }
    }

    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        if session.path == .firebase {
            return try await firebaseFallback.verify(code: trimmed, session: session)
        }
        if session.path == .stub || session.verificationID.hasPrefix("stub-") {
            return try await firebaseFallback.verify(code: trimmed, session: session)
        }

        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseApp.app() != nil else {
            throw SMSAuthError.notConfigured(
                "Firebase is not configured. Add GoogleService-Info.plist to the DiaryVault target."
            )
        }
        guard trimmed.count >= 4, trimmed.allSatisfy(\.isNumber) else {
            throw SMSAuthError.invalidCode
        }

        do {
            let data = try await call(
                "verifyAliyunSmsOtp",
                payload: [
                    "sessionId": session.verificationID,
                    "code": trimmed,
                ]
            )
            let customToken = Self.stringValue(data["customToken"]) ?? ""
            guard !customToken.isEmpty else {
                throw SMSAuthError.underlying("Server did not return a custom token")
            }
            let result = try await Auth.auth().signIn(withCustomToken: customToken)
            let phone = result.user.phoneNumber ?? session.phoneE164
            return SMSAuthUser(userID: result.user.uid, phoneE164: phone)
        } catch let error as SMSAuthError {
            throw error
        } catch {
            throw mapFunctionsError(error)
        }
    }

    /// Custom-token verify signs in as the phone user and would swap UID — not safe for Settings link.
    /// Real Aliyun sessions call `bindAliyunPhoneToCurrentUser` so the vault UID stays put.
    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        if session.path == .firebase {
            return try await firebaseFallback.linkPhone(code: code, session: session)
        }
        return try await bindPhoneToCurrentUser(code: code, session: session)
    }

    func changePhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        if session.path == .firebase {
            return try await firebaseFallback.changePhone(code: code, session: session)
        }
        return try await bindPhoneToCurrentUser(code: code, session: session)
    }

    private func bindPhoneToCurrentUser(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 4, trimmed.allSatisfy(\.isNumber) else {
            throw SMSAuthError.invalidCode
        }
        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseApp.app() != nil else {
            throw SMSAuthError.notConfigured(
                "Firebase is not configured. Add GoogleService-Info.plist to the DiaryVault target."
            )
        }
        guard let user = Auth.auth().currentUser else {
            throw SMSAuthError.notSignedInForLink
        }
        let expectedUID = user.uid

        do {
            let data = try await call(
                "bindAliyunPhoneToCurrentUser",
                payload: [
                    "sessionId": session.verificationID,
                    "code": trimmed,
                ]
            )
            let phone = (data["phoneE164"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines)
            try await user.reload()
            guard let refreshed = Auth.auth().currentUser, refreshed.uid == expectedUID else {
                throw SMSAuthError.underlying("Phone bind changed UID unexpectedly.")
            }
            return SMSAuthUser(
                userID: refreshed.uid,
                phoneE164: refreshed.phoneNumber
                    ?? (phone?.isEmpty == false ? phone! : session.phoneE164)
            )
        } catch let error as SMSAuthError {
            throw error
        } catch {
            throw mapFunctionsError(error)
        }
    }

    private func sendViaFirebaseFallback(phoneE164: String, reason: String?) async throws -> SMSCodeSession {
        #if DEBUG
        print("DiaryVault Aliyun → Firebase Phone Auth fallback — \(reason ?? "unknown")")
        #endif
        return try await firebaseFallback.sendCode(toPhoneE164: phoneE164)
    }

    private func shouldFallbackToFirebase(_ error: SMSAuthError) -> Bool {
        switch error {
        case .notConfigured:
            return true
        case .underlying(let detail):
            // Only exact Functions NOT_FOUND tokens — not every string containing "not found"
            // (those previously masked Aliyun failures as Firebase "SMS sent" with no carrier text).
            let lowered = detail.lowercased()
            return lowered.contains("not_found")
                || lowered.contains("function not deployed")
                || lowered.contains("not found for project")
        default:
            return false
        }
    }

    private func call(_ name: String, payload: [String: Any]) async throws -> [String: Any] {
        let functions = Functions.functions(region: Self.functionsRegion)
        let result = try await functions.httpsCallable(name).call(payload)
        guard let data = Self.dictionaryValue(result.data) else {
            throw SMSAuthError.underlying("Empty response from \(name)")
        }
        return data
    }

    private func mapFunctionsError(_ error: Error) -> SMSAuthError {
        let ns = error as NSError
        if ns.domain == FunctionsErrorDomain {
            let code = FunctionsErrorCode(rawValue: ns.code)
            let details = ns.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
            switch code {
            case .invalidArgument:
                if details.localizedCaseInsensitiveContains("code") {
                    return .invalidCode
                }
                return .invalidPhone
            case .alreadyExists:
                return .credentialAlreadyInUse
            case .unauthenticated:
                return .notSignedInForLink
            case .resourceExhausted:
                return .rateLimited
            case .failedPrecondition:
                // Send: secrets missing. Verify: expired session. Only secrets-missing should
                // look like "not configured" for fallback; expired sessions stay failed-precondition
                // text but verify() never falls back anyway.
                if details.localizedCaseInsensitiveContains("not configured")
                    || details.localizedCaseInsensitiveContains("ALIYUN_SMS")
                    || details.localizedCaseInsensitiveContains("ALLOW_STUB") {
                    return .notConfigured(details)
                }
                return .underlying(details.isEmpty ? "Aliyun SMS precondition failed" : details)
            case .notFound:
                return .notConfigured(
                    "Cloud Function not deployed. From firebase/: firebase deploy --only functions"
                )
            case .unavailable, .deadlineExceeded:
                return .underlying(details.isEmpty ? "Aliyun SMS timed out" : details)
            default:
                let label = code.map { "\($0.rawValue)" } ?? "\(ns.code)"
                return .underlying(details.isEmpty ? "Cloud Function error [\(label)]" : "[\(label)] \(details)")
            }
        }
        let msg = ns.localizedDescription
        let lowered = msg.lowercased()
        if lowered.contains("not_found")
            || lowered.contains("function not deployed")
            || lowered.contains("not found for project") {
            return .notConfigured(
                "Cloud Function not deployed. From firebase/: firebase deploy --only functions"
            )
        }
        return .underlying(msg.isEmpty ? "Aliyun SMS error" : msg)
    }

    // MARK: - Firebase callable payload bridging

    /// Firebase callable JSON objects arrive as `[String: Any]` or `NSDictionary`.
    static func dictionaryValue(_ raw: Any?) -> [String: Any]? {
        if let dict = raw as? [String: Any] { return dict }
        if let dict = raw as? NSDictionary {
            var out: [String: Any] = [:]
            out.reserveCapacity(dict.count)
            for (key, value) in dict {
                guard let key = key as? String else { continue }
                out[key] = value
            }
            return out
        }
        return nil
    }

    static func stringValue(_ raw: Any?) -> String? {
        if let s = raw as? String {
            let trimmed = s.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed
        }
        if let n = raw as? NSNumber {
            // Avoid turning bool NSNumbers into "0"/"1" session ids.
            let objCType = String(cString: n.objCType)
            if objCType == "c" || objCType == "B" { return nil }
            return n.stringValue
        }
        return nil
    }

    static func boolValue(_ raw: Any?) -> Bool? {
        if let b = raw as? Bool { return b }
        if let n = raw as? NSNumber { return n.boolValue }
        if let s = raw as? String {
            switch s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
            case "true", "1", "yes": return true
            case "false", "0", "no": return false
            default: return nil
            }
        }
        return nil
    }
}
