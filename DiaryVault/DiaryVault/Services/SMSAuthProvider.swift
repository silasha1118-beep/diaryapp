import Foundation
import FirebaseCore
import FirebaseAuth

/// Which backend produced an [SMSCodeSession]. Verify must follow this path —
/// never cross an Aliyun `sessionId` with a Firebase Phone Auth `verificationId`.
enum SmsAuthPath: String, Equatable, Sendable {
    case firebase
    case aliyun
    case stub
}

/// Result of requesting an SMS OTP. `verificationID` is opaque (Firebase session / Aliyun session / Twilio SID / stub id).
struct SMSCodeSession: Equatable, Sendable {
    let verificationID: String
    let phoneE164: String
    /// Stub-only hint for DEBUG UI; always nil for real providers.
    let stubDebugHint: String?
    /// Backend that issued this session. Defaults to `.firebase` for legacy callers.
    let path: SmsAuthPath

    init(
        verificationID: String,
        phoneE164: String,
        stubDebugHint: String?,
        path: SmsAuthPath = .firebase
    ) {
        self.verificationID = verificationID
        self.phoneE164 = phoneE164
        self.stubDebugHint = stubDebugHint
        self.path = path
    }
}

/// Signed-in identity after a successful OTP verify.
struct SMSAuthUser: Equatable, Sendable {
    /// Stable user id (Firebase UID when using Firebase; synthetic for stub).
    let userID: String
    let phoneE164: String
}

enum SMSAuthError: LocalizedError, Equatable {
    case invalidPhone
    case invalidCode
    case notConfigured(String)
    case rateLimited
    /// Firebase SMS region policy blocked this country (allow TW / HK / CN / MY / SG / TH / JP in Console).
    case regionNotAllowed
    /// reCAPTCHA / APNs app verification failed — usually missing URL scheme (`REVERSED_CLIENT_ID`).
    case appVerificationFailed
    /// Must already be signed in before `linkPhone`.
    case notSignedInForLink
    /// This phone number is already tied to a different Firebase Auth user — do not overwrite.
    case credentialAlreadyInUse
    case providerAlreadyLinked
    case underlying(String)

    var errorDescription: String? {
        switch self {
        case .invalidPhone: return "Invalid phone number"
        case .invalidCode: return "Invalid verification code"
        case .notConfigured(let detail): return detail
        case .rateLimited: return "Too many attempts; try again later"
        case .regionNotAllowed:
            return "SMS is not allowed for this phone region in Firebase Console"
        case .appVerificationFailed:
            return "App verification failed. Add REVERSED_CLIENT_ID as a URL Type in Xcode"
        case .notSignedInForLink: return "Sign in before linking a phone number"
        case .credentialAlreadyInUse:
            return "This phone number is already linked to another account"
        case .providerAlreadyLinked:
            return "Phone is already linked to this account"
        case .underlying(let message): return message
        }
    }
}

/// Pluggable SMS OTP backend. Stub by default; Firebase Auth Phone is wired; Twilio remains a shell.
protocol SMSAuthProviding: Sendable {
    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession
    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser
    /// Links the verified phone credential to `Auth.auth().currentUser` (same UID). Not `signIn`.
    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser
    /// Replaces the signed-in user's phone with the verified number (same UID). Settings change flow.
    func changePhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser
}

enum SMSAuthProviderFactory {
    @MainActor
    static func make() -> any SMSAuthProviding {
        switch AuthConfig.smsProvider {
        case .stub:
            return StubSMSAuthProvider()
        case .firebase:
            // Dial routing: +86 → Aliyun CF (fallback Firebase); other dials → Firebase Phone Auth.
            return routedFirebase()
        case .twilio:
            return TwilioReadySMSAuthProvider()
        }
    }

    /// Same shape as Android `SMSAuthProviderFactory.routedFirebase`.
    @MainActor
    private static func routedFirebase() -> any SMSAuthProviding {
        let firebase = FirebasePhoneSMSAuthProvider()
        return RoutingSMSAuthProvider(
            chinaMainland: AliyunSmsAuthProvider(firebaseFallback: firebase),
            other: firebase
        )
    }
}

