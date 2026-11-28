import SwiftUI

/// Soft-deleted entries from the last 30 days — restore here (Android `RecentlyDeletedScreen` parity).
struct RecentlyDeletedView: View {
    @EnvironmentObject private var localization: LocalizationManager
    @EnvironmentObject private var diaryStore: DiaryStore

    private var recentlyDeleted: [DiaryEntry] {
        diaryStore.recentlyDeleted()
    }

    var body: some View {
        ZStack {
            VaultBackground()

            if recentlyDeleted.isEmpty {
                Text(localization.text("settings.vault.restore.empty"))
                    .font(.system(size: 16))
                    .foregroundStyle(VaultTheme.inkMuted)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 24)
            } else {
                List {
                    Section {
                        ForEach(recentlyDeleted) { entry in
                            RecentlyDeletedRow(entry: entry) {
                                diaryStore.restore(id: entry.id)
                            }
                            .listRowBackground(Color.white.opacity(0.92))
                        }
                    }
                }
                .listStyle(.insetGrouped)
                .scrollContentBackground(.hidden)
            }
        }
        .navigationTitle(localization.text("settings.vault.recentlyDeleted"))
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct RecentlyDeletedRow: View {
    @EnvironmentObject private var localization: LocalizationManager

    let entry: DiaryEntry
    let onRestore: () -> Void

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text(rowTitle)
                    .font(.system(size: 16))
                    .foregroundStyle(VaultTheme.ink)
                    .lineLimit(1)
                Text(formattedDeletedAt)
                    .font(.system(size: 13))
                    .foregroundStyle(VaultTheme.inkMuted)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            Button(action: onRestore) {
                Text(localization.text("settings.vault.restore"))
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(VaultTheme.seal)
            }
            .buttonStyle(.borderless)
        }
        .padding(.vertical, 4)
    }

    private var rowTitle: String {
        let title = entry.title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !title.isEmpty { return title }
        let preview = entry.preview
        if !preview.isEmpty { return preview }
        return localization.text("diary.emptyBody")
    }

    private var formattedDeletedAt: String {
        let date = entry.deletedAt ?? entry.updatedAt
        let f = DateFormatter()
        f.locale = localization.locale
        f.dateStyle = .medium
        f.timeStyle = .short
        return f.string(from: date)
    }
}
