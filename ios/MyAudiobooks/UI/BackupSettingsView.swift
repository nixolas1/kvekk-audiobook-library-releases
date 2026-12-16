import SwiftUI
import UniformTypeIdentifiers

struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }; self.data = data }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

struct BackupRestorePreview: Sendable {
    let data: Data
    let books: Int
    let lists: Int

    init(url: URL) throws {
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        var result: Result<Data, Error>?
        var coordinationError: NSError?
        NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordinationError) { file in
            result = Result { try WeeklyBackupDocument.read(file) }
        }
        guard let result else { throw WeeklyBackupError.access }
        let bytes = try result.get()
        let backup = try PortableBackup.decode(bytes)
        data = bytes
        books = backup.books.count
        lists = backup.root["lists"]?.array?.count ?? 0
    }
}

struct BackupSettingsView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(WeeklyBackupManager.self) private var weekly: WeeklyBackupManager?
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    var preferences: UserDefaults = .standard
    private var defaults: UserDefaults { weekly?.defaults ?? preferences }
    @AppStorage("appearance") private var appearance = "system"
    @State private var document: BackupDocument?
    @State private var export = false
    @State private var exportingRecovery = false
    @State private var importing = false
    @State private var restoreSettings = true
    @State private var checkingImport = false
    @State private var pending: BackupRestorePreview?
    @State private var message: String?
    var body: some View {
        ListenerFlow {
            Section("Transfer your library") {
                Text("Backups include books, lists, progress, bookmarks, follows and settings. Audio and sign-ins stay on this device.")
                    .foregroundStyle(palette.onSurfaceVariant)
                Button("Export backup", systemImage: "square.and.arrow.up") {
                    do {
                        player.checkpointProgress()
                        try BackupPreferencesAdapter.capture(store: store, player: player, appearance: appearance, defaults: defaults)
                        exportingRecovery = false
                        document = BackupDocument(data: try store.exportBackup()); export = true
                    } catch { message = error.localizedDescription }
                }
                Button("Import backup", systemImage: "square.and.arrow.down") { importing = true }
                if checkingImport { ProgressView("Checking backup…") }
                Toggle("Restore app settings", isOn: $restoreSettings)
            }
            .disabled(weekly?.busy == true)
            if let weekly {
                WeeklyBackupSection(manager: weekly) {
                    do {
                        document = BackupDocument(data: try weekly.recoveryData())
                        exportingRecovery = true
                        export = true
                    } catch { message = "Kvekk couldn’t open the previous file. Check storage and try again." }
                }
            }
            Section("After restoring") {
                NavigationLink { BackupAudioReconnectView(library: store) } label: { Label("Reconnect Backup Audio", systemImage: "folder.badge.gearshape") }
                DisclosureGroup("How restoring works") {
                    Text("Existing books and progress are kept. Reconnect audio from Files or download it again. For a single book, choose Relink audio in its details.")
                        .foregroundStyle(palette.onSurfaceVariant)
                }
            }
            RemoveLibraryDataSection(store: store, player: player, weekly: weekly, message: $message)
        }.disabled(checkingImport)
        .navigationTitle("Backup and restore").navigationBarTitleDisplayMode(.inline)
        .fileExporter(isPresented: $export, document: document, contentType: .json,
                      defaultFilename: exportingRecovery ? "Previous backup" : "Kvekk backup") { result in
            defer { document = nil }
            do {
                _ = try result.get()
                if exportingRecovery, let document { try weekly?.didExportRecovery(document.data) }
            } catch { message = error.localizedDescription }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json], allowsMultipleSelection: false) { result in
            Task {
                checkingImport = true
                defer { checkingImport = false }
                do {
                    guard let url = try result.get().first else { return }
                    pending = try await Task.detached(priority: .userInitiated) { try BackupRestorePreview(url: url) }.value
                } catch { message = error.localizedDescription }
            }
        }
        .confirmationDialog("Restore this library backup?", isPresented: Binding(
            get: { pending != nil }, set: { if !$0 { pending = nil } }
        ), titleVisibility: .visible, presenting: pending) { preview in
            Button("Restore library") {
                do {
                    let result = try store.restoreBackup(preview.data, restoreSettings: restoreSettings)
                    if restoreSettings {
                        appearance = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: appearance, defaults: defaults)
                        torrents.networkPolicy.refreshFromPortableSettings()
                    }
                    let added = result.added == 1 ? "1 book" : "\(result.added) books"
                    let kept = result.kept == 1 ? "1 existing book" : "\(result.kept) existing books"
                    message = "Added \(added) and kept \(kept)."
                } catch { message = error.localizedDescription }
                pending = nil
            }
            Button("Cancel", role: .cancel) { pending = nil }
        } message: { preview in
            Text("This backup contains ^[\(preview.books) book](inflect: true) and ^[\(preview.lists) list](inflect: true). Existing books and audio stay in place.")
        }
        .alert("Backup", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) { Button("OK") { message = nil } } message: { Text(message ?? "") }
    }
}