// MARK: - Stub (default when no GoogleService-Info.plist · no secrets · no real SMS)

/// Local OTP stub for simulator / CI. Does **not** send SMS.
///
/// Verification rules:
/// - If `DIARY_SMS_STUB_CODE` is set, only that code succeeds.
/// - Otherwise any **6-digit** numeric code succeeds (documented in README).
final class StubSMSAuthProvider: SMSAuthProviding, @unchecked Sendable {
    private let lock = NSLock()
    private var issued: [String: String] = [:]

    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession {
        let normalized = PhoneNumberNormalizer.normalizeToE164(phone)
        guard PhoneNumberNormalizer.isPlausibleE164(normalized) else {
            throw SMSAuthError.invalidPhone
        }
        try await Task.sleep(nanoseconds: 350_000_000)
        let verificationID = "stub-" + UUID().uuidString
        let expected = AuthConfig.stubAcceptCode ?? Self.generateDebugCode()
        lock.lock()
        issued[verificationID] = expected
        lock.unlock()
        let hint: String? = {
            #if DEBUG
            return expected
            #else
            return nil
            #endif
        }()
        return SMSCodeSession(
            verificationID: verificationID,
            phoneE164: normalized,
            stubDebugHint: hint,
            path: .stub
        )
    }

    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        let trimmed = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count == 6, trimmed.allSatisfy(\.isNumber) else {
            throw SMSAuthError.invalidCode
        }
        try await Task.sleep(nanoseconds: 250_000_000)

        if let fixed = AuthConfig.stubAcceptCode {
            guard trimmed == fixed else { throw SMSAuthError.invalidCode }
            return SMSAuthUser(
                userID: "phone-" + session.phoneE164.filter(\.isNumber),
                phoneE164: session.phoneE164
            )
        }

        lock.lock()
        let expected = issued[session.verificationID]
        lock.unlock()
        // Accept the issued stub code **or** any 6-digit when session unknown (fresh install edge).
        if let expected, trimmed != expected {
            throw SMSAuthError.invalidCode
        }
        return SMSAuthUser(
            userID: "phone-" + session.phoneE164.filter(\.isNumber),
            phoneE164: session.phoneE164
        )
    }

    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        // Stub cannot attach a real Firebase phone provider — require Firebase for account linking.
        throw SMSAuthError.notConfigured(
            "Phone linking requires Firebase Auth. Add GoogleService-Info.plist and leave DIARY_SMS_PROVIDER empty (or firebase)."
        )
    }

    func changePhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        throw SMSAuthError.notConfigured(
            "Phone change requires Firebase Auth. Add GoogleService-Info.plist and leave DIARY_SMS_PROVIDER empty (or firebase)."
        )
    }

    private static func generateDebugCode() -> String {
        String(format: "%06d", Int.random(in: 0...999_999))
    }
}

// MARK: - Firebase Phone Auth URL scheme gate

/// Pre-flight for Firebase `PhoneAuthProvider` — mirrors Auth's `mainBundleUrlTypes` read but
/// never force-unwraps. Used so SMS Send can soft-fail instead of crashing at PhoneAuthProvider.swift:649.
enum FirebasePhoneAuthURLScheme {
    private static let placeholderMarkers = ["REPLACE_ME", "DIARYVAULT_", "REPLACE_WITH_"]

    struct Readiness: Equatable {
        var urlTypesPresent: Bool
        var registeredSchemes: [String]
        var expectedReversedClientID: String?
        var expectedEncodedAppID: String?
        var reversedClientIDRegistered: Bool
        var encodedAppIDRegistered: Bool

        /// Only true when Firebase's IUO path is safe **and** reCAPTCHA has a usable callback scheme.
        var canInstantiatePhoneAuthProvider: Bool {
            urlTypesPresent
                && !registeredSchemes.isEmpty
                && (reversedClientIDRegistered || encodedAppIDRegistered)
        }

