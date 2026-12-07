import SwiftUI
import PhotosUI
import UIKit
import UniformTypeIdentifiers

/// Internal Settings dumps (Firebase project / Auth UID / product IDs / reset onboarding).
/// Keep `false` until brand launch — DEBUG alone must not surface this to testers or customers.
private enum SettingsDeveloperTools {
    static let isVisible = false
}

struct SettingsView: View {
    @EnvironmentObject private var localization: LocalizationManager
    @EnvironmentObject private var appState: AppState
    @EnvironmentObject private var account: AccountSession
    @EnvironmentObject private var subscriptions: SubscriptionStore
    @EnvironmentObject private var diaryStore: DiaryStore
    @EnvironmentObject private var memorial: MemorialModeStore

    @State private var showPaywall = false
    @State private var showDeleteConfirm = false
    @State private var showPrivacySheet = false
    @State private var isDataTransferExpanded = false
    @State private var exportError: String?
    @State private var deleteOutcomeMessage: String?
    @State private var isDeleting = false
    @State private var showImportConfirm = false
    @State private var showImportPicker = false
    @State private var importResultMessage: String?
    @State private var importError: String?
    @State private var isImporting = false
    /// Draft for Settings「名稱」dialog — Confirm commits via `updateDisplayName` (#149).
    @State private var nameDraft: String = ""
    @State private var showNameEdit = false
    /// Change linked phone — sheet with dial + OTP (mirrors name-row affordance).
    @State private var showChangePhone = false
    /// Direct Settings「已連結 Apple」link — status / error after system SIWA (no intermediate sheet).
    @State private var isLinkingApple = false
    @State private var appleLinkStatusMessage: String?
    /// Settings「意見提供」— sheet (multiline + optional photos); submit via Cloud Function (no address in UI).
    @State private var showFeedbackSheet = false
    @State private var feedbackDraft: String = ""
    @State private var feedbackImages: [UIImage] = []
    @State private var isSubmittingFeedback = false
    @State private var feedbackStatusMessage: String?

