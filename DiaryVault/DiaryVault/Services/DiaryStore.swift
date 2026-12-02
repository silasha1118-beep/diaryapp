import Foundation
import Combine

/// Local JSON persistence for diary entries (source of truth offline).
/// When Firebase Auth is signed in, entries sync to Firestore and media to Storage.
@MainActor
final class DiaryStore: ObservableObject {
    @Published private(set) var entries: [DiaryEntry] = []
    @Published private(set) var lastCloudSyncAt: Date?
    @Published private(set) var lastCloudSyncError: String?
    /// Entries confirmed present on the Firestore server after the last successful sync.
    @Published private(set) var lastCloudSyncServerCount: Int?
    /// `FirebaseApp.options.projectID` captured at last sync attempt (for Console matching).
    @Published private(set) var lastCloudSyncProjectID: String?

    private let fileURL: URL
    private let pendingURL: URL
    private let encoder: JSONEncoder = {
        let e = JSONEncoder()
        e.dateEncodingStrategy = .iso8601
        e.outputFormatting = [.prettyPrinted, .sortedKeys]
        return e
    }()
    private let decoder: JSONDecoder = {
        let d = JSONDecoder()
        d.dateDecodingStrategy = .iso8601
        return d
    }()

    private var pendingOps: [PendingCloudOp] = []
    private var debounceTask: Task<Void, Never>?
    private var isSyncing = false
    private var needsResync = false

    init(filename: String = "diary_entries.json") {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first!
        fileURL = docs.appendingPathComponent(filename)
        pendingURL = docs.appendingPathComponent("diary_cloud_pending.json")
        load()
        loadPending()
        if entries.isEmpty {
            seedSampleIfNeeded()
        }
    }

    /// Vault / Mirror / export: active entries only (soft-deleted hidden), newest `createdAt` first.
    var sortedEntries: [DiaryEntry] {
        entries
            .filter { !$0.deleted }
            .sorted(by: DiaryCloudSync.chronologicalDescending)
    }

    /// All local rows including soft-deleted (persistence + cloud flush).
    private var allEntriesChronological: [DiaryEntry] {
        entries.sorted(by: DiaryCloudSync.chronologicalDescending)
    }

    /// Call once from the app root after `AccountSession` exists. Triggers pull+push when signed in.
    func bindCloudSync() {
        scheduleSynchronize()
    }

    /// Re-run sync after sign-in / Auth restore / returning online.
    /// Debounces rapid calls; never cancels an in-flight Firestore round-trip (uses `needsResync`).
    func scheduleSynchronize() {
        debounceTask?.cancel()
        debounceTask = Task { [weak self] in
            // Brief defer so Auth.currentUser is settled after OTP / Apple / keychain restore.
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard !Task.isCancelled else { return }
            await self?.synchronizeWithCloud()
        }
    }

    /// Active (non-deleted) entry for Vault UI. Soft-deleted IDs return nil.
    func entry(id: UUID) -> DiaryEntry? {
        entries.first { $0.id == id && !$0.deleted }
    }

    private func storedEntry(id: UUID) -> DiaryEntry? {
        entries.first { $0.id == id }
    }

    func add(
        id: UUID = UUID(),
        title: String,
        body: String,
        moodTag: String?,
        attachments: [DiaryMediaAttachment] = []
    ) {
        let now = Date()
        let entry = DiaryEntry(
            id: id,
            title: title.trimmingCharacters(in: .whitespacesAndNewlines),
            body: body.trimmingCharacters(in: .whitespacesAndNewlines),
            moodTag: moodTag?.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty,
            createdAt: now,
            updatedAt: now,
            attachments: attachments,
            sourcePlatform: DiaryFirestoreSchema.sourcePlatformIOS
        )
        entries.insert(entry, at: 0)
        resortEntries()
        save()
        enqueue(.upsert(entry.id))
        scheduleSynchronize()
    }

    /// Apply Storage `remotePath` updates after a successful cloud upsert without bumping `updatedAt`.
    func applyCloudMediaPaths(_ entry: DiaryEntry) {
        guard let index = entries.firstIndex(where: { $0.id == entry.id }) else { return }
        guard entries[index].attachments != entry.attachments else { return }
        entries[index].attachments = entry.attachments
        save()
    }