        var debugSummary: String {
            "urlTypesPresent=\(urlTypesPresent) schemes=\(registeredSchemes) reversed=\(expectedReversedClientID ?? "nil")(ok=\(reversedClientIDRegistered)) app=\(expectedEncodedAppID ?? "nil")(ok=\(encodedAppIDRegistered))"
        }
    }

    static func readinessCheck() -> Readiness {
        let urlTypes = Bundle.main.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]]
        let schemes = registeredSchemes(from: urlTypes)
        let reversed = expectedReversedClientID()
        let encoded = expectedEncodedAppIDScheme()
        return Readiness(
            urlTypesPresent: urlTypes != nil,
            registeredSchemes: schemes,
            expectedReversedClientID: reversed,
            expectedEncodedAppID: encoded,
            reversedClientIDRegistered: schemeRegistered(reversed, in: schemes),
            encodedAppIDRegistered: schemeRegistered(encoded, in: schemes)
        )
    }

    /// Prefer `REVERSED_CLIENT_ID`; fall back to inverting `CLIENT_ID` the same way Firebase Auth does.
    static func expectedReversedClientID() -> String? {
        guard let dict = googleServiceInfoDictionary() else { return nil }
        if let reversed = sanitizedScheme(dict["REVERSED_CLIENT_ID"] as? String) {
            return reversed
        }
        if let clientID = sanitizedScheme(dict["CLIENT_ID"] as? String) {
            return clientID.split(separator: ".").reversed().joined(separator: ".")
        }
        return nil
    }

    /// Firebase fallback callback scheme: `app-` + `GOOGLE_APP_ID` with `:` → `-`.
    static func expectedEncodedAppIDScheme() -> String? {
        guard let dict = googleServiceInfoDictionary(),
              let appID = sanitizedScheme(dict["GOOGLE_APP_ID"] as? String) else {
            return nil
        }
        return "app-" + appID.replacingOccurrences(of: ":", with: "-")
    }

    private static func googleServiceInfoDictionary() -> [String: Any]? {
        guard let url = Bundle.main.url(forResource: "GoogleService-Info", withExtension: "plist"),
              let dict = NSDictionary(contentsOf: url) as? [String: Any] else {
            return nil
        }
        return dict
    }

    private static func registeredSchemes(from urlTypes: [[String: Any]]?) -> [String] {
        guard let urlTypes else { return [] }
        var schemes: [String] = []
        for entry in urlTypes {
            guard let list = entry["CFBundleURLSchemes"] as? [String] else { continue }
            schemes.append(contentsOf: list)
        }
        return schemes
    }

    private static func schemeRegistered(_ scheme: String?, in registered: [String]) -> Bool {
        guard let scheme, isRealScheme(scheme) else { return false }
        return registered.contains { $0.caseInsensitiveCompare(scheme) == .orderedSame }
    }

    private static func sanitizedScheme(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, isRealScheme(trimmed) else { return nil }
        return trimmed
    }

    private static func isRealScheme(_ value: String) -> Bool {
        !placeholderMarkers.contains { value.contains($0) }
    }
}

// MARK: - Firebase Auth Phone