    var body: some View {
        NavigationStack {
            ZStack {
                VaultBackground()

                Form {
                    accountSection

                    if !account.isSignedIn {
                        signInSection
                    } else if account.hasLiveFirebaseAuth {
                        linkSections
                    }

                    // Subscription before sync — plan first, then cloud status.
                    billingSection
                    cloudSection
                    dataSection
                    languageSection
                    adviceSection
                    // Vault: display name / memorial stub when set, plus 30-day recently deleted (Android parity).
                    vaultSection
                    // Legal last so Privacy / EULA clear the tab bar with bottom inset below.
                    legalSection
                    #if DEBUG
                    if SettingsDeveloperTools.isVisible {
                        developerSection
                    }
                    #endif
                }
                .scrollContentBackground(.hidden)
                // Footers removed — modest gap (between .compact and default) so sections breathe without gray blurbs.
                .listSectionSpacing(16)
                // numberPad has no Return — drag/scroll resigns; PhoneOTPLoginForm owns tap-to-dismiss.
                // Do NOT attach SwiftUI simultaneousGesture TapGesture on this Form — it steals
                // Button / Link hits (Sync / Export / Delete / Paywall / Legal all went dead).
                .scrollDismissesKeyboard(.immediately)
                .resignKeyboardOnAnyTap()
                .contentMargins(.bottom, 36, for: .scrollContent)
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    Color.clear.frame(height: 12)
                        .accessibilityHidden(true)
                }
            }
            .navigationTitle(localization.text("settings.title"))
            .task {
                await memorial.refresh(uid: account.firebaseAuthUID)
            }
            .onDisappear {
                KeyboardDismiss.resign()
            }
            .sheet(isPresented: $showPaywall) {
                PaywallView()
                    .environmentObject(localization)
                    .environmentObject(subscriptions)
            }
            .sheet(isPresented: $showPrivacySheet) {
                PrivacyPolicySheet()
                    .environmentObject(localization)
            }
            .confirmationDialog(
                localization.text("settings.data.deleteAccount.title"),
                isPresented: $showDeleteConfirm,
                titleVisibility: .visible
            ) {
                Button(localization.text("settings.data.deleteAccount.confirm"), role: .destructive) {
                    Task { await performDeleteAccount() }
                }
                Button(localization.text("common.cancel"), role: .cancel) {}
            } message: {
                Text(localization.text("settings.data.deleteAccount.message"))
            }
            .confirmationDialog(
                localization.text("settings.data.import.confirmTitle"),
                isPresented: $showImportConfirm,
                titleVisibility: .visible
            ) {
                Button(localization.text("settings.data.import.confirm")) {
                    showImportPicker = true
                }
                Button(localization.text("common.cancel"), role: .cancel) {}
            } message: {
                Text(localization.text("settings.data.import.confirmMessage"))
            }
            .alert(
                localization.text("settings.account.identity"),
                isPresented: $showNameEdit
            ) {
                TextField(
                    localization.text("auth.displayName.placeholder"),
                    text: $nameDraft
                )
                Button(localization.text("common.confirm")) {
                    commitDisplayNameEdit()
                }
                Button(localization.text("common.cancel"), role: .cancel) {}
            }
            .sheet(isPresented: $showChangePhone) {
                NavigationStack {
                    Form {
                        Section {
                            Text(
                                String(
                                    format: localization.text("settings.account.change.phone.current"),
                                    resolvedLinkedPhoneLabel
                                )
                            )
                            .font(.system(size: 14))
                            .foregroundStyle(VaultTheme.inkMuted)
                            Text(localization.text("settings.account.change.phone.banner"))
                                .font(.system(size: 14, weight: .medium))
                                .foregroundStyle(VaultTheme.seal)
                                .fixedSize(horizontal: false, vertical: true)
                            PhoneOTPLoginForm(chrome: .settings, mode: .change) {
                                showChangePhone = false
                            }
                            .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16))
                        } header: {
                            Text(localization.text("settings.account.change.phone.title"))
                        }
                    }
                    .scrollContentBackground(.hidden)
                    .background(VaultBackground())
                    .navigationTitle(localization.text("settings.account.change.phone.title"))
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(localization.text("common.cancel")) {
                                showChangePhone = false
                            }
                        }
                    }
                }
                .environmentObject(localization)
                .environmentObject(account)
                .environmentObject(appState)
            }
            .alert(
                localization.text("settings.account.link.apple.title"),
                isPresented: Binding(
                    get: { appleLinkStatusMessage != nil },
                    set: { if !$0 { appleLinkStatusMessage = nil } }
                )
            ) {
                Button(localization.text("common.ok"), role: .cancel) {
                    appleLinkStatusMessage = nil
                }
            } message: {
                Text(appleLinkStatusMessage ?? "")
            }
            .sheet(isPresented: $showFeedbackSheet) {
                FeedbackSheet(
                    draft: $feedbackDraft,
                    images: $feedbackImages,
                    isSubmitting: isSubmittingFeedback,
                    onCancel: {
                        showFeedbackSheet = false
                        feedbackDraft = ""
                        feedbackImages = []
                    },
                    onSubmit: { Task { await submitFeedback() } }
                )
                .environmentObject(localization)
                .presentationDetents([.medium, .large])
                .interactiveDismissDisabled(isSubmittingFeedback)
            }
            .alert(
                localization.text("settings.feedback.title"),
                isPresented: Binding(
                    get: { feedbackStatusMessage != nil },
                    set: { if !$0 { feedbackStatusMessage = nil } }
                )
            ) {
                Button(localization.text("common.ok"), role: .cancel) {
                    feedbackStatusMessage = nil
                }
            } message: {
                Text(feedbackStatusMessage ?? "")
            }
            .fileImporter(
                isPresented: $showImportPicker,
                allowedContentTypes: [.json, .plainText],
                allowsMultipleSelection: false
            ) { result in
                handleImportPicker(result)
            }
        }
    }

    // MARK: - Sections

    private var accountSection: some View {
        Section {
            if account.isSignedIn {
                LabeledContent(localization.text("settings.account.status")) {
                    Text(localization.text("settings.account.signedIn"))
                        .foregroundStyle(VaultTheme.inkMuted)
                }
                Button {
                    syncNameDraftFromState()
                    showNameEdit = true
                } label: {
                    HStack(spacing: 8) {
                        Text(localization.text("settings.account.identity"))
                            .foregroundStyle(VaultTheme.ink)
                        Spacer(minLength: 8)
                        Text(resolvedDisplayNameLabel)
                            .foregroundStyle(VaultTheme.inkMuted)
                            .lineLimit(1)
                        Image(systemName: "chevron.right")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(VaultTheme.inkMuted.opacity(0.55))
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityHint(localization.text("common.edit"))
                LabeledContent(localization.text("settings.account.provider")) {
                    Text(providerLabel)
                        .foregroundStyle(VaultTheme.inkMuted)
                }
                if account.hasLiveFirebaseAuth {
                    if account.hasLinkedPhone {
                        Button {
                            showChangePhone = true
                        } label: {
                            HStack(spacing: 8) {
                                Text(localization.text("settings.account.linked.phone"))
                                    .foregroundStyle(VaultTheme.ink)
                                Spacer(minLength: 8)
                                Text(resolvedLinkedPhoneLabel)
                                    .foregroundStyle(VaultTheme.inkMuted)
                                    .lineLimit(1)
                                Image(systemName: "chevron.right")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(VaultTheme.inkMuted.opacity(0.55))
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityHint(localization.text("common.edit"))
                    } else {
                        LabeledContent(localization.text("settings.account.linked.phone")) {
                            Text(localization.text("settings.account.linked.no"))
                                .foregroundStyle(VaultTheme.seal)
                        }
                    }
                    if account.hasLinkedApple {
                        // Linked: status only — no empty「連結 Apple」drill-in / unlink page.
                        LabeledContent(localization.text("settings.account.linked.apple")) {
                            Text(localization.text("settings.account.linked.yes"))
                                .foregroundStyle(VaultTheme.inkMuted)
                        }
                    } else {
                        // Tap → system Sign in with Apple directly (no intermediate「連結 Apple」sheet).
                        Button {
                            Task { await startAppleLinkFromSettings() }
                        } label: {
                            HStack(spacing: 8) {
                                Text(localization.text("settings.account.linked.apple"))
                                    .foregroundStyle(VaultTheme.ink)
                                Spacer(minLength: 8)
                                Text(localization.text("settings.account.linked.no"))
                                    .foregroundStyle(VaultTheme.seal)
                                    .lineLimit(1)
                                if isLinkingApple {
                                    ProgressView()
                                        .controlSize(.small)
                                } else {
                                    Image(systemName: "chevron.right")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(VaultTheme.inkMuted.opacity(0.55))
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .disabled(isLinkingApple)
                        .accessibilityHint(localization.text("settings.account.link.apple.title"))
                    }
                }
                settingsActionButton(titleKey: "settings.account.signOut", role: .destructive) {
                    account.signOut()
                }
            } else {
                Text(localization.text("settings.account.signedOut"))
                    .foregroundStyle(VaultTheme.inkMuted)
            }
        } header: {
            Text(localization.text("settings.section.account"))
        }
    }

    private var signInSection: some View {
        Section {
            PhoneOTPLoginForm(chrome: .settings)
                .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16))

            AppleSignInBackupView(chrome: .settings)
                .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 12, trailing: 16))
        } header: {
            Text(localization.text("settings.section.accountPhone"))
        }
    }

    @ViewBuilder
    private var linkSections: some View {
        if account.needsPhoneLink {
            Section {
                Text(localization.text("settings.account.link.phone.banner"))
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(VaultTheme.seal)
                    .fixedSize(horizontal: false, vertical: true)

                PhoneOTPLoginForm(chrome: .settings, mode: .link)
                    .listRowInsets(EdgeInsets(top: 12, leading: 16, bottom: 12, trailing: 16))
            } header: {
                Text(localization.text("settings.account.link.phone.title"))
            }
        }
        if account.hasLinkedPhone && account.hasLinkedApple {
            Section {
                Text(localization.text("settings.account.link.bothDone"))
                    .font(.system(size: 13))
                    .foregroundStyle(VaultTheme.inkMuted)
            } header: {
                Text(localization.text("settings.section.accountLink"))
            }
        }
    }

    private var cloudSection: some View {
        Section {
            LabeledContent(localization.text("settings.cloud.status")) {
                Text(cloudSyncStatusLabel)
                    .foregroundStyle(VaultTheme.inkMuted)
                    .multilineTextAlignment(.trailing)
            }
            if let err = diaryStore.lastCloudSyncError, !err.isEmpty {
                Text(customerFacingSyncError(err))
                    .font(.system(size: 13))
                    .foregroundStyle(VaultTheme.seal)
            }
            settingsActionButton(titleKey: "settings.cloud.syncNow") {
                diaryStore.scheduleSynchronize()
            }
            .disabled(!account.hasLiveFirebaseAuth)
        } header: {
            Text(localization.text("settings.section.cloud"))
        }
    }

    private var billingSection: some View {
        Section {
            LabeledContent(localization.text("settings.billing.plan")) {
                Text(billingPlanLabel)
                    .foregroundStyle(VaultTheme.inkMuted)
            }
            if let exp = subscriptions.expirationDate {
                LabeledContent(localization.text("settings.billing.expires")) {
                    Text(exp, style: .date)
                        .foregroundStyle(VaultTheme.inkMuted)
                }
            }
            settingsActionButton(titleKey: "settings.billing.manage") {
                showPaywall = true
            }
        } header: {
            Text(localization.text("settings.section.billing"))
        }
    }

    private var dataSection: some View {
        Section {
            DisclosureGroup(isExpanded: $isDataTransferExpanded) {
                settingsActionButton(titleKey: "settings.data.export") {
                    presentExportShareSheet()
                }
                if let exportError {
                    Text(exportError)
                        .font(.system(size: 13))
                        .foregroundStyle(VaultTheme.seal)
                }
                if account.isSignedIn {
                    settingsActionButton(titleKey: "settings.data.import") {
                        importError = nil
                        importResultMessage = nil
                        showImportConfirm = true
                    }
                    .disabled(isImporting)
                } else {
                    Text(localization.text("settings.data.import.signInRequired"))
                        .font(.system(size: 13))
                        .foregroundStyle(VaultTheme.inkMuted)
                }
                if let importResultMessage {
                    Text(importResultMessage)
                        .font(.system(size: 13))
                        .foregroundStyle(VaultTheme.inkMuted)
                }
                if let importError {
                    Text(importError)
                        .font(.system(size: 13))
                        .foregroundStyle(VaultTheme.seal)
                }
            } label: {
                Text(localization.text("settings.data.transfer"))
                    .foregroundStyle(VaultTheme.ink)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .tint(VaultTheme.seal)

            if account.isSignedIn {
                settingsActionButton(titleKey: "settings.data.deleteAccount", role: .destructive) {
                    showDeleteConfirm = true
                }
                .disabled(isDeleting)
            }
            if let deleteOutcomeMessage {
                Text(deleteOutcomeMessage)
                    .font(.system(size: 13))
                    .foregroundStyle(VaultTheme.inkMuted)
            }
        } header: {
            Text(localization.text("settings.section.data"))
        }
    }

    private var legalSection: some View {
        Section {
            if let privacy = LegalConfig.privacyPolicyURL {
                settingsLinkRow(
                    titleKey: "settings.legal.privacy",
                    destination: privacy
                )
            } else {
                settingsActionButton(titleKey: "settings.legal.privacy") {
                    showPrivacySheet = true
                }
            }
            settingsLinkRow(
                titleKey: "settings.legal.terms",
                destination: LegalConfig.effectiveTermsURL
            )
            settingsActionButton(titleKey: "settings.feedback") {
                feedbackDraft = ""
                feedbackImages = []
                showFeedbackSheet = true
            }
        } header: {
            Text(localization.text("settings.section.legal"))
        }
    }

    private var languageSection: some View {
        Section {
            Picker(localization.text("settings.language"), selection: $localization.language) {
                ForEach(AppLanguage.allCases) { lang in
                    Text(lang.displayName).tag(lang)
                }
            }
        } header: {
            Text(localization.text("settings.section.language"))
        }
    }

    private var adviceSection: some View {
        Section {
            Toggle(isOn: $appState.gentleRemindersEnabled) {
                Text(localization.text("settings.reminders"))
            }
            .tint(VaultTheme.seal)
        } header: {
            Text(localization.text("settings.section.advice"))
        }
    }

    private var recentlyDeletedCount: Int {
        diaryStore.recentlyDeleted().count
    }

    private var vaultSection: some View {
        Section {
            if !appState.displayName.isEmpty {
                LabeledContent(localization.text("settings.name")) {
                    Text(appState.displayName)
                }
            }
            NavigationLink {
                MemorialModeView()
            } label: {
                HStack {
                    Text(localization.text("memorial.title"))
                        .foregroundStyle(VaultTheme.ink)
                    Spacer()
                    Text(memorialStatusLabel)
                        .foregroundStyle(VaultTheme.inkMuted)
                        .font(.system(size: 13))
                }
            }
            NavigationLink {
                FindMemorialView()
            } label: {
                Text(localization.text("memorial.find.title"))
                    .foregroundStyle(VaultTheme.ink)
            }
            NavigationLink {
                RecentlyDeletedView()
            } label: {
                HStack {
                    Text(localization.text("settings.vault.recentlyDeleted"))
                        .foregroundStyle(VaultTheme.ink)
                    Spacer()
                    if recentlyDeletedCount > 0 {
                        Text("\(recentlyDeletedCount)")
                            .foregroundStyle(VaultTheme.inkMuted)
                    }
                }
            }
        } header: {
            Text(localization.text("settings.section.vault"))
        }
    }

    private var memorialStatusLabel: String {
        switch memorial.status {
        case .none: return ""
        case .cooling: return localization.text("memorial.status.cooling")
        case .active: return localization.text("memorial.status.active")
        }
    }

    #if DEBUG
    /// Builder-only dumps — gated by ``SettingsDeveloperTools/isVisible`` (off until brand launch).
    /// Never compile into Release; never show in DEBUG until the flag is flipped.
    private var developerCloudProjectID: String? {
        diaryStore.lastCloudSyncProjectID
            ?? DiaryCloudSync.firebaseProjectID
            ?? AuthConfig.firebaseProjectID
    }

    private var developerSection: some View {
        Section {
            if let projectID = developerCloudProjectID {
                LabeledContent(localization.text("settings.cloud.project")) {
                    Text(projectID)
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundStyle(VaultTheme.inkMuted)
                        .textSelection(.enabled)
                }
            }
            if let uid = account.firebaseAuthUID, !uid.isEmpty {
                LabeledContent(localization.text("settings.cloud.uid")) {
                    Text(uid)
                        .font(.system(size: 11, design: .monospaced))
                        .foregroundStyle(VaultTheme.inkMuted)
                        .lineLimit(2)
                        .textSelection(.enabled)
                }
            }
            if let productID = subscriptions.activeProductID {
                LabeledContent(localization.text("settings.billing.product")) {
                    Text(productID)
                        .font(.system(size: 12, design: .monospaced))
                        .foregroundStyle(VaultTheme.inkMuted)
                        .lineLimit(1)
                }
            }
            Button(localization.text("settings.resetOnboarding")) {
                appState.resetOnboardingForDemo()
            }
            .foregroundStyle(VaultTheme.seal)
        } header: {
            Text(localization.text("settings.section.developer"))
        }
    }
    #endif

    // MARK: - Labels

    private var providerLabel: String {
        if account.hasLinkedPhone && account.hasLinkedApple {
            return localization.text("settings.account.provider.both")
        }
        switch account.provider {
        case .phone:
            return localization.text("settings.account.provider.phone")
        case .apple:
            return localization.text("settings.account.provider.apple")
        case .local:
            return localization.text("settings.account.provider.local")
        case .none:
            return "—"
        }
    }

    private var cloudSyncStatusLabel: String {
        if account.hasLiveFirebaseAuth {
            if diaryStore.lastCloudSyncError != nil {
                return localization.text("settings.cloud.status.error")
            }
            if diaryStore.lastCloudSyncAt != nil {
                return localization.text("settings.cloud.status.synced")
            }
            return localization.text("settings.cloud.status.pending")
        }
        if account.isSignedIn {
            return localization.text("settings.cloud.status.localSession")
        }
        return localization.text("settings.cloud.status.signedOut")
    }

    private var billingPlanLabel: String {
        switch subscriptions.tier {
        case .free:
            return localization.text("settings.billing.free")
        case .authorPlus:
            return localization.text("settings.billing.active")
        case .authorPro:
            return localization.text("settings.billing.pro")
        }
    }

    /// Full-row Form action — borderless + contentShape so seal-colored rows stay tappable.
    private func settingsActionButton(
        titleKey: String,
        role: ButtonRole? = nil,
        action: @escaping () -> Void
    ) -> some View {
        Button(role: role, action: action) {
            Text(localization.text(titleKey))
                .foregroundStyle(role == .destructive ? Color.red : VaultTheme.seal)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
    }

    /// Legal / external links with the same full-row hit target as action buttons.
    private func settingsLinkRow(titleKey: String, destination: URL) -> some View {
        Link(destination: destination) {
            Text(localization.text(titleKey))
                .foregroundStyle(VaultTheme.seal)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
    }

    /// Avoid dumping raw Firestore / permission stack traces into Settings.
    private func customerFacingSyncError(_ raw: String) -> String {
        let lower = raw.lowercased()
        if lower.contains("permission") || lower.contains("unauthenticated") {
            return localization.text("settings.cloud.status.error.friendly")
        }
        if raw.count > 120 {
            return localization.text("settings.cloud.status.error.friendly")
        }
        return raw
    }

    private func presentExportShareSheet() {
        exportError = nil
        do {
            let url = try diaryStore.makeExportFileURL()
            guard let presenter = Self.topViewController() else {
                exportError = localization.text("settings.data.export.error")
                return
            }
            let activity = UIActivityViewController(
                activityItems: [
                    VaultExportActivityItem(
                        fileURL: url,
                        subject: localization.text("settings.data.export.shareSubject")
                    )
                ],
                applicationActivities: nil
            )
            if let popover = activity.popoverPresentationController {
                popover.sourceView = presenter.view
                popover.sourceRect = CGRect(
                    x: presenter.view.bounds.midX,
                    y: presenter.view.bounds.midY,
                    width: 0,
                    height: 0
                )
                popover.permittedArrowDirections = []
            }
            presenter.present(activity, animated: true)
        } catch {
            exportError = localization.text("settings.data.export.error")
        }
    }

    private static func topViewController(
        base: UIViewController? = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap(\.windows)
            .first(where: \.isKeyWindow)?
            .rootViewController
    ) -> UIViewController? {
        if let nav = base as? UINavigationController {
            return topViewController(base: nav.visibleViewController)
        }
        if let tab = base as? UITabBarController {
            return topViewController(base: tab.selectedViewController)
        }
        if let presented = base?.presentedViewController {
            return topViewController(base: presented)
        }
        return base
    }

    private func handleImportPicker(_ result: Result<[URL], Error>) {
        importError = nil
        importResultMessage = nil
        switch result {
        case .failure:
            importError = localization.text("settings.data.import.error")
        case .success(let urls):
            guard let url = urls.first else {
                importError = localization.text("settings.data.import.error")
                return
            }
            isImporting = true
            defer { isImporting = false }
            do {
                let outcome = try diaryStore.importVaultJSON(from: url)
                importResultMessage = String(
                    format: localization.text("settings.data.import.result"),
                    outcome.added,
                    outcome.skippedDuplicates,
                    outcome.totalInFile
                )
                if outcome.mediaStripped > 0 {
                    importResultMessage = (importResultMessage ?? "")
                        + "\n"
                        + String(
                            format: localization.text("settings.data.import.mediaNote"),
                            outcome.mediaStripped
                        )
                }
            } catch {
                importError = localization.text("settings.data.import.error")
            }
        }
    }

    private var resolvedDisplayNameLabel: String {
        let fromState = appState.displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        if !fromState.isEmpty { return fromState }
        let fromAccount = (account.fullName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if !fromAccount.isEmpty { return fromAccount }
        return localization.text("auth.displayName.placeholder")
    }

    private var resolvedLinkedPhoneLabel: String {
        if let phone = account.phoneE164?.trimmingCharacters(in: .whitespacesAndNewlines),
           !phone.isEmpty {
            return PhoneNumberNormalizer.maskedDisplay(phone)
        }
        if let authPhone = AuthPhoneFallback.currentPhoneNumber()?
            .trimmingCharacters(in: .whitespacesAndNewlines),
           !authPhone.isEmpty {
            return PhoneNumberNormalizer.maskedDisplay(authPhone)
        }
        return localization.text("settings.account.linked.yes")
    }

    private func syncNameDraftFromState() {
        let resolved = appState.displayName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (account.fullName ?? "")
            : appState.displayName
        nameDraft = resolved
    }

    private func commitDisplayNameEdit() {
        let trimmed = nameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let current = appState.displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed != current else { return }
        appState.displayName = trimmed
        Task { await account.updateDisplayName(trimmed) }
    }

    /// Settings「已連結 Apple」／否 — open system SIWA immediately; keep row status, skip drill-in sheet.
    @MainActor
    private func startAppleLinkFromSettings() async {
        guard !isLinkingApple else { return }
        isLinkingApple = true
        defer { isLinkingApple = false }
        appleLinkStatusMessage = nil

        let authResult = await AppleSignInCoordinator.performAuthorization()
        do {
            try await AppleSignInCoordinator.handle(
                result: authResult,
                account: account,
                preferredDisplayName: appState.displayName.isEmpty ? nil : appState.displayName,
                mode: .link
            )
            if let name = account.fullName, !name.isEmpty, appState.displayName.isEmpty {
                appState.displayName = name
            }
            appleLinkStatusMessage = localization.text("settings.account.link.apple.success")
        } catch let error as AppleSignInError {
            if case .canceled = error { return }
            appleLinkStatusMessage = mapAppleLinkError(error)
        } catch {
            appleLinkStatusMessage = localization.text("settings.account.link.apple.error")
        }
    }

    private func mapAppleLinkError(_ error: AppleSignInError) -> String {
        switch error {
        case .canceled:
            return ""
        case .credentialAlreadyInUse:
            return localization.text("settings.account.link.apple.alreadyInUse")
                + "\n"
                + localization.text("settings.account.link.mergeGuidance")
        case .providerAlreadyLinked:
            return localization.text("settings.account.link.apple.alreadyLinked")
        case .notSignedInForLink:
            return localization.text("settings.account.link.needSignedIn")
        default:
            return localization.text("settings.account.link.apple.error")
        }
    }

    @MainActor
    private func submitFeedback() async {
        let trimmed = feedbackDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.count >= 3 else {
            feedbackStatusMessage = localization.text("settings.feedback.empty")
            return
        }
        guard feedbackImages.count <= FeedbackSubmitter.maxImages else {
            feedbackStatusMessage = localization.text("settings.feedback.photos.max")
            return
        }
        isSubmittingFeedback = true
        defer { isSubmittingFeedback = false }
        let encoded = feedbackImages.compactMap { FeedbackSubmitter.encodeImage($0) }
        if !feedbackImages.isEmpty && encoded.isEmpty {
            feedbackStatusMessage = localization.text("settings.feedback.photos.failed")
            return
        }
        do {
            try await FeedbackSubmitter.submit(message: trimmed, images: encoded)
            showFeedbackSheet = false
            feedbackDraft = ""
            feedbackImages = []
            feedbackStatusMessage = localization.text("settings.feedback.done")
        } catch FeedbackSubmitter.SubmitError.empty {
            feedbackStatusMessage = localization.text("settings.feedback.empty")
        } catch FeedbackSubmitter.SubmitError.tooManyImages {
            feedbackStatusMessage = localization.text("settings.feedback.photos.max")
        } catch {
            feedbackStatusMessage = localization.text("settings.feedback.error")
        }
    }

    @MainActor
    private func performDeleteAccount() async {
        isDeleting = true
        defer { isDeleting = false }
        deleteOutcomeMessage = nil
        // Recommend export first is in the dialog copy; purge cloud while Auth is live, then wipe local + session.
        await diaryStore.deleteAllEntries(purgeCloud: true)
        let outcome = await account.deleteAccount()
        appState.clearIdentityAfterAccountDeletion()
        switch outcome {
        case .deletedRemote, .localOnly:
            deleteOutcomeMessage = localization.text("settings.data.deleteAccount.done")
        case .requiresReauthentication:
            deleteOutcomeMessage = localization.text("settings.data.deleteAccount.reauth")
        case .remoteFailed:
            deleteOutcomeMessage = localization.text("settings.data.deleteAccount.remoteFailed")
        }
    }
}

/// Activity item so Mail/etc. get a subject while Files/Save get the JSON URL.
private final class VaultExportActivityItem: NSObject, UIActivityItemSource {
    let fileURL: URL
    let subject: String

    init(fileURL: URL, subject: String) {
        self.fileURL = fileURL
        self.subject = subject
    }

    func activityViewControllerPlaceholderItem(_ activityViewController: UIActivityViewController) -> Any {
        fileURL
    }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        itemForActivityType activityType: UIActivity.ActivityType?
    ) -> Any? {
        fileURL
    }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        subjectForActivityType activityType: UIActivity.ActivityType?
    ) -> String {
        subject
    }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        dataTypeIdentifierForActivityType activityType: UIActivity.ActivityType?
    ) -> String {
        "public.json"
    }
}

/// Confirm-dialog style sheet for multiline Settings feedback (Alert TextField is single-line only).
private struct FeedbackSheet: View {
    @EnvironmentObject private var localization: LocalizationManager
    @Binding var draft: String
    @Binding var images: [UIImage]
    var isSubmitting: Bool
    var onCancel: () -> Void
    var onSubmit: () -> Void

    @State private var pickerItems: [PhotosPickerItem] = []

    private var canSubmit: Bool {
        draft.trimmingCharacters(in: .whitespacesAndNewlines).count >= 3 && !isSubmitting
    }

    private var remainingPhotoSlots: Int {
        max(0, FeedbackSubmitter.maxImages - images.count)
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 16) {
                Text(localization.text("settings.feedback.message"))
                    .font(.system(size: 14))
                    .foregroundStyle(VaultTheme.inkMuted)
                    .fixedSize(horizontal: false, vertical: true)

                ZStack(alignment: .topLeading) {
                    if draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        Text(localization.text("settings.feedback.placeholder"))
                            .foregroundStyle(VaultTheme.inkMuted.opacity(0.7))
                            .padding(.horizontal, 14)
                            .padding(.vertical, 12)
                    }
                    TextEditor(text: $draft)
                        .scrollContentBackground(.hidden)
                        .frame(minHeight: 120)
                        .padding(8)
                        .disabled(isSubmitting)
                }
                .background(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .stroke(VaultTheme.inkMuted.opacity(0.35), lineWidth: 1)
                )

                if !images.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(Array(images.enumerated()), id: \.offset) { index, image in
                                ZStack(alignment: .topTrailing) {
                                    Image(uiImage: image)
                                        .resizable()
                                        .scaledToFill()
                                        .frame(width: 64, height: 64)
                                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                                    Button {
                                        guard !isSubmitting else { return }
                                        images.remove(at: index)
                                    } label: {
                                        Image(systemName: "xmark.circle.fill")
                                            .font(.system(size: 16))
                                            .foregroundStyle(.white, .black.opacity(0.55))
                                    }
                                    .disabled(isSubmitting)
                                    .offset(x: 4, y: -4)
                                }
                            }
                        }
                    }
                }

                Text(
                    String(
                        format: localization.text("settings.feedback.photos.hint"),
                        images.count,
                        FeedbackSubmitter.maxImages
                    )
                )
                .font(.system(size: 13))
                .foregroundStyle(VaultTheme.inkMuted)

                PhotosPicker(
                    selection: $pickerItems,
                    maxSelectionCount: max(1, remainingPhotoSlots),
                    matching: .images,
                    photoLibrary: .shared()
                ) {
                    Text(localization.text("settings.feedback.addPhotos"))
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(
                            remainingPhotoSlots > 0 && !isSubmitting
                                ? VaultTheme.seal
                                : VaultTheme.inkMuted
                        )
                }
                .disabled(remainingPhotoSlots <= 0 || isSubmitting)
                .onChange(of: pickerItems) { _, items in
                    guard !items.isEmpty else { return }
                    Task { await importPickedPhotos(items) }
                }

                Spacer(minLength: 0)
            }
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(VaultBackground())
            .navigationTitle(localization.text("settings.feedback.title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(localization.text("common.cancel"), action: onCancel)
                        .disabled(isSubmitting)
                }
                ToolbarItem(placement: .confirmationAction) {
                    if isSubmitting {
                        ProgressView()
                    } else {
                        Button(localization.text("settings.feedback.submit"), action: onSubmit)
                            .disabled(!canSubmit)
                            .fontWeight(.semibold)
                    }
                }
            }
        }
    }

    @MainActor
    private func importPickedPhotos(_ items: [PhotosPickerItem]) async {
        defer { pickerItems = [] }
        var working = images
        for item in items {
            guard working.count < FeedbackSubmitter.maxImages else { break }
            do {
                guard let data = try await item.loadTransferable(type: Data.self),
                      let image = UIImage(data: data)
                else { continue }
                working.append(image)
            } catch {
                continue
            }
        }
        images = working
    }
}

/// In-app privacy summary when a hosted privacy URL is not yet configured.
private struct PrivacyPolicySheet: View {
    @EnvironmentObject private var localization: LocalizationManager
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(localization.text("onboarding.privacy.title"))
                        .font(.system(size: 22, weight: .semibold, design: .serif))
                        .foregroundStyle(VaultTheme.ink)
                    Text(localization.text("onboarding.privacy.point1"))
                        .foregroundStyle(VaultTheme.inkMuted)
                    Text(localization.text("onboarding.privacy.point2"))
                        .foregroundStyle(VaultTheme.inkMuted)
                    Text(localization.text("onboarding.privacy.point3"))
                        .foregroundStyle(VaultTheme.inkMuted)
                    Text(localization.text("onboarding.privacy.residency"))
                        .foregroundStyle(VaultTheme.inkMuted)
                }
                .padding(24)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(VaultBackground())
            .navigationTitle(localization.text("settings.legal.privacy"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(localization.text("common.done")) { dismiss() }
                }
            }
        }
    }
}