    func update(_ entry: DiaryEntry) {
        guard let index = entries.firstIndex(where: { $0.id == entry.id }),
              !entries[index].deleted
        else { return }
        var updated = entry
        updated.deleted = false
        updated.deletedAt = nil
        updated.updatedAt = Date()
        // Keep origin platform; fill iOS only for pre-field legacy rows.
        let incoming = updated.sourcePlatform?.trimmingCharacters(in: .whitespacesAndNewlines)
        let existing = entries[index].sourcePlatform?.trimmingCharacters(in: .whitespacesAndNewlines)
        if let incoming, !incoming.isEmpty {
            updated.sourcePlatform = incoming
        } else if let existing, !existing.isEmpty {
            updated.sourcePlatform = existing
        } else {
            updated.sourcePlatform = DiaryFirestoreSchema.sourcePlatformIOS
        }
        entries[index] = updated
        resortEntries()
        save()
        enqueue(.upsert(updated.id))
        scheduleSynchronize()
    }

    /// Soft-delete: mark `deleted` + `deletedAt` locally and sync the same to Firestore.
    /// Never removes the row from local JSON or calls Firestore `delete()`.
    /// Vault hides the row; Settings「最近刪除」lists it for 30 days (see ``recentlyDeleted``).
    func delete(id: UUID) {
        guard let index = entries.firstIndex(where: { $0.id == id }), !entries[index].deleted else { return }
        let now = Date()
        entries[index].deleted = true
        entries[index].deletedAt = now
        entries[index].updatedAt = now
        save()
        // Upsert carries deleted / deletedAt; do not enqueue a hard Firestore delete.
        enqueue(.upsert(id))
        scheduleSynchronize()
    }

    /// Soft-deleted entries from the last ``restoreWindow`` (default 30 days), newest deleted first.
    /// Vault stays hidden; Settings restore UI reads this. Matches Android `DiaryStore.recentlyDeleted`.
    func recentlyDeleted(within restoreWindow: TimeInterval = DiaryStore.restoreWindow) -> [DiaryEntry] {
        let cutoff = Date().addingTimeInterval(-restoreWindow)
        return entries
            .filter { entry in
                entry.deleted && (entry.deletedAt ?? entry.updatedAt) >= cutoff
            }
            .sorted { lhs, rhs in
                (lhs.deletedAt ?? lhs.updatedAt) > (rhs.deletedAt ?? rhs.updatedAt)
            }
    }

    /// Clear soft-delete flags and upsert so Vault + Firestore show the entry again.
    func restore(id: UUID) {
        guard let index = entries.firstIndex(where: { $0.id == id }), entries[index].deleted else { return }
        let now = Date()
        entries[index].deleted = false
        entries[index].deletedAt = nil
        entries[index].updatedAt = now
        save()
        enqueue(.upsert(id))
        scheduleSynchronize()
    }

    /// Same 30-day window as Android `DiaryStore.RESTORE_WINDOW_MS`.
    static let restoreWindow: TimeInterval = 30 * 24 * 60 * 60

    /// Wipe every local entry. Optionally soft-delete all Firestore entries for the signed-in
    /// user (account-deletion path — must run while Auth session is still live). Cloud docs
    /// stay under `users/{uid}/entries` forever.
    func deleteAllEntries(purgeCloud: Bool = true) async {
        let uid = DiaryCloudSync.activeFirebaseUID
        let now = Date()
        for index in entries.indices where !entries[index].deleted {
            entries[index].deleted = true
            entries[index].deletedAt = now
            entries[index].updatedAt = now
        }
        // Clear local vault UI state; retention lives in Firestore.
        entries = []
        save()
        pendingOps = []
        persistPending()

        if purgeCloud, let uid {
            do {
                try await DiaryCloudSync.softDeleteAllEntries(uid: uid)
                lastCloudSyncAt = Date()
                lastCloudSyncError = nil
            } catch {
                lastCloudSyncError = error.localizedDescription
                #if DEBUG
                print("DiaryCloudSync softDeleteAll failed: \(error)")
                #endif
            }
        }
    }