/// Real Firebase Phone Auth: send SMS OTP → verify code → `Auth.auth().signIn`.
/// Requires `GoogleService-Info.plist` in the app target (gitignored) and Phone provider enabled in Console.
///
/// `PhoneAuthProvider.provider()` is created only inside send/verify after `FirebasePhoneAuthURLScheme`
/// confirms Bundle URL Types are safe for Firebase's IUO `mainBundleUrlTypes` read.
final class FirebasePhoneSMSAuthProvider: SMSAuthProviding, @unchecked Sendable {
    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession {
        let normalized = PhoneNumberNormalizer.normalizeToE164(phone)
        guard PhoneNumberNormalizer.isPlausibleE164(normalized) else {
            throw SMSAuthError.invalidPhone
        }

        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseBootstrap.hasGoogleServiceInfoPlist, FirebaseApp.app() != nil else {
            throw SMSAuthError.notConfigured(
                "GoogleService-Info.plist missing from the app bundle. Add it in Xcode (target membership on), keep it out of git. Or set DIARY_SMS_PROVIDER=stub."
            )
        }

        applySMSLanguageCode()

        do {
            let phoneAuth = try makePhoneAuthProvider()
            // Explicit async overload (avoid completion-handler ambiguity under newer Firebase Auth).
            let verificationID = try await phoneAuth.verifyPhoneNumber(
                normalized,
                uiDelegate: nil,
                multiFactorSession: nil
            )
            UserDefaults.standard.set(verificationID, forKey: Self.verificationIDDefaultsKey)
            return SMSCodeSession(
                verificationID: verificationID,
                phoneE164: normalized,
                stubDebugHint: nil,
                path: .firebase
            )
        } catch let error as SMSAuthError {
            throw error
        } catch {
            throw mapFirebaseError(error)
        }
    }

    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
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

        let verificationID = session.verificationID.isEmpty
            ? (UserDefaults.standard.string(forKey: Self.verificationIDDefaultsKey) ?? "")
            : session.verificationID
        guard !verificationID.isEmpty else {
            throw SMSAuthError.underlying("Missing verification session. Request a new code.")
        }

        let phoneAuth = try makePhoneAuthProvider()
        let credential = phoneAuth.credential(
            withVerificationID: verificationID,
            verificationCode: trimmed
        )

