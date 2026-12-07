import Foundation
import Security
import AuthenticationServices
import CryptoKit
import FirebaseCore
import FirebaseAuth
import UIKit

/// Errors from the optional Sign in with Apple backup / link path.
enum AppleSignInError: LocalizedError, Equatable {
    case canceled
    case invalidCredential
    case notSignedInForLink
    /// This Apple ID is already tied to a different Firebase Auth user — do not overwrite.
    case credentialAlreadyInUse
    case providerAlreadyLinked
    case firebase(String)
    case underlying(String)

    var errorDescription: String? {
        switch self {
        case .canceled: return nil
        case .invalidCredential: return "Invalid Apple ID credential"
        case .notSignedInForLink: return "Sign in before linking Apple"
        case .credentialAlreadyInUse:
            return "This Apple ID is already linked to another account"
        case .providerAlreadyLinked:
            return "Apple is already linked to this account"
        case .firebase(let message): return message
        case .underlying(let message): return message
        }
    }
}

/// Builds the Sign in with Apple request (nonce) and completes local / Firebase session or link.
enum AppleSignInCoordinator {
    enum Mode: Equatable {
        /// `Auth.auth().signIn(with:)` — creates / opens an account.
        case signIn
        /// `currentUser.link(with:)` — keeps the same UID.
        case link
    }

    /// Random nonce for the current Apple authorization attempt (Firebase requires the raw value).
    @MainActor
    private static var currentNonce: String?

    /// Call before presenting `SignInWithAppleButton` / `ASAuthorizationAppleIDRequest`.
    @MainActor
    static func prepareRequest(_ request: ASAuthorizationAppleIDRequest) {
        let nonce = randomNonceString()
        currentNonce = nonce
        request.requestedScopes = [.fullName, .email]
        request.nonce = sha256(nonce)
    }

    /// Starts the system Sign in with Apple sheet from a Settings row (no intermediate link page).
    /// Retains the presenter until Apple returns success / failure / cancel.
    @MainActor
    static func performAuthorization() async -> Result<ASAuthorization, Error> {
        await AuthorizationPresenter().perform()
    }

    /// Handles the button / controller completion. Updates `AccountSession` on success.
    @MainActor
    static func handle(
        result: Result<ASAuthorization, Error>,
        account: AccountSession,
        preferredDisplayName: String?,
        mode: Mode = .signIn
    ) async throws {
        switch result {
        case .failure(let error):
            let ns = error as NSError
            if ns.domain == ASAuthorizationError.errorDomain,
               ns.code == ASAuthorizationError.canceled.rawValue {
                throw AppleSignInError.canceled
            }
            throw AppleSignInError.underlying(ns.localizedDescription)

        case .success(let authorization):
            guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential else {
                throw AppleSignInError.invalidCredential
            }

            let formatter = PersonNameComponentsFormatter()
            let appleName = formatter.string(from: credential.fullName ?? PersonNameComponents())
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let resolvedName: String? = {
                if !appleName.isEmpty { return appleName }
                if let preferredDisplayName, !preferredDisplayName.isEmpty { return preferredDisplayName }
                return nil
            }()

            FirebaseBootstrap.configureIfNeeded()
            if FirebaseBootstrap.hasGoogleServiceInfoPlist, FirebaseApp.app() != nil {
                switch mode {
                case .signIn:
                    try await signInWithFirebase(
                        credential: credential,
                        account: account,
                        fullName: resolvedName
                    )
                case .link:
                    try await linkWithFirebase(
                        credential: credential,
                        account: account,
                        fullName: resolvedName
                    )
                }
            } else {
                guard mode == .signIn else {
                    throw AppleSignInError.firebase(
                        "Firebase is required to link Apple to an existing account."
                    )
                }
                account.signInWithApple(
                    userID: credential.user,
                    email: credential.email,
                    fullName: resolvedName
                )
            }
            currentNonce = nil
        }
    }

    // MARK: - Firebase Auth

    @MainActor
    private static func signInWithFirebase(
        credential: ASAuthorizationAppleIDCredential,
        account: AccountSession,
        fullName: String?
    ) async throws {
        let oauth = try makeOAuthCredential(from: credential)

        do {
            let result = try await Auth.auth().signIn(with: oauth)
            let email = result.user.email ?? credential.email
            // Persist displayName on the Auth user so users/{uid}.displayName can be filled from Auth.
            if let fullName, !fullName.isEmpty,
               result.user.displayName == nil || result.user.displayName?.isEmpty == true {
                let change = result.user.createProfileChangeRequest()
                change.displayName = fullName
                try? await change.commitChanges()
            }
            account.signInWithApple(
                userID: result.user.uid,
                email: email,
                fullName: fullName
            )
        } catch {
            let message = (error as NSError).localizedDescription
            throw AppleSignInError.firebase(
                message.isEmpty ? "Firebase Apple sign-in failed." : message
            )
        }
    }

