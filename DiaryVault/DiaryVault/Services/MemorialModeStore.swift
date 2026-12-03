import Foundation
import Combine
import FirebaseAuth
import FirebaseCore
import FirebaseFirestore
import FirebaseFunctions

/// Memorial Mode state on `users/{uid}` — none | cooling | active.
@MainActor
final class MemorialModeStore: ObservableObject {
    enum Status: String, Equatable {
        case none
        case cooling
        case active
    }

    @Published private(set) var status: Status = .none
    @Published private(set) var activatedAt: Date?
    @Published private(set) var coolingEndsAt: Date?
    @Published private(set) var restoredAt: Date?
    @Published private(set) var isBusy: Bool = false
    @Published private(set) var lastError: String?

    /// Cooling|active: block new diary writes; tab shell swaps Vault+Mirror → memorial page.
    var isWriteRestricted: Bool {
        status == .cooling || status == .active
    }

    /// Legacy Mirror-tab gate; memorial shell replaces those tabs while restricted.
    var isMirrorUnavailable: Bool { isWriteRestricted }

    var isCooling: Bool { status == .cooling }
    var isActive: Bool { status == .active }

    /// Remaining cooling time; nil when not cooling.
    var coolingRemaining: TimeInterval? {
        guard status == .cooling, let ends = coolingEndsAt else { return nil }
        return max(0, ends.timeIntervalSinceNow)
    }

    func clearError() { lastError = nil }

    /// Load from Firestore and finalize cooling → active when due.
    func refresh(uid: String?) async {
        guard let uid, !uid.isEmpty else {
            resetLocal()
            return
        }
        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseApp.app() != nil else {
            resetLocal()
            return
        }
        do {
            let snap = try await DiaryFirestoreSchema.userDocument(uid).getDocument(source: .default)
            apply(snapshot: snap.data())
            if status == .cooling, let ends = coolingEndsAt, Date() >= ends {
                _ = try await finalizeIfDue()
            }
        } catch {
            lastError = error.localizedDescription
        }
    }

    /// After OTP verification succeeds — enter cooling via callable.
    func activateAfterOtpVerified() async throws {
        isBusy = true
        lastError = nil
        defer { isBusy = false }
        let data = try await call(MemorialConfig.activateCallable, payload: [:])
        applyCallablePayload(data)
    }

    /// Cancel during cooling only.
    func cancelCooling() async throws {
        isBusy = true
        lastError = nil
        defer { isBusy = false }
        let data = try await call(MemorialConfig.cancelCallable, payload: [:])
        applyCallablePayload(data)
    }

    @discardableResult
    func finalizeIfDue() async throws -> Bool {
        let data = try await call(MemorialConfig.finalizeCallable, payload: [:])
        applyCallablePayload(data)
        if let changed = data["changed"] as? Bool { return changed }
        if let n = data["changed"] as? NSNumber { return n.boolValue }
        return false
    }

    private func resetLocal() {
        status = .none
        activatedAt = nil
        coolingEndsAt = nil
        restoredAt = nil
    }

    private func apply(snapshot data: [String: Any]?) {
        let raw = (data?[MemorialConfig.statusField] as? String) ?? "none"
        status = Status(rawValue: raw) ?? .none
        activatedAt = dateField(data?[MemorialConfig.activatedAtField])
        coolingEndsAt = dateField(data?[MemorialConfig.coolingEndsAtField])
        restoredAt = dateField(data?[MemorialConfig.restoredAtField])
    }

    private func applyCallablePayload(_ data: [String: Any]) {
        if let raw = data["memorialStatus"] as? String, let s = Status(rawValue: raw) {
            status = s
        }
        if let ms = millis(data["memorialActivatedAtMs"]) {
            activatedAt = Date(timeIntervalSince1970: ms / 1000)
        }
        if let ms = millis(data["memorialCoolingEndsAtMs"]) {
            coolingEndsAt = Date(timeIntervalSince1970: ms / 1000)
        }
        if let ms = millis(data["memorialRestoredAtMs"]) {
            restoredAt = Date(timeIntervalSince1970: ms / 1000)
        }
        if status == .none {
            activatedAt = nil
            coolingEndsAt = nil
        }
    }

    private func millis(_ raw: Any?) -> Double? {
        if let n = raw as? Double { return n }
        if let n = raw as? Int { return Double(n) }
        if let n = raw as? Int64 { return Double(n) }
        if let n = raw as? NSNumber { return n.doubleValue }
        return nil
    }

    private func dateField(_ raw: Any?) -> Date? {
        if let ts = raw as? Timestamp { return ts.dateValue() }
        return nil
    }

    private func call(_ name: String, payload: [String: Any]) async throws -> [String: Any] {
        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseApp.app() != nil, Auth.auth().currentUser != nil else {
            throw MemorialModeError.notSignedIn
        }
        let functions = Functions.functions(region: MemorialConfig.functionsRegion)
        do {
            let result = try await functions.httpsCallable(name).call(payload)
            return (result.data as? [String: Any]) ?? [:]
        } catch {
            throw mapError(error)
        }
    }

    private func mapError(_ error: Error) -> Error {
        let ns = error as NSError
        if ns.domain == FunctionsErrorDomain {
            let code = FunctionsErrorCode(rawValue: ns.code)
            switch code {
            case .unauthenticated:
                return MemorialModeError.notSignedIn
            case .failedPrecondition:
                return MemorialModeError.precondition(ns.localizedDescription)
            default:
                return MemorialModeError.underlying(ns.localizedDescription)
            }
        }
        return MemorialModeError.underlying(error.localizedDescription)
    }
}

enum MemorialModeError: LocalizedError {
    case notSignedIn
    case precondition(String)
    case underlying(String)

    var errorDescription: String? {
        switch self {
        case .notSignedIn:
            return "Sign in required"
        case .precondition(let message):
            return message
        case .underlying(let message):
            return message
        }
    }
}