        do {
            let result = try await Auth.auth().signIn(with: credential)
            UserDefaults.standard.removeObject(forKey: Self.verificationIDDefaultsKey)
            let phone = result.user.phoneNumber ?? session.phoneE164
            return SMSAuthUser(userID: result.user.uid, phoneE164: phone)
        } catch {
            throw mapFirebaseError(error)
        }
    }

    /// Links phone to the signed-in user via `link(with:)` — never `signIn`, so UID stays put.
    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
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

        let verificationID = session.verificationID.isEmpty
            ? (UserDefaults.standard.string(forKey: Self.verificationIDDefaultsKey) ?? "")
            : session.verificationID
        guard !verificationID.isEmpty else {
            throw SMSAuthError.underlying("Missing verification session. Request a new code.")
        }

        let phoneAuth = try makePhoneAuthProvider()
        let credential = phoneAuth.credential(
            withVerificationID: verificationID,
            verificationCode: trimmed
        )

        do {
            let result = try await user.link(with: credential)
            guard result.user.uid == expectedUID else {
                throw SMSAuthError.underlying("Account link changed UID unexpectedly.")
            }
            UserDefaults.standard.removeObject(forKey: Self.verificationIDDefaultsKey)
            let phone = result.user.phoneNumber ?? session.phoneE164
            return SMSAuthUser(userID: result.user.uid, phoneE164: phone)
        } catch let error as SMSAuthError {
            throw error
        } catch {
            throw mapFirebaseError(error, linking: true)
        }
    }

    /// Updates the signed-in user's phone via `updatePhoneNumber` — same UID, replaces prior number.
    func changePhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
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

        let verificationID = session.verificationID.isEmpty
            ? (UserDefaults.standard.string(forKey: Self.verificationIDDefaultsKey) ?? "")
            : session.verificationID
        guard !verificationID.isEmpty else {
            throw SMSAuthError.underlying("Missing verification session. Request a new code.")
        }

        let phoneAuth = try makePhoneAuthProvider()
        let credential = phoneAuth.credential(
            withVerificationID: verificationID,
            verificationCode: trimmed
        )

        do {
            try await user.updatePhoneNumber(credential)
            try await user.reload()
            guard let refreshed = Auth.auth().currentUser, refreshed.uid == expectedUID else {
                throw SMSAuthError.underlying("Phone update changed UID unexpectedly.")
            }
            UserDefaults.standard.removeObject(forKey: Self.verificationIDDefaultsKey)
            let phone = refreshed.phoneNumber ?? session.phoneE164
            return SMSAuthUser(userID: refreshed.uid, phoneE164: phone)
        } catch let error as SMSAuthError {
            throw error
        } catch {
            throw mapFirebaseError(error, linking: true)
        }
    }

    private static let verificationIDDefaultsKey = "diary.firebase.authVerificationID"

    /// Lazy Firebase Phone Auth factory.
    ///
    /// Firebase Auth 11+/12 `PhoneAuthProvider.init` passes `auth.mainBundleUrlTypes`
    /// (an IUO filled from `CFBundleURLTypes`) into `AuthWebUtils.isCallbackSchemeRegistered`.
    /// If that IUO is nil — empty/missing URL Types get stripped from the processed Info.plist —
    /// the SDK fatalErrors at PhoneAuthProvider.swift:649. Never call `provider()` unless our
    /// own `Bundle.main` read shows a non-nil, non-empty URL Types array **and** a real
    /// (non-placeholder) reverse-client or encoded-app scheme.
    private func makePhoneAuthProvider() throws -> PhoneAuthProvider {
        let readiness = FirebasePhoneAuthURLScheme.readinessCheck()
        guard readiness.canInstantiatePhoneAuthProvider else {
            #if DEBUG
            print("DiaryVault Phone Auth: refusing PhoneAuthProvider.provider() - \(readiness.debugSummary)")
            #endif
            throw SMSAuthError.appVerificationFailed
        }
        return PhoneAuthProvider.provider()
    }

    private func applySMSLanguageCode() {
        let stored = UserDefaults.standard.string(forKey: "appLanguage") ?? ""
        switch stored {
        case "zh-Hant":
            Auth.auth().languageCode = "zh-TW"
        case "zh-Hans":
            Auth.auth().languageCode = "zh-CN"
        case "ja":
            Auth.auth().languageCode = "ja"
        case "th":
            Auth.auth().languageCode = "th"
        default:
            Auth.auth().languageCode = "en"
        }
    }

    private func mapFirebaseError(_ error: Error, linking: Bool = false) -> SMSAuthError {
        let ns = error as NSError
        let message = ns.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        let lowered = message.lowercased()

        // Compare raw Int codes (same approach as AccountSession deleteAccount) — avoids
        // AuthErrorCode(rawValue:) / Error-cast quirks across Firebase Auth 11.x resolves.
        if FirebaseAuthErrorMap.isFirebaseAuth(ns) {
            let code = ns.code
            if code == AuthErrorCode.missingPhoneNumber.rawValue
                || code == AuthErrorCode.invalidPhoneNumber.rawValue {
                return .invalidPhone
            }
            if code == AuthErrorCode.missingVerificationCode.rawValue
                || code == AuthErrorCode.invalidVerificationCode.rawValue
                || code == AuthErrorCode.sessionExpired.rawValue {
                return .invalidCode
            }
            if code == AuthErrorCode.tooManyRequests.rawValue
                || code == AuthErrorCode.quotaExceeded.rawValue {
                return .rateLimited
            }
            if code == AuthErrorCode.credentialAlreadyInUse.rawValue {
                return .credentialAlreadyInUse
            }
            if code == AuthErrorCode.providerAlreadyLinked.rawValue {
                return .providerAlreadyLinked
            }
            if code == AuthErrorCode.operationNotAllowed.rawValue {
                if looksLikeRegionBlock(lowered) { return .regionNotAllowed }
                return .notConfigured(
                    linking
                        ? "Phone linking is disabled in Firebase Console. Enable Authentication → Sign-in method → Phone."
                        : "Phone sign-in is disabled in Firebase Console. Enable Authentication → Sign-in method → Phone."
                )
            }
            if code == AuthErrorCode.appNotAuthorized.rawValue
                || code == AuthErrorCode.invalidAppCredential.rawValue
                || code == AuthErrorCode.captchaCheckFailed.rawValue
                || code == AuthErrorCode.missingAppCredential.rawValue {
                return .appVerificationFailed
            }
        }

        if looksLikeRegionBlock(lowered) { return .regionNotAllowed }
        if lowered.contains("invalid phone") { return .invalidPhone }
        if lowered.contains("verification code") || lowered.contains("invalid code") {
            return .invalidCode
        }
        if lowered.contains("too many") || lowered.contains("quota") {
            return .rateLimited
        }
        if lowered.contains("app credential")
            || lowered.contains("recaptcha")
            || lowered.contains("app verification")
            || lowered.contains("captcha")
            || lowered.contains("invalid token") {
            return .appVerificationFailed
        }
        return .underlying(message.isEmpty ? "Firebase Auth error (\(ns.code))" : message)
    }

    private func looksLikeRegionBlock(_ lowered: String) -> Bool {
        lowered.contains("region")
            || lowered.contains("blocked")
            || lowered.contains("not authorized to send")
            || lowered.contains("cannot be used")
            || lowered.contains("sms cannot")
    }
}