    /// JSON export for Share Sheet / Files — fulfills onboarding “export and leave” promise.
    /// Shape: pretty-printed JSON array of `DiaryEntry` (ISO-8601 dates). Active entries only.
    func exportJSONData() throws -> Data {
        try encoder.encode(sortedEntries)
    }

    /// Writes a temp `.json` suitable for `ShareLink` / `UIActivityViewController`.
    func makeExportFileURL() throws -> URL {
        let data = try exportJSONData()
        let name = "DiaryVault-export-\(Self.exportStamp()).json"
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(name)
        try data.write(to: url, options: [.atomic])
        return url
    }

    /// Result of merging an exported vault JSON into the current local store.
    struct VaultImportResult: Equatable {
        var added: Int
        var skippedDuplicates: Int
        var mediaStripped: Int
        var totalInFile: Int
    }

    /// Parse a vault export JSON (same shape as ``exportJSONData``) and merge into the
    /// current account by entry `id`: existing IDs are skipped; new IDs are inserted and
    /// queued for Firestore upsert under the signed-in uid (same path as normal creates).
    /// Attachment bytes are not in the export file — media metadata is cleared on import.
    @discardableResult
    func importVaultJSON(from data: Data) throws -> VaultImportResult {
        let incoming = try decoder.decode([DiaryEntry].self, from: data)
        var added = 0
        var skipped = 0
        var mediaStripped = 0
        var knownIDs = Set(entries.map(\.id))

        for raw in incoming {
            if knownIDs.contains(raw.id) {
                skipped += 1
                continue
            }
            var entry = raw
            // Export is text JSON only — do not carry old-uid Storage paths or missing locals.
            if !entry.attachments.isEmpty {
                mediaStripped += 1
                entry.attachments = []
            }
            // Soft-deleted rows in an old export stay deleted locally; Vault hides them.
            entries.append(entry)
            knownIDs.insert(entry.id)
            added += 1
            enqueue(.upsert(entry.id))
        }

        if added > 0 {
            resortEntries()
            save()
            scheduleSynchronize()
        }

        return VaultImportResult(
            added: added,
            skippedDuplicates: skipped,
            mediaStripped: mediaStripped,
            totalInFile: incoming.count
        )
    }

    /// Convenience: read a user-picked file URL (DocumentPicker / Files).
    @discardableResult
    func importVaultJSON(from url: URL) throws -> VaultImportResult {
        let accessed = url.startAccessingSecurityScopedResource()
        defer {
            if accessed { url.stopAccessingSecurityScopedResource() }
        }
        let data = try Data(contentsOf: url)
        return try importVaultJSON(from: data)
    }