private struct RemoveLibraryDataSection: View {
    @Environment(\.listenerPalette) private var palette
    let store: LibraryStore
    let player: PlaybackService
    let weekly: WeeklyBackupManager?
    @Binding var message: String?
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(SourceCatalog.self) private var catalog
    @Environment(AudibleAccountService.self) private var audible
    @Environment(LibbyAccountService.self) private var libby
    @Environment(\.libbyDownloads) private var libbyDownloads
    @Environment(\.audiobookshelf) private var shelf
    @Environment(\.audiobookshelfDownloads) private var shelfDownloads
    @Environment(\.audiobookshelfUploader) private var uploader
    @Environment(\.audiobookshelfProgress) private var progress
    @State private var confirming = false

    private var servicesBusy: Bool {
        audible.isWorking || libby.isBusy || shelf?.busy == true || uploader?.busy == true ||
        progress?.syncing == true || (catalog.provider("kobo") as? KoboProvider)?.syncing == true
    }

    private var warning: String {
        var detail = "This removes books, lists, progress, player events, ratings, bookmarks and follows. Playback stops and pending downloads are cancelled. Your audio files, sign-ins and earned items stay. Listening activity, including past session titles, stays on this device. Clear it separately in Profile → About activity."
        if weekly?.enabled == true { detail += " Weekly backup turns off to keep your last copy." }
        return detail
    }

