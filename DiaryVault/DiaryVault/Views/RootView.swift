import SwiftUI
import FirebaseAuth

struct RootView: View {
    @EnvironmentObject private var appState: AppState
    @EnvironmentObject private var account: AccountSession

    var body: some View {
        Group {
            if !appState.didCompleteOnboarding {
                OnboardingView()
            } else if !account.isSignedIn {
                AuthGateView()
            } else if needsPostLoginDisplayName {
                PostLoginDisplayNameView()
            } else {
                MainTabView()
            }
        }
        // No animation on computed `needsPostLoginDisplayName` — keeps type-checker simple
        // next to the post-login name Form (compiler crash work around).
        .onAppear { seedDisplayNameFromExistingIdentity() }
        .onChange(of: account.userID) { _, _ in
            seedDisplayNameFromExistingIdentity()
        }
        .onChange(of: account.firebaseAuthUID) { _, _ in
            seedDisplayNameFromExistingIdentity()
        }
        .onChange(of: account.fullName) { _, _ in
            seedDisplayNameFromExistingIdentity()
        }
    }

    /// True for new phone **or** Apple accounts with no name yet. Existing named users skip.
    private var needsPostLoginDisplayName: Bool {
        guard account.isSignedIn else { return false }
        if hasResolvedDisplayName { return false }
        let uid = account.firebaseAuthUID ?? account.userID
        guard let uid, !uid.isEmpty else { return false }
        if appState.didSkipDisplayNamePrompt(for: uid) { return false }
        return true
    }

    private var hasResolvedDisplayName: Bool {
        let local = appState.displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !local.isEmpty { return true }
        let session = (account.fullName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !session.isEmpty { return true }
        let auth = (Auth.auth().currentUser?.displayName ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return !auth.isEmpty
    }

    /// Returning users / Apple-provided names: copy into local Settings identity and skip the gate.
    private func seedDisplayNameFromExistingIdentity() {
        guard account.isSignedIn else { return }
        guard appState.displayName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }

        if let session = account.fullName?.trimmingCharacters(in: .whitespacesAndNewlines), !session.isEmpty {
            appState.displayName = session
            return
        }
        if let auth = Auth.auth().currentUser?.displayName?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !auth.isEmpty {
            appState.displayName = auth
            if account.fullName == nil || account.fullName?.isEmpty == true {
                Task { await account.updateDisplayName(auth) }
            }
        }
    }
}

struct MainTabView: View {
    @EnvironmentObject private var localization: LocalizationManager
    @EnvironmentObject private var memorial: MemorialModeStore
    @State private var tab = 0

    private var memorialShell: Bool {
        memorial.isCooling || memorial.isActive
    }

    var body: some View {
        VStack(spacing: 0) {
            // Memorial shell embeds its own status strip — skip the legacy top banner.
            if !memorialShell {
                if memorial.isCooling {
                    memorialBanner(localization.text("memorial.banner.cooling"))
                } else if memorial.isActive {
                    memorialBanner(localization.text("memorial.banner.active"))
                }
            }

            Group {
                if memorialShell {
                    TabView(selection: $tab) {
                        NavigationStack {
                            AuthorMemorialView()
                        }
                        .tabItem {
                            Label(localization.text("tab.memorial"), systemImage: "heart")
                        }
                        .tag(0)

                        SettingsView()
                            .tabItem {
                                Label(localization.text("tab.settings"), systemImage: "gearshape")
                            }
                            .tag(1)
                    }
                } else {
                    TabView(selection: $tab) {
                        DiaryListView()
                            .tabItem {
                                Label(localization.text("tab.vault"), systemImage: "book.closed.fill")
                            }
                            .tag(0)

                        MirrorChatView()
                            .tabItem {
                                Label(localization.text("tab.mirror"), systemImage: "circle.lefthalf.filled")
                            }
                            .tag(1)

                        SettingsView()
                            .tabItem {
                                Label(localization.text("tab.settings"), systemImage: "gearshape")
                            }
                            .tag(2)
                    }
                }
            }
            .tint(VaultTheme.seal)
            // Keep tab bar reachable while phone/OTP number pad is up (pad would otherwise cover Mirror).
            .ignoresSafeArea(.keyboard, edges: .bottom)
            .onChange(of: tab) { _, _ in
                KeyboardDismiss.resign()
            }
            .onChange(of: memorialShell) { _, isMemorial in
                if isMemorial {
                    if tab > 1 { tab = 1 }
                } else if tab > 2 {
                    tab = 2
                }
            }
        }
    }

    private func memorialBanner(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 13))
            .foregroundStyle(VaultTheme.ink)
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(VaultTheme.seal.opacity(0.12))
    }
}