// MARK: - Twilio-ready shell (no SDK · no secrets in repo)

/// Placeholder for Twilio Verify.
/// Selecting `DIARY_SMS_PROVIDER=twilio` without SIDs/token fails closed.
final class TwilioReadySMSAuthProvider: SMSAuthProviding, @unchecked Sendable {
    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession {
        let normalized = PhoneNumberNormalizer.normalizeToE164(phone)
        guard PhoneNumberNormalizer.isPlausibleE164(normalized) else {
            throw SMSAuthError.invalidPhone
        }
        guard AuthConfig.isRemoteSMSConfigured else {
            throw SMSAuthError.notConfigured(
                "Twilio Verify not configured. Set DIARY_TWILIO_ACCOUNT_SID, DIARY_TWILIO_AUTH_TOKEN, DIARY_TWILIO_VERIFY_SERVICE_SID in scheme env (never commit). Or use DIARY_SMS_PROVIDER=stub."
            )
        }
        throw SMSAuthError.notConfigured(
            "Twilio Verify client is not linked. Keep DIARY_SMS_PROVIDER=stub or firebase."
        )
    }

    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        throw SMSAuthError.notConfigured(
            "Twilio Verify client is not linked."
        )
    }

    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        throw SMSAuthError.notConfigured(
            "Twilio Verify client is not linked."
        )
    }

    func changePhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        throw SMSAuthError.notConfigured(
            "Twilio Verify client is not linked."
        )
    }
}

// MARK: - Firebase Auth NSError helpers

/// Domain/code checks that stay source-compatible across Firebase Auth 11.x SPM resolves.
enum FirebaseAuthErrorMap {
    static func isFirebaseAuth(_ ns: NSError) -> Bool {
        // Prefer the ObjC `AuthErrorDomain` constant — always imported with FirebaseAuth.
        ns.domain == AuthErrorDomain
    }

    static func matches(_ ns: NSError, _ code: AuthErrorCode) -> Bool {
        isFirebaseAuth(ns) && ns.code == code.rawValue
    }
}

// MARK: - Phone helpers

enum PhoneNumberNormalizer {
    /// First-market dial codes shown in the gate / Settings phone picker.
    enum RegionDial: String, CaseIterable, Identifiable {
        case tw = "+886"
        case hk = "+852"
        case cn = "+86"
        case my = "+60"
        case sg = "+65"
        case th = "+66"
        case jp = "+81"

        var id: String { rawValue }

        /// ASCII digits of the country calling code (no `+`), longest-first for strip logic.
        var asciiCountryDigits: String { String(rawValue.dropFirst()) }

        var labelKey: String {
            switch self {
            case .tw: return "auth.dial.tw"
            case .hk: return "auth.dial.hk"
            case .cn: return "auth.dial.cn"
            case .my: return "auth.dial.my"
            case .sg: return "auth.dial.sg"
            case .th: return "auth.dial.th"
            case .jp: return "auth.dial.jp"
            }
        }
    }