    var body: some View {
        Section {
            Button("Remove library data", role: .destructive) { confirming = true }
                .foregroundStyle(.red)
                .disabled(weekly?.busy == true || store.isImporting || servicesBusy)
        } footer: {
            if store.isImporting || servicesBusy {
                Text("Wait for imports and account updates to finish before removing library data.")
                    .foregroundStyle(palette.onSurfaceVariant)
            } else {
                Text("Audio files, accounts, settings and listening activity stay on this device.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
        }
        .confirmationDialog("Remove all library data from this device?", isPresented: $confirming, titleVisibility: .visible) {
            Button("Remove library data", role: .destructive) {
                do {
                    try BackupLibraryRemoval.perform(store: store, player: player, weekly: weekly,
                                                     servicesBusy: servicesBusy, cancelTransfers: cancelTransfers)
                    message = "Library data removed. Your audio files were kept."
                } catch { message = error.localizedDescription }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text(warning) }
    }

    private func cancelTransfers() {
        // These calls rotate the job or request generation synchronously before cancelling the task.
        shelf?.cancelLookup()
        (catalog.provider("librofm") as? LibroProvider)?.invalidateLibrary()
        if let peers = catalog.provider("soulseek") as? SoulseekProvider {
            for bookID in Set(peers.jobs.map(\.bookID)) { peers.cancelForBook(bookID) }
        }
        for job in downloads.jobs where job.state != .ready && job.state != .cancelled { downloads.cancel(id: job.id) }
        for job in torrents.jobs where job.state != .ready && job.state != .cancelled { torrents.cancel(id: job.id) }
        for draft in cloud.drafts where draft.state != .cancelled { cloud.cancel(id: draft.id) }
        for job in libbyDownloads?.jobs ?? [] where job.state != .ready && job.state != .cancelled {
            libbyDownloads?.pause(id: job.id, cancel: true)
        }
        for job in shelfDownloads?.jobs ?? [] where job.state != .ready && job.state != .cancelled {
            shelfDownloads?.pause(job.id, cancel: true)
        }
    }
}

@MainActor enum BackupLibraryRemoval {
    /// No suspension between checking producers, invalidating them and removing the records.
    static func perform(store: LibraryStore, player: PlaybackService, weekly: WeeklyBackupManager?,
                        servicesBusy: Bool, cancelTransfers: () -> Void) throws {
        guard weekly?.busy != true, !servicesBusy else {
            throw BackupError.invalid("Wait for the current backup or account update to finish and try again.")
        }
        guard !store.isImporting, try store.readState().pendingAudioImports.isEmpty else { throw LibraryError.importBusy }
        if player.currentBookID != nil {
            player.checkpointProgress()
            player.stop()
        }
        cancelTransfers()
        // A post-commit reload error must not leave an empty library scheduled over the last save.
        let originalGeneration = store.removalGeneration
        defer { if originalGeneration != store.removalGeneration { weekly?.disable() } }
        try store.removeLibraryData()
    }
}

@MainActor enum BackupPreferencesAdapter {
    static func capture(store: LibraryStore, player: PlaybackService, appearance: String, defaults: UserDefaults = .standard) throws {
        let p = player.preferences
        try store.updatePortablePreferences(settings: ["playbackSpeed": .real(Double(p.rate)), "theme": .string(appearance.uppercased()),
            "hideNowPlayingMetadata": .bool(p.hideNowPlayingMetadata),
            "playerArtworkGradient": .bool(defaults.object(forKey: "playerArtworkGradient") as? Bool ?? true),
            "librarySort": .string(portableSort(defaults.string(forKey: "library.sort") ?? "added")),
            "leftTime": .string(p.leftTime.rawValue), "middleTime": .string(p.middleTime.rawValue), "rightTime": .string(p.rightTime.rawValue),
            "sleepMinutes": .integer(Int64(p.sleepMinutes)), "autoSleep": .bool(p.autoSleep), "sleepHour": .integer(Int64(p.sleepHour)),
            "autoSleepOnlyWhileCharging": .bool(p.autoSleepOnlyWhileCharging),
            "shakeSnooze": .bool(p.shakeSnooze), "sleepSnoozeSound": .bool(p.sleepSnoozeSound), "nighttimeBlackTheme": .bool(p.nighttimeBlackTheme),
            "sleepFadeSeconds": .integer(Int64(p.sleepFadeSeconds)), "sleepMode": .bool(p.sleepModeEnabled),
            "sleepSpeed": .real(Double(p.sleepRate)), "sleepPitch": .real(Double(p.sleepPitchFactor)), "remainingAtPlaybackSpeed": .bool(p.adjustTimeForRate),
            "iosBackwardSeconds": .integer(Int64(p.backwardSeconds)), "iosForwardSeconds": .integer(Int64(p.forwardSeconds)),
            "iosTimeMode": .string(p.timeMode), "iosResumeRewindEnabled": .bool(p.resumeRewindEnabled),
            "iosResumeRewindMaxSeconds": .integer(Int64(p.resumeRewindMaxSeconds))],
            sound: ["enabled": .bool(p.eqEnabled), "gainsDb": .array(p.eqGains.map { .real(Double($0)) }),
                    "pitchSemitones": .real(Double(p.pitchSemitones)), "balance": .real(Double(p.balance)),
                    "loudnessLevel": .integer(Int64(p.loudnessLevel))],
            playback: p)
    }
    static func apply(store: LibraryStore, player: PlaybackService, currentAppearance: String, defaults: UserDefaults = .standard) -> String {
        let s = store.portableSettings; let sound = store.portableSound
        var p = player.preferences
        if let value = s["hideNowPlayingMetadata"]?.bool { p.hideNowPlayingMetadata = value }
        if let value = s["playerArtworkGradient"]?.bool { defaults.set(value, forKey: "playerArtworkGradient") }
        if let value = s["librarySort"]?.string, let sort = nativeSort(value) { defaults.set(sort, forKey: "library.sort") }
        if let value = s["leftTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.leftTime = choice }
        if let value = s["middleTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.middleTime = choice }
        if let value = s["rightTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.rightTime = choice }
        let portable = (try? store.readState().portable) ?? [:]
        if let profile = portable["rewindProfile"]?.object {
            p.resumeRewindEnabled = profile["enabled"]?.bool ?? true
            p.resumeRewindMaxSeconds = Int(clamping: profile.integer("maxSeconds", default: 30))
            p.resumeRewindMaxPauseMinutes = Int(clamping: profile.integer("maxPauseMinutes", default: 60))
        } else if portable["rewindSeconds"] != nil || s["iosResumeRewindEnabled"] != nil || s["iosResumeRewindMaxSeconds"] != nil {
            let seconds = min(60, max(0, Int(clamping: portable.integer("rewindSeconds"))))
            p.resumeRewindEnabled = s["iosResumeRewindEnabled"]?.bool ?? (seconds > 0)
            p.resumeRewindMaxSeconds = Int(clamping: s.integer("iosResumeRewindMaxSeconds", default: Int64(seconds > 0 ? seconds : 30)))
            p.resumeRewindMaxPauseMinutes = 60
        }
        if let value = s["playbackSpeed"]?.double { p.rate = Float(value) }
        if let value = s["sleepMinutes"]?.int64 { p.sleepMinutes = Int(clamping: value) }
        if let value = s["autoSleep"]?.bool { p.autoSleep = value }
        if portable["settings"] != nil { p.autoSleepOnlyWhileCharging = s["autoSleepOnlyWhileCharging"]?.bool ?? false }
        if let value = s["sleepHour"]?.int64 { p.sleepHour = Int(clamping: value) }
        if let value = s["shakeSnooze"]?.bool { p.shakeSnooze = value }
        if let value = s["sleepSnoozeSound"]?.bool { p.sleepSnoozeSound = value }
        if let value = s["nighttimeBlackTheme"]?.bool { p.nighttimeBlackTheme = value }
        if let value = s["sleepMode"]?.bool { p.sleepModeEnabled = value }
        if let value = s["sleepSpeed"]?.double { p.sleepRate = Float(value) }
        if let value = s["sleepPitch"]?.double { p.sleepPitchFactor = Float(value) }
        if let value = s["sleepFadeSeconds"]?.int64 { p.sleepFadeSeconds = Int(clamping: value) }
        if let value = s["remainingAtPlaybackSpeed"]?.bool { p.adjustTimeForRate = value }
        if let intervals = portable["seekIntervals"]?.object {
            p.backwardSeconds = Int(clamping: intervals.integer("backSeconds", default: 20))
            p.forwardSeconds = Int(clamping: intervals.integer("forwardSeconds", default: 30))
        } else {
            if let value = s["iosBackwardSeconds"]?.int64 { p.backwardSeconds = Int(clamping: value) }
            if let value = s["iosForwardSeconds"]?.int64 { p.forwardSeconds = Int(clamping: value) }
        }
        if let value = s["iosTimeMode"]?.string { p.timeMode = value }
        if let value = sound["pitchSemitones"]?.double { p.pitchSemitones = Float(value) }
        if let enabled = sound["enabled"]?.bool { p.eqEnabled = enabled }
        if let balance = sound["balance"]?.double { p.balance = Float(balance) }
        if let level = sound["loudnessLevel"]?.int64 { p.loudnessLevel = Int(clamping: level) }
        if let values = sound["gainsDb"]?.array { p.eqGains = values.map { Float($0.double ?? 0) } }
        player.applyPreferences(p)
        let theme = s["theme"]?.string?.lowercased() ?? currentAppearance
        return ["system", "light", "dark", "black"].contains(theme) ? theme : currentAppearance
    }
    static func portableSort(_ value: String) -> String {
        switch value { case "title": return "TITLE"; case "author": return "AUTHOR"; case "narrator": return "NARRATOR"; case "recent", "played": return "RECENT"; case "release": return "RELEASE_DATE"; case "duration": return "DURATION"; case "size": return "SIZE"; default: return "ADDED" }
    }
    static func nativeSort(_ value: String) -> String? {
        switch value { case "TITLE": return "title"; case "AUTHOR": return "author"; case "NARRATOR": return "narrator"; case "RECENT": return "played"; case "RELEASE_DATE": return "release"; case "DURATION": return "duration"; case "SIZE": return "size"; case "ADDED": return "added"; default: return nil }
    }
}
