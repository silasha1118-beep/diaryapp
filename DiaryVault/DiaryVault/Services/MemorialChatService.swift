import Foundation
import FirebaseAuth
import FirebaseCore
import FirebaseFunctions

enum MemorialChatRole: String, Equatable {
    case visitor
    case memorial
}

struct MemorialChatMessage: Identifiable, Equatable {
    let id: String
    let role: MemorialChatRole
    let text: String
    let createdAt: Date
}

struct MemorialLookupResult: Equatable {
    let authorUid: String
    let displayName: String?
    let phoneMasked: String?
    /// Server memorialStatus: cooling | active when discoverable.
    let memorialStatus: String?
}

struct MemorialChatSession: Equatable {
    let authorUid: String
    let displayName: String?
    let messages: [MemorialChatMessage]
}

/// Maps Functions / transport failures to copy-safe strings.
/// Never surfaces raw Firebase enum names like INTERNAL / UNAVAILABLE.
enum MemorialChatErrors {
    private static let opaqueCodes: Set<String> = [
        "INTERNAL",
        "UNAVAILABLE",
        "UNKNOWN",
        "DEADLINE_EXCEEDED",
        "ABORTED",
        "DATA_LOSS",
        "UNIMPLEMENTED",
        "RESOURCE_EXHAUSTED",
        "CANCELLED",
        "CANCELED",
        "PERMISSION_DENIED",
        "ALREADY_EXISTS",
        "OUT_OF_RANGE",
        "OK",
        "NONE",
        "UNAUTHENTICATED",
        "NOT_FOUND",
        "INVALID_ARGUMENT",
        "FAILED_PRECONDITION",
    ]

    static func isOpaqueFirebaseMessage(_ message: String?) -> Bool {
        let trimmed = (message ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return true }
        return opaqueCodes.contains(trimmed.uppercased())
    }

    static func displayMessage(error: Error, fallback: String) -> String {
        let msg = error.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        return isOpaqueFirebaseMessage(msg) ? fallback : msg
    }

    static func detailOrEmpty(_ message: String?) -> String {
        let msg = (message ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return isOpaqueFirebaseMessage(msg) ? "" : msg
    }
}

/// Guest memorial social space — Cloud Functions only (no diary reads on client).
enum MemorialChatService {
    static func lookupByPhone(phoneE164: String) async throws -> MemorialLookupResult {
        let data = try await call(MemorialConfig.lookupCallable, payload: ["phoneE164": phoneE164])
        guard let authorUid = data["authorUid"] as? String, !authorUid.isEmpty else {
            throw MemorialChatError.notFound
        }
        return MemorialLookupResult(
            authorUid: authorUid,
            displayName: data["displayName"] as? String,
            phoneMasked: data["phoneMasked"] as? String,
            memorialStatus: data["memorialStatus"] as? String
        )
    }

    static func openChat(authorUid: String) async throws -> MemorialChatSession {
        let data = try await call(MemorialConfig.openChatCallable, payload: ["authorUid": authorUid])
        return MemorialChatSession(
            authorUid: (data["authorUid"] as? String) ?? authorUid,
            displayName: data["displayName"] as? String,
            messages: parseMessages(data["messages"])
        )
    }

    /// Author own memorial page — uses openAuthorMemorialSpace (author-self thread).
    static func openAuthorSpace() async throws -> MemorialChatSession {
        let data = try await call(MemorialConfig.openAuthorSpaceCallable, payload: [:])
        guard let authorUid = data["authorUid"] as? String, !authorUid.isEmpty else {
            throw MemorialChatError.notFound
        }
        return MemorialChatSession(
            authorUid: authorUid,
            displayName: data["displayName"] as? String,
            messages: parseMessages(data["messages"])
        )
    }

    static func sendMessage(authorUid: String, text: String) async throws -> (MemorialChatMessage, MemorialChatMessage) {
        let data = try await call(
            MemorialConfig.sendChatCallable,
            payload: ["authorUid": authorUid, "text": text]
        )
        return try parseSendPair(data)
    }

    /// Author own memorial page send — sendAuthorMemorialMessage.
    static func sendAuthorMessage(text: String) async throws -> (MemorialChatMessage, MemorialChatMessage) {
        let data = try await call(
            MemorialConfig.sendAuthorMessageCallable,
            payload: ["text": text]
        )
        return try parseSendPair(data)
    }

    private static func parseSendPair(_ data: [String: Any]) throws -> (MemorialChatMessage, MemorialChatMessage) {
        guard let visitor = parseMessage(data["visitorMessage"]),
              let memorial = parseMessage(data["memorialMessage"]) else {
            throw MemorialChatError.underlying("Missing memorial reply")
        }
        return (visitor, memorial)
    }

    private static func parseMessages(_ raw: Any?) -> [MemorialChatMessage] {
        guard let list = raw as? [Any] else { return [] }
        return list.compactMap { parseMessage($0) }
    }

    private static func parseMessage(_ raw: Any?) -> MemorialChatMessage? {
        guard let map = raw as? [String: Any],
              let id = map["id"] as? String,
              let text = map["text"] as? String else { return nil }
        let roleRaw = (map["role"] as? String) ?? "visitor"
        let role: MemorialChatRole = roleRaw == "memorial" ? .memorial : .visitor
        let ms: Double
        if let n = map["createdAtMs"] as? Double {
            ms = n
        } else if let n = map["createdAtMs"] as? Int {
            ms = Double(n)
        } else if let n = map["createdAtMs"] as? NSNumber {
            ms = n.doubleValue
        } else {
            ms = 0
        }
        return MemorialChatMessage(
            id: id,
            role: role,
            text: text,
            createdAt: Date(timeIntervalSince1970: ms / 1000)
        )
    }

    private static func call(_ name: String, payload: [String: Any]) async throws -> [String: Any] {
        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseApp.app() != nil, Auth.auth().currentUser != nil else {
            throw MemorialChatError.notSignedIn
        }
        let functions = Functions.functions(region: MemorialConfig.functionsRegion)
        do {
            let result = try await functions.httpsCallable(name).call(payload)
            return (result.data as? [String: Any]) ?? [:]
        } catch {
            throw mapError(error)
        }
    }

    private static func mapError(_ error: Error) -> Error {
        let ns = error as NSError
        if ns.domain == FunctionsErrorDomain {
            let code = FunctionsErrorCode(rawValue: ns.code)
            let detail = MemorialChatErrors.detailOrEmpty(ns.localizedDescription)
            switch code {
            case .unauthenticated:
                return MemorialChatError.notSignedIn
            case .notFound:
                return MemorialChatError.notFound
            case .failedPrecondition:
                return MemorialChatError.precondition(detail)
            case .invalidArgument:
                return MemorialChatError.invalid(detail)
            default:
                return MemorialChatError.underlying(detail)
            }
        }
        return MemorialChatError.underlying(
            MemorialChatErrors.detailOrEmpty(error.localizedDescription)
        )
    }
}

enum MemorialChatError: LocalizedError {
    case notSignedIn
    case notFound
    case precondition(String)
    case invalid(String)
    case underlying(String)

    var errorDescription: String? {
        switch self {
        case .notSignedIn:
            return "Sign in required"
        case .notFound:
            return "Memorial space not available"
        case .precondition(let message), .invalid(let message), .underlying(let message):
            return message
        }
    }
}
