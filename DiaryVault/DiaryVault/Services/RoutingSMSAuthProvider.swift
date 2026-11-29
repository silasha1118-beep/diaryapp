import Foundation

/// Dial-based SMS routing (mirrors Android `RoutingSMSAuthProvider`):
/// - **+86** (China mainland) → [chinaMainland] (Aliyun via Cloud Functions).
///   When Aliyun keys / Functions are missing, [AliyunSmsAuthProvider] falls back to
///   Firebase Phone Auth so Console **test phone numbers** still work.
/// - all other country codes → [other] (Firebase Phone Auth)
///
/// Verify always follows [SMSCodeSession.path] from the send that produced the session —
/// never cross a China CF sessionId with a Firebase Phone Auth verificationId.
final class RoutingSMSAuthProvider: SMSAuthProviding, @unchecked Sendable {
    private let chinaMainland: any SMSAuthProviding
    private let other: any SMSAuthProviding

    init(chinaMainland: any SMSAuthProviding, other: any SMSAuthProviding) {
        self.chinaMainland = chinaMainland
        self.other = other
    }

    func sendCode(toPhoneE164 phone: String) async throws -> SMSCodeSession {
        try await pick(phone).sendCode(toPhoneE164: phone)
    }

    func verify(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        switch session.path {
        case .firebase:
            return try await other.verify(code: code, session: session)
        case .aliyun, .stub:
            if Self.isChinaMainland(session.phoneE164) {
                return try await chinaMainland.verify(code: code, session: session)
            }
            return try await other.verify(code: code, session: session)
        }
    }

    func linkPhone(code: String, session: SMSCodeSession) async throws -> SMSAuthUser {
        switch session.path {
        case .firebase:
            return try await other.linkPhone(code: code, session: session)
        case .aliyun, .stub:
            if Self.isChinaMainland(session.phoneE164) {
                return try await chinaMainland.linkPhone(code: code, session: session)
            }
            return try await other.linkPhone(code: code, session: session)
        }
    }

    private func pick(_ phoneE164: String) -> any SMSAuthProviding {
        let normalized = PhoneNumberNormalizer.normalizeToE164(phoneE164)
        if Self.isChinaMainland(normalized) {
            return chinaMainland
        }
        return other
    }

    /// Mainland China mobiles only. Must **not** treat `+886` (Taiwan) as `+86`.
    static func isChinaMainland(_ phoneE164: String) -> Bool {
        let n = PhoneNumberNormalizer.normalizeToE164(phoneE164)
        return n.hasPrefix("+86") && !n.hasPrefix("+886")
    }
}
