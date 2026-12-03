import SwiftUI

/// Guest memorial chat — merged space only; never loads vault entries on the client.
struct MemorialGuestChatView: View {
    @EnvironmentObject private var localization: LocalizationManager

    let authorUid: String
    let initialDisplayName: String?

    @State private var displayName: String?
    @State private var messages: [MemorialChatMessage] = []
    @State private var draft = ""
    @State private var isLoading = true
    @State private var isSending = false
    @State private var errorText: String?

    private var title: String {
        if let name = displayName?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty {
            return name
        }
        return localization.text("memorial.guest.title")
    }

    var body: some View {
        ZStack {
            VaultBackground()
            VStack(spacing: 0) {
                messageList
                composer
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .task(id: authorUid) {
            await loadSession()
        }
    }

    private var messageList: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 18) {
                    Text(localization.text("memorial.guest.intro"))
                        .font(.system(size: 15))
                        .foregroundStyle(VaultTheme.inkMuted)
                        .padding(.horizontal, 4)

                    if isLoading {
                        Text(localization.text("memorial.guest.loading"))
                            .font(.system(size: 15))
                            .foregroundStyle(VaultTheme.inkMuted)
                            .italic()
                    }

                    ForEach(messages) { message in
                        bubble(message)
                            .id(message.id)
                    }

                    if isSending {
                        Text(localization.text("memorial.guest.thinking"))
                            .font(.system(size: 15))
                            .foregroundStyle(VaultTheme.inkMuted)
                            .italic()
                            .padding(.horizontal, 6)
                            .id("thinking")
                    }

                    if let errorText {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(errorText)
                                .font(.system(size: 14))
                                .foregroundStyle(VaultTheme.seal)
                            Button(localization.text("mirror.error.dismiss")) {
                                self.errorText = nil
                            }
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(VaultTheme.seal)
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(VaultTheme.seal.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
                        .id("error")
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 16)
            }
            .onChange(of: messages.count) { _, _ in
                scrollToLatest(proxy: proxy)
            }
            .onChange(of: isSending) { _, _ in
                scrollToLatest(proxy: proxy)
            }
        }
    }

    private var composer: some View {
        HStack(alignment: .bottom, spacing: 12) {
            TextField("", text: $draft, axis: .vertical)
                .lineLimit(1...5)
                .padding(.horizontal, 14)
                .padding(.vertical, 12)
                .background(VaultTheme.paper, in: RoundedRectangle(cornerRadius: 8))
                .overlay(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(VaultTheme.line.opacity(0.85), lineWidth: 1)
                )
                .disabled(isSending || isLoading)

            Button {
                Task { await send() }
            } label: {
                Image(systemName: "paperplane.fill")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 44, height: 44)
                    .background(
                        canSend ? VaultTheme.seal : VaultTheme.line,
                        in: Circle()
                    )
            }
            .disabled(!canSend)
            .accessibilityLabel(localization.text("memorial.guest.send"))
        }
        .padding(.horizontal, 16)
        .padding(.top, 12)
        .padding(.bottom, 14)
        .background(VaultTheme.paperDeep.opacity(0.85))
    }

    private var canSend: Bool {
        !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !isSending
            && !isLoading
    }

    private func bubble(_ message: MemorialChatMessage) -> some View {
        HStack {
            if message.role == .visitor { Spacer(minLength: 40) }
            Text(message.text)
                .font(.system(size: 16, design: .serif))
                .foregroundStyle(VaultTheme.ink)
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(
                    message.role == .visitor
                        ? VaultTheme.seal.opacity(0.12)
                        : VaultTheme.paperDeep.opacity(0.9),
                    in: RoundedRectangle(cornerRadius: 14)
                )
            if message.role == .memorial { Spacer(minLength: 40) }
        }
    }

    private func scrollToLatest(proxy: ScrollViewProxy) {
        let anchor = messages.last?.id ?? (isSending ? "thinking" : nil)
        guard let anchor else { return }
        withAnimation(.easeOut(duration: 0.2)) {
            proxy.scrollTo(anchor, anchor: .bottom)
        }
    }

    @MainActor
    private func loadSession() async {
        isLoading = true
        errorText = nil
        defer { isLoading = false }
        do {
            let session = try await MemorialChatService.openChat(authorUid: authorUid)
            displayName = session.displayName ?? initialDisplayName
            messages = session.messages
        } catch MemorialChatError.notFound {
            errorText = localization.text("memorial.find.notFound")
        } catch {
            errorText = MemorialChatErrors.displayMessage(
                error: error,
                fallback: localization.text("memorial.guest.error")
            )
        }
    }

    @MainActor
    private func send() async {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !isSending else { return }
        isSending = true
        errorText = nil
        draft = ""
        defer { isSending = false }
        do {
            let (visitor, memorial) = try await MemorialChatService.sendMessage(
                authorUid: authorUid,
                text: text
            )
            messages.append(visitor)
            messages.append(memorial)
        } catch {
            draft = text
            errorText = MemorialChatErrors.displayMessage(
                error: error,
                fallback: localization.text("memorial.guest.error")
            )
        }
    }
}
