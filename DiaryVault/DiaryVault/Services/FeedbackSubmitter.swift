import Foundation
import FirebaseCore
import FirebaseFunctions

/// Settings「意見提供」— Cloud Function `submitAppFeedback`.
/// Recipient address is server-only (never shown in UI / never in client payloads beyond the call).
enum FeedbackSubmitter {
    static let functionsRegion = "asia-east1"
    private static let callableName = "submitAppFeedback"

    enum SubmitError: Error {
        case empty
        case unavailable
        case failed
    }

    @MainActor
    static func submit(message: String) async throws {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 3 else { throw SubmitError.empty }

        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseBootstrap.hasGoogleServiceInfoPlist, FirebaseApp.app() != nil else {
            throw SubmitError.unavailable
        }

        let functions = Functions.functions(region: functionsRegion)
        let payload: [String: Any] = [
            "message": trimmed,
            "platform": "ios",
            "appVersion": Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "",
        ]

        do {
            _ = try await functions.httpsCallable(callableName).call(payload)
        } catch {
            throw mapError(error)
        }
    }

    private static func mapError(_ error: Error) -> SubmitError {
        let ns = error as NSError
        // Functions error domain codes mirror gRPC / FirebaseFunctions
        if ns.domain == FunctionsErrorDomain {
            switch FunctionsErrorCode(rawValue: ns.code) {
            case .invalidArgument:
                return .empty
            case .failedPrecondition, .notFound:
                return .unavailable
            default:
                return .failed
            }
        }
        let msg = ns.localizedDescription
        if msg.localizedCaseInsensitiveContains("NOT_FOUND") {
            return .unavailable
        }
        return .failed
    }
}
