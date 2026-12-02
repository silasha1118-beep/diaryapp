import Foundation
import UIKit
import FirebaseCore
import FirebaseFunctions

/// Settings「意見提供」— Cloud Function `submitAppFeedback`.
/// Recipient address is server-only (never shown in UI / never in client payloads beyond the call).
/// Photos: max `maxImages` (5), JPEG-compressed before upload.
enum FeedbackSubmitter {
    static let functionsRegion = "asia-east1"
    private static let callableName = "submitAppFeedback"

    /// Must match Cloud Function `MAX_FEEDBACK_IMAGES`.
    static let maxImages = 5

    private static let maxPixel: CGFloat = 1280
    private static let jpegQuality: CGFloat = 0.72
    private static let maxEncodedBytes = 1 * 1024 * 1024

    struct FeedbackImage {
        let contentType: String
        let dataBase64: String
    }

    enum SubmitError: Error {
        case empty
        case tooManyImages
        case unavailable
        case failed
    }

    @MainActor
    static func submit(message: String, images: [FeedbackImage] = []) async throws {
        let trimmed = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 3 else { throw SubmitError.empty }
        guard images.count <= maxImages else { throw SubmitError.tooManyImages }

        FirebaseBootstrap.configureIfNeeded()
        guard FirebaseBootstrap.hasGoogleServiceInfoPlist, FirebaseApp.app() != nil else {
            throw SubmitError.unavailable
        }

        let functions = Functions.functions(region: functionsRegion)
        var payload: [String: Any] = [
            "message": trimmed,
            "platform": "ios",
            "appVersion": Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "",
        ]
        if !images.isEmpty {
            payload["images"] = images.map { img in
                [
                    "contentType": img.contentType,
                    "dataBase64": img.dataBase64,
                ]
            }
        }

        do {
            _ = try await functions.httpsCallable(callableName).call(payload)
        } catch {
            throw mapError(error)
        }
    }

    /// Compress a UIImage to JPEG base64 for the callable payload.
    static func encodeImage(_ image: UIImage) -> FeedbackImage? {
        let resized = resizedImage(image, maxPixel: maxPixel)
        guard let data = resized.jpegData(compressionQuality: jpegQuality),
              !data.isEmpty,
              data.count <= maxEncodedBytes
        else {
            return nil
        }
        return FeedbackImage(
            contentType: "image/jpeg",
            dataBase64: data.base64EncodedString()
        )
    }

    private static func resizedImage(_ image: UIImage, maxPixel: CGFloat) -> UIImage {
        let size = image.size
        let longest = max(size.width, size.height)
        guard longest > maxPixel, longest > 0 else { return image }
        let scale = maxPixel / longest
        let newSize = CGSize(
            width: max(1, floor(size.width * scale)),
            height: max(1, floor(size.height * scale))
        )
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: newSize))
        }
    }

    private static func mapError(_ error: Error) -> SubmitError {
        let ns = error as NSError
        // Functions error domain codes mirror gRPC / FirebaseFunctions
        if ns.domain == FunctionsErrorDomain {
            switch FunctionsErrorCode(rawValue: ns.code) {
            case .invalidArgument:
                let msg = ns.localizedDescription
                if msg.localizedCaseInsensitiveContains("photo")
                    || msg.localizedCaseInsensitiveContains("image")
                    || msg.localizedCaseInsensitiveContains("At most")
                {
                    return .tooManyImages
                }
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