    /// Map ASCII + full-width digits to ASCII `0-9` (parity with Android / Cloud Functions).
    /// Firebase Auth and Aliyun OTP keys must not keep Unicode digit forms.
    static func asciiDigitsOnly(_ raw: String) -> String {
        var out = ""
        out.reserveCapacity(raw.count)
        for ch in raw {
            if let ascii = ch.asciiDigitsValue {
                out.append(ascii)
            }
        }
        return out
    }

    static func normalizeToE164(_ raw: String) -> String {
        let digits = asciiDigitsOnly(raw.trimmingCharacters(in: .whitespacesAndNewlines))
        return "+" + digits
    }

    static func composeE164(dial: RegionDial, nationalNumber: String) -> String {
        var digits = asciiDigitsOnly(nationalNumber)
        // Pasting a full international number into the national field would double the dial
        // (`+86` + `86150…` → `+8686150…`) and split the Auth account from the real E.164.
        let cc = dial.asciiCountryDigits
        if digits.hasPrefix(cc), digits.count > cc.count {
            digits = String(digits.dropFirst(cc.count))
        }
        // Drop a single leading 0 common in national formats.
        if digits.hasPrefix("0") {
            digits = String(digits.dropFirst())
        }
        return dial.rawValue + digits
    }

    /// National significant number after stripping dial / trunk `0` (ASCII-only).
    static func nationalDigits(from nationalNumber: String) -> String {
        let digits = asciiDigitsOnly(nationalNumber)
        return digits.hasPrefix("0") ? String(digits.dropFirst()) : digits
    }

    /// Same as composeE164 national cleanup: drop accidental country code, then trunk `0`.
    static func nationalDigits(dial: RegionDial, nationalNumber: String) -> String {
        var digits = asciiDigitsOnly(nationalNumber)
        let cc = dial.asciiCountryDigits
        if digits.hasPrefix(cc), digits.count > cc.count {
            digits = String(digits.dropFirst(cc.count))
        }
        if digits.hasPrefix("0") {
            digits = String(digits.dropFirst())
        }
        return digits
    }

    /// First-market mobile lengths after dropping dial prefix / trunk `0`.
    /// TW 9 · HK 8 · CN 11 · MY 9–10 · SG 8 · TH 9 · JP 10.
    static func isPlausibleNationalNumber(dial: RegionDial, nationalNumber: String) -> Bool {
        let national = nationalDigits(dial: dial, nationalNumber: nationalNumber)
        switch dial {
        case .tw:
            return national.count == 9
        case .hk, .sg:
            return national.count == 8
        case .cn:
            return national.count == 11
        case .my:
            return (9...10).contains(national.count)
        case .th:
            return national.count == 9
        case .jp:
            return national.count == 10
        }
    }

    static func isPlausibleE164(_ e164: String) -> Bool {
        guard e164.hasPrefix("+") else { return false }
        let digits = asciiDigitsOnly(e164)
        // E.164 max 15 digits; require at least country + short local.
        return digits.count >= 8 && digits.count <= 15
    }

    /// Mainland China only — same rule as Android / `RoutingSMSAuthProvider.isChinaMainland`.
    static func isChinaMainland(_ e164: String) -> Bool {
        RoutingSMSAuthProvider.isChinaMainland(e164)
    }

    static func maskedDisplay(_ e164: String) -> String {
        let digits = Array(e164)
        guard digits.count > 6 else { return e164 }
        let prefix = String(digits.prefix(4))
        let suffix = String(digits.suffix(2))
        return prefix + String(repeating: "•", count: max(0, digits.count - 6)) + suffix
    }
}

private extension Character {
    /// ASCII `0-9` or full-width `０-９` → ASCII digit Character; else nil.
    var asciiDigitsValue: Character? {
        if self >= "0", self <= "9" { return self }
        // Full-width digits U+FF10...U+FF19 (common on CN / JP IMEs).
        guard let scalar = unicodeScalars.first else { return nil }
        let v = scalar.value
        if v >= 0xFF10, v <= 0xFF19 {
            return Character(UnicodeScalar(0x30 + (v - 0xFF10))!)
        }
        return nil
    }
}