    /// Links Apple to the **current** Firebase user via `link(with:)` — UID must stay the same.
    @MainActor
    private static func linkWithFirebase(
        credential: ASAuthorizationAppleIDCredential,
        account: AccountSession,
        fullName: String?
    ) async throws {
        guard let user = Auth.auth().currentUser else {
            throw AppleSignInError.notSignedInForLink
        }
        let expectedUID = user.uid
        let oauth = try makeOAuthCredential(from: credential)

        do {
            let result = try await user.link(with: oauth)
            guard result.user.uid == expectedUID else {
                throw AppleSignInError.firebase("Account link changed UID unexpectedly.")
            }
            if let fullName, !fullName.isEmpty,
               result.user.displayName == nil || result.user.displayName?.isEmpty == true {
                let change = result.user.createProfileChangeRequest()
                change.displayName = fullName
                try? await change.commitChanges()
            }
            await account.refreshAfterProviderLink(displayName: fullName)
        } catch let error as AppleSignInError {
            throw error
        } catch {
            throw mapLinkError(error)
        }
    }

    @MainActor
    private static func makeOAuthCredential(
        from credential: ASAuthorizationAppleIDCredential
    ) throws -> AuthCredential {
        guard let nonce = currentNonce else {
            throw AppleSignInError.firebase("Missing Apple sign-in nonce. Try again.")
        }
        guard let tokenData = credential.identityToken,
              let idToken = String(data: tokenData, encoding: .utf8) else {
            throw AppleSignInError.firebase("Unable to fetch Apple identity token.")
        }
        return OAuthProvider.appleCredential(
            withIDToken: idToken,
            rawNonce: nonce,
            fullName: credential.fullName
        )
    }

    private static func mapLinkError(_ error: Error) -> AppleSignInError {
        let ns = error as NSError
        // Raw Int compare — same as SMSAuthProvider / AccountSession (no AuthErrorCode(rawValue:)).
        if FirebaseAuthErrorMap.matches(ns, .credentialAlreadyInUse) {
            // Do not sign in to the other account — surface a clear conflict.
            return .credentialAlreadyInUse
        }
        if FirebaseAuthErrorMap.matches(ns, .providerAlreadyLinked) {
            return .providerAlreadyLinked
        }
        let message = ns.localizedDescription.trimmingCharacters(in: .whitespacesAndNewlines)
        return .firebase(message.isEmpty ? "Firebase Apple link failed." : message)
    }

    // MARK: - Programmatic ASAuthorizationController

    /// Owns one Apple authorization attempt so Settings can skip the「連結 Apple」sheet.
    @MainActor
    private final class AuthorizationPresenter: NSObject,
        ASAuthorizationControllerDelegate,
        ASAuthorizationControllerPresentationContextProviding
    {
        private var continuation: CheckedContinuation<Result<ASAuthorization, Error>, Never>?
        /// Strong self while the system sheet is up — controller only keeps a weak delegate.
        private var selfRetain: AuthorizationPresenter?

        func perform() async -> Result<ASAuthorization, Error> {
            await withCheckedContinuation { continuation in
                self.continuation = continuation
                self.selfRetain = self

                let provider = ASAuthorizationAppleIDProvider()
                let request = provider.createRequest()
                AppleSignInCoordinator.prepareRequest(request)

                let controller = ASAuthorizationController(authorizationRequests: [request])
                controller.delegate = self
                controller.presentationContextProvider = self
                controller.performRequests()
            }
        }

        private func finish(_ result: Result<ASAuthorization, Error>) {
            continuation?.resume(returning: result)
            continuation = nil
            selfRetain = nil
        }

        func presentationAnchor(for controller: ASAuthorizationController) -> ASPresentationAnchor {
            let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
            if let key = scenes.flatMap(\.windows).first(where: \.isKeyWindow) {
                return key
            }
            if let first = scenes.flatMap(\.windows).first {
                return first
            }
            return ASPresentationAnchor()
        }

        func authorizationController(
            controller: ASAuthorizationController,
            didCompleteWithAuthorization authorization: ASAuthorization
        ) {
            finish(.success(authorization))
        }

        func authorizationController(
            controller: ASAuthorizationController,
            didCompleteWithError error: Error
        ) {
            finish(.failure(error))
        }
    }

    // MARK: - Nonce helpers (Firebase Auth docs)

    private static func randomNonceString(length: Int = 32) -> String {
        precondition(length > 0)
        var randomBytes = [UInt8](repeating: 0, count: length)
        let status = SecRandomCopyBytes(kSecRandomDefault, randomBytes.count, &randomBytes)
        if status != errSecSuccess {
            // Extremely rare — fall back so the request can still proceed locally.
            return UUID().uuidString.replacingOccurrences(of: "-", with: "")
        }
        let charset: [Character] = Array("0123456789ABCDEFGHIJKLMNOPQRSTUVXYZabcdefghijklmnopqrstuvwxyz-._")
        return String(randomBytes.map { charset[Int($0) % charset.count] })
    }

    private static func sha256(_ input: String) -> String {
        let data = Data(input.utf8)
        let hash = SHA256.hash(data: data)
        return hash.map { String(format: "%02x", $0) }.joined()
    }
}