    private static func exportStamp() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyyMMdd-HHmmss"
        return f.string(from: Date())
    }

    // MARK: - Cloud sync

    /// Merge remote → local (LWW by `updatedAt`), then flush pending upserts/deletes.
    /// Push still runs if pull fails (so a rules/read glitch does not block uploads).
    /// Success requires a **server** read confirming local entry IDs exist (avoids “synced” when
    /// Console is empty because cache lied or writes never landed).
    func synchronizeWithCloud() async {
        if isSyncing {
            needsResync = true
            return
        }
        guard let uid = DiaryCloudSync.activeFirebaseUID else {
            // Signed-out / stub / local DEBUG / Auth not restored yet: keep vault local-only.
            return
        }

        isSyncing = true
        lastCloudSyncProjectID = DiaryCloudSync.firebaseProjectID
        defer {
            isSyncing = false
            if needsResync {
                needsResync = false
                scheduleSynchronize()
            }
        }

        let hasActiveEntries = entries.contains { !$0.deleted }

        // Upsert identity on every sync so Console can show phone / Apple even with zero entries.
        do {
            try await DiaryCloudSync.upsertUserProfile(
                uid: uid,
                hasTextEntries: hasActiveEntries
            )
        } catch {
            #if DEBUG
            print("DiaryCloudSync user profile upsert failed: \(error)")
            #endif
        }

        // Free lifetime vault + Mirror quotas (uid-keyed; survive reinstall when signed in).
        do {
            try await DiaryCloudSync.hydrateLifetimeQuotas(uid: uid)
        } catch {
            #if DEBUG
            print("DiaryCloudSync lifetime quota hydrate failed: \(error)")
            #endif
        }

        var remote: [DiaryEntry] = []

        do {
            // Force server so we never skip uploads based on a stale local cache.
            // Pull includes soft-deleted docs for LWW merge; Vault UI filters them out.
            remote = try await DiaryCloudSync.fetchAllEntries(uid: uid, source: .server)
            mergeRemote(remote)
        } catch is CancellationError {
            return
        } catch {
            #if DEBUG
            print("DiaryCloudSync pull failed: \(error)")
            #endif
            // Continue to push — verifyLocalsOnServer is the success gate.
        }

        do {
            try await flushPending(uid: uid)
            // Push any local-only entries that were never queued (e.g. pre-sign-in writing,
            // or creates that happened while Auth was still restoring).
            try await pushMissingLocals(uid: uid, remoteIDs: Set(remote.map(\.id)))
            try await DiaryCloudSync.waitForPendingWrites()

            let serverIDs = try await verifyLocalsOnServer(uid: uid)
            // Settings “Entries on server” = active (non-deleted) docs visible to the user.
            let serverActive = try await DiaryCloudSync.fetchActiveEntryIDs(uid: uid)
            lastCloudSyncServerCount = serverActive.count
            lastCloudSyncAt = Date()
            // Server verification is authoritative — never claim “synced” without it.
            lastCloudSyncError = nil
            #if DEBUG
            let project = DiaryCloudSync.firebaseProjectID ?? "?"
            let activeLocal = entries.filter { !$0.deleted }.count
            print("DiaryCloudSync OK project=\(project) uid=\(uid) localActive=\(activeLocal) serverActive=\(serverActive.count) serverAll=\(serverIDs.count)")
            #endif
        } catch is CancellationError {
            return
        } catch {
            lastCloudSyncError = error.localizedDescription
            #if DEBUG
            print("DiaryCloudSync push/verify failed: \(error)")
            #endif
        }
    }

    /// Re-push any locals missing on the server, then confirm. Throws if Console would still look empty.
    /// Soft-deleted locals must still exist on the server (forever retention).
    @discardableResult
    private func verifyLocalsOnServer(uid: String) async throws -> Set<UUID> {
        let localIDs = Set(entries.map(\.id))
        guard !localIDs.isEmpty else {
            return try await DiaryCloudSync.fetchServerEntryIDs(uid: uid)
        }

        var serverIDs = try await DiaryCloudSync.fetchServerEntryIDs(uid: uid)
        let missing = localIDs.subtracting(serverIDs)
        if !missing.isEmpty {
            for entry in entries where missing.contains(entry.id) {
                let written = try await DiaryCloudSync.upsert(entry: entry, uid: uid)
                applyCloudMediaPaths(written)
            }
            try await DiaryCloudSync.waitForPendingWrites()
            serverIDs = try await DiaryCloudSync.fetchServerEntryIDs(uid: uid)
        }

        let stillMissing = localIDs.subtracting(serverIDs)
        if !stillMissing.isEmpty {
            throw CloudSyncFailure.serverMissingEntries(
                localCount: localIDs.count,
                serverCount: serverIDs.count
            )
        }
        return serverIDs
    }

    private func mergeRemote(_ remote: [DiaryEntry]) {
        var changed = false
        for remoteEntry in remote {
            if let index = entries.firstIndex(where: { $0.id == remoteEntry.id }) {
                if remoteEntry.updatedAt > entries[index].updatedAt {
                    entries[index] = remoteEntry
                    changed = true
                }
            } else if !pendingOps.contains(where: {
                // Legacy pending hard-delete op, or upsert that already soft-deleted locally.
                switch $0 {
                case .delete(let id):
                    return id == remoteEntry.id
                case .upsert(let id):
                    if id == remoteEntry.id,
                       let local = storedEntry(id: id),
                       local.deleted,
                       local.updatedAt >= remoteEntry.updatedAt {
                        return true
                    }
                    return false
                }
            }) {
                // Keep soft-deleted remotes locally for retention sync; Vault filters them out.
                entries.append(remoteEntry)
                changed = true
            }
        }
        if changed {
            resortEntries()
            save()
        }
    }

    /// Keep the in-memory array chronological so any consumer (and JSON on disk) matches Vault order.
    private func resortEntries() {
        entries.sort(by: DiaryCloudSync.chronologicalDescending)
    }

    private func flushPending(uid: String) async throws {
        guard !pendingOps.isEmpty else { return }
        var remaining: [PendingCloudOp] = []
        // Collapse by id: last op wins.
        var latest: [UUID: PendingCloudOp] = [:]
        for op in pendingOps {
            latest[op.entryID] = op
        }
        var firstError: Error?
        for op in latest.values {
            do {
                switch op {
                case .upsert(let id):
                    // Includes soft-deleted rows so Firestore gets deleted / deletedAt.
                    if let entry = storedEntry(id: id) {
                        let written = try await DiaryCloudSync.upsert(entry: entry, uid: uid)
                        applyCloudMediaPaths(written)
                    }
                case .delete(let id):
                    // Legacy pending hard-delete → soft-delete on Firestore (forever retention).
                    if let entry = storedEntry(id: id) {
                        let written = try await DiaryCloudSync.upsert(entry: entry, uid: uid)
                        applyCloudMediaPaths(written)
                    } else {
                        try await DiaryCloudSync.markDeleted(entryID: id, uid: uid, at: Date())
                    }
                }
            } catch {
                remaining.append(op)
                if firstError == nil { firstError = error }
            }
        }
        pendingOps = remaining
        persistPending()
        if let firstError {
            throw firstError
        }
    }

    private func pushMissingLocals(uid: String, remoteIDs: Set<UUID>) async throws {
        for entry in entries where !remoteIDs.contains(entry.id) {
            let written = try await DiaryCloudSync.upsert(entry: entry, uid: uid)
            applyCloudMediaPaths(written)
        }
    }

    // MARK: - Pending queue

    private enum PendingCloudOp: Codable, Equatable {
        case upsert(UUID)
        case delete(UUID)

        var entryID: UUID {
            switch self {
            case .upsert(let id), .delete(let id): return id
            }
        }
    }

    private func enqueue(_ op: PendingCloudOp) {
        // Signed-out / stub / DEBUG local / Auth not restored yet: local vault only.
        // Entries created before Auth restores are uploaded via `pushMissingLocals`
        // once `AccountSession.firebaseAuthUID` becomes available.
        guard DiaryCloudSync.activeFirebaseUID != nil else { return }
        // Drop earlier ops for the same id.
        pendingOps.removeAll { $0.entryID == op.entryID }
        pendingOps.append(op)
        persistPending()
    }

    private func loadPending() {
        guard FileManager.default.fileExists(atPath: pendingURL.path) else { return }
        do {
            let data = try Data(contentsOf: pendingURL)
            pendingOps = try decoder.decode([PendingCloudOp].self, from: data)
        } catch {
            pendingOps = []
        }
    }

    private func persistPending() {
        do {
            let data = try encoder.encode(pendingOps)
            try data.write(to: pendingURL, options: [.atomic])
        } catch {
            // Best-effort queue; local vault already saved.
        }
    }

    // MARK: - Persistence

    private func load() {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return }
        do {
            let data = try Data(contentsOf: fileURL)
            entries = try decoder.decode([DiaryEntry].self, from: data)
            resortEntries()
        } catch {
            entries = []
        }
    }

    private func save() {
        do {
            // Persist all rows (including soft-deleted) in chronological order.
            let data = try encoder.encode(allEntriesChronological)
            try data.write(to: fileURL, options: [.atomic])
        } catch {
            // MVP: silent fail; production would surface error UI.
        }
    }

    private func seedSampleIfNeeded() {
        let sample = DiaryEntry(
            title: "",
            body: "今天把舊筆記本翻出來，發現幾年前寫過的一句話還在。想把這裡當成自己的金庫，慢慢寫，慢慢被理解。",
            moodTag: "平靜",
            createdAt: Date().addingTimeInterval(-86_400),
            updatedAt: Date().addingTimeInterval(-86_400),
            sourcePlatform: DiaryFirestoreSchema.sourcePlatformIOS
        )
        entries = [sample]
        save()
    }
}

private extension String {
    var nilIfEmpty: String? {
        let t = trimmingCharacters(in: .whitespacesAndNewlines)
        return t.isEmpty ? nil : t
    }
}
