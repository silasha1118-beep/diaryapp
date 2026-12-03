import Foundation

/// Memorial Mode v1 product constants (author self-activate).
///
/// Locked 2026-12-02 (+ corrections):
/// - A: author self-activate only (OTP + double confirm)
/// - B: Plus / Pro only (Free → paywall)
/// - C: 72-hour cooling; cancel/restore during cooling
/// - Author cooling|active: Vault+Mirror tabs → single memorial page; cancel → restore
enum MemorialConfig {
    /// Cooling window after activate confirm (matches Cloud Function `MEMORIAL_COOLING_MS`).
    static let coolingDuration: TimeInterval = 72 * 60 * 60

    /// Firestore field names on `users/{uid}`.
    static let statusField = "memorialStatus"
    static let activatedAtField = "memorialActivatedAt"
    static let coolingEndsAtField = "memorialCoolingEndsAt"
    static let restoredAtField = "memorialRestoredAt"

    /// Callable names (asia-east1).
    static let activateCallable = "activateMemorialMode"
    static let cancelCallable = "cancelMemorialMode"
    static let finalizeCallable = "finalizeMemorialModeIfDue"

    /// Guest memorial social space (asia-east1).
    static let lookupCallable = "lookupMemorialByPhone"
    static let openChatCallable = "openMemorialChat"
    static let sendChatCallable = "sendMemorialChatMessage"

    /// Author own memorial space (cooling|active) — dedicated author-self thread.
    static let openAuthorSpaceCallable = "openAuthorMemorialSpace"
    static let sendAuthorMessageCallable = "sendAuthorMemorialMessage"

    /// Same region as Aliyun / feedback callables.
    static let functionsRegion = "asia-east1"

    /// Phrase the author must type on the second confirm step (language-agnostic).
    static let confirmPhrase = "MEMORIAL"
}
