import SwiftUI

/// Settings「尋找紀念」— phone search → open guest memorial chat when cooling or active.
struct FindMemorialView: View {
    @EnvironmentObject private var localization: LocalizationManager
    @EnvironmentObject private var account: AccountSession

    @State private var dial: PhoneNumberNormalizer.RegionDial = .hk
    @State private var nationalNumber = ""
    @State private var isSearching = false
    @State private var errorText: String?
    @State private var chatTarget: ChatTarget?

    private struct ChatTarget: Identifiable, Hashable {
        let id: String
        let displayName: String?
        var authorUid: String { id }
    }

    private var canSearch: Bool {
        !isSearching
            && account.hasLiveFirebaseAuth
            && PhoneNumberNormalizer.isPlausibleNationalNumber(
                dial: dial,
                nationalNumber: nationalNumber
            )
    }

    var body: some View {
        ZStack {
            VaultBackground()
            Form {
                Section {
                    Text(localization.text("memorial.find.intro"))
                        .font(.system(size: 14))
                        .foregroundStyle(VaultTheme.inkMuted)
                        .listRowBackground(Color.clear)
                }

                Section {
                    Picker(localization.text("auth.phone.region"), selection: $dial) {
                        ForEach(PhoneNumberNormalizer.RegionDial.allCases) { region in
                            Text(localization.text(region.labelKey)).tag(region)
                        }
                    }
                    .tint(VaultTheme.ink)

                    TextField(
                        localization.text("memorial.find.phone.placeholder"),
                        text: $nationalNumber
                    )
                    .keyboardType(.phonePad)
                    .textContentType(.telephoneNumber)
                    .onChange(of: nationalNumber) { _, _ in
                        errorText = nil
                    }

                    Button {
                        KeyboardDismiss.resign()
                        Task { await search() }
                    } label: {
                        HStack {
                            if isSearching {
                                ProgressView()
                            }
                            Text(
                                isSearching
                                    ? localization.text("memorial.find.searching")
                                    : localization.text("memorial.find.submit")
                            )
                            .fontWeight(.semibold)
                        }
                        .frame(maxWidth: .infinity)
                    }
                    .disabled(!canSearch)
                    .foregroundStyle(canSearch ? Color.white : Color.white.opacity(0.85))
                    .listRowBackground(VaultTheme.seal.opacity(canSearch ? 1 : 0.45))
                }

                if let errorText {
                    Section {
                        Text(errorText)
                            .foregroundStyle(VaultTheme.seal)
                            .font(.system(size: 14))
                    }
                }
            }
            .scrollContentBackground(.hidden)
        }
        .navigationTitle(localization.text("memorial.find.title"))
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(item: $chatTarget) { target in
            MemorialGuestChatView(
                authorUid: target.authorUid,
                initialDisplayName: target.displayName
            )
            .environmentObject(localization)
        }
    }

    @MainActor
    private func search() async {
        guard canSearch else { return }
        isSearching = true
        errorText = nil
        defer { isSearching = false }

        guard account.hasLiveFirebaseAuth else {
            errorText = localization.text("memorial.find.needSignIn")
            return
        }

        let e164 = PhoneNumberNormalizer.composeE164(
            dial: dial,
            nationalNumber: nationalNumber
        )
        do {
            let hit = try await MemorialChatService.lookupByPhone(phoneE164: e164)
            chatTarget = ChatTarget(id: hit.authorUid, displayName: hit.displayName)
        } catch MemorialChatError.notFound {
            errorText = localization.text("memorial.find.notFound")
        } catch MemorialChatError.notSignedIn {
            errorText = localization.text("memorial.find.needSignIn")
        } catch {
            errorText = error.localizedDescription.isEmpty
                ? localization.text("memorial.find.error")
                : error.localizedDescription
        }
    }
}
