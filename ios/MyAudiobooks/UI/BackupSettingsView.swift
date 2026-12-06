import SwiftUI
import UniformTypeIdentifiers

struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    let data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }; self.data = data }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

struct BackupSettingsView: View {
    @Environment(NativeTorrentStore.self) private var torrents
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    var preferences: UserDefaults = .standard
    @AppStorage("appearance") private var appearance = "system"
    @State private var document: BackupDocument?
    @State private var export = false
    @State private var importing = false
    @State private var restoreSettings = true
    @State private var pending: Data?
    @State private var message: String?
    var body: some View {
        Form {
            Section("Transfer your library") {
                Text("Backups carry book records, listening positions, bookmarks, follows and settings. Audio and account sign-ins are not included.").foregroundStyle(.secondary)
                Button("Export backup", systemImage: "square.and.arrow.up") {
                    do {
                        player.checkpointProgress()
                        try BackupPreferencesAdapter.capture(store: store, player: player, appearance: appearance, defaults: preferences)
                        document = BackupDocument(data: try store.exportBackup()); export = true
                    } catch { message = error.localizedDescription }
                }
                Button("Import backup", systemImage: "square.and.arrow.down") { importing = true }
                Toggle("Restore app settings", isOn: $restoreSettings)
            }
            Section("After restoring") {
                NavigationLink { BackupAudioReconnectView(library: store) } label: { Label("Reconnect Backup Audio", systemImage: "folder.badge.gearshape") }
                Text("Existing books and their progress are kept. Restored books need their audio linked from Files, or downloaded again. Open a missing book and choose Relink audio.").foregroundStyle(.secondary)
            }
        }.navigationTitle("Backup and restore").navigationBarTitleDisplayMode(.inline)
        .fileExporter(isPresented: $export, document: document, contentType: .json, defaultFilename: "Kvekk backup") { result in
            if case .failure(let error) = result { message = error.localizedDescription }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json], allowsMultipleSelection: false) { result in
            do {
                guard let url = try result.get().first else { return }
                let access = url.startAccessingSecurityScopedResource(); defer { if access { url.stopAccessingSecurityScopedResource() } }
                let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
                guard size <= 32 * 1024 * 1024 else { throw SourceError.invalid("Choose a backup smaller than 32 MB.") }
                let data = try Data(contentsOf: url, options: .mappedIfSafe)
                guard data.count <= 32 * 1024 * 1024 else { throw SourceError.invalid("Choose a backup smaller than 32 MB.") }
                pending = data
            } catch { message = error.localizedDescription }
        }
        .confirmationDialog("Restore this library backup?", isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }), titleVisibility: .visible) {
            Button("Restore library") {
                guard let data = pending else { return }
                do {
                    let result = try store.restoreBackup(data, restoreSettings: restoreSettings)
                    if restoreSettings {
                        appearance = BackupPreferencesAdapter.apply(store: store, player: player, currentAppearance: appearance, defaults: preferences)
                        torrents.networkPolicy.refreshFromPortableSettings()
                    }
                    message = "Added \(result.added) books; kept \(result.kept) existing books."
                } catch { message = error.localizedDescription }
                pending = nil
            }
        } message: { Text("Your existing library entries and audio stay in place.") }
        .alert("Backup", isPresented: Binding(get: { message != nil }, set: { if !$0 { message = nil } })) { Button("OK") { message = nil } } message: { Text(message ?? "") }
    }
}

@MainActor enum BackupPreferencesAdapter {
    static func capture(store: LibraryStore, player: PlaybackService, appearance: String, defaults: UserDefaults = .standard) throws {
        let p = player.preferences
        try store.updatePortablePreferences(settings: ["playbackSpeed": .real(Double(p.rate)), "theme": .string(appearance.uppercased()),
            "hideNowPlayingMetadata": .bool(p.hideNowPlayingMetadata),
            "librarySort": .string(portableSort(defaults.string(forKey: "library.sort") ?? "added")),
            "leftTime": .string(p.leftTime.rawValue), "middleTime": .string(p.middleTime.rawValue), "rightTime": .string(p.rightTime.rawValue),
            "sleepMinutes": .integer(Int64(p.sleepMinutes)), "autoSleep": .bool(p.autoSleep), "sleepHour": .integer(Int64(p.sleepHour)),
            "shakeSnooze": .bool(p.shakeSnooze), "sleepSnoozeSound": .bool(p.sleepSnoozeSound), "nighttimeBlackTheme": .bool(p.nighttimeBlackTheme),
            "sleepFadeSeconds": .integer(Int64(p.sleepFadeSeconds)), "sleepMode": .bool(p.sleepModeEnabled),
            "sleepSpeed": .real(Double(p.sleepRate)), "sleepPitch": .real(Double(p.sleepPitchFactor)), "remainingAtPlaybackSpeed": .bool(p.adjustTimeForRate),
            "iosBackwardSeconds": .integer(Int64(p.backwardSeconds)), "iosForwardSeconds": .integer(Int64(p.forwardSeconds)),
            "iosTimeMode": .string(p.timeMode), "iosResumeRewindEnabled": .bool(p.resumeRewindEnabled),
            "iosResumeRewindMaxSeconds": .integer(Int64(p.resumeRewindMaxSeconds))],
            sound: ["enabled": .bool(p.eqEnabled), "gainsDb": .array(p.eqGains.map { .real(Double($0)) }), "pitchSemitones": .real(Double(p.pitchSemitones)), "balance": .real(Double(p.balance))], rewindSeconds: p.resumeRewindEnabled ? p.resumeRewindMaxSeconds : 0)
    }
    static func apply(store: LibraryStore, player: PlaybackService, currentAppearance: String, defaults: UserDefaults = .standard) -> String {
        let s = store.portableSettings; let sound = store.portableSound
        var p = player.preferences
        if let value = s["hideNowPlayingMetadata"]?.bool { p.hideNowPlayingMetadata = value }
        if let value = s["librarySort"]?.string, let sort = nativeSort(value) { defaults.set(sort, forKey: "library.sort") }
        if let value = s["leftTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.leftTime = choice }
        if let value = s["middleTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.middleTime = choice }
        if let value = s["rightTime"]?.string, let choice = PlayerTimeChoice(rawValue: value) { p.rightTime = choice }
        p.resumeRewindMaxSeconds = store.portableRewindSeconds
        p.resumeRewindEnabled = store.portableRewindSeconds > 0
        if let value = s["playbackSpeed"]?.double { p.rate = Float(value) }
        if let value = s["sleepMinutes"]?.int64 { p.sleepMinutes = Int(clamping: value) }
        if let value = s["autoSleep"]?.bool { p.autoSleep = value }
        if let value = s["sleepHour"]?.int64 { p.sleepHour = Int(clamping: value) }
        if let value = s["shakeSnooze"]?.bool { p.shakeSnooze = value }
        if let value = s["sleepSnoozeSound"]?.bool { p.sleepSnoozeSound = value }
        if let value = s["nighttimeBlackTheme"]?.bool { p.nighttimeBlackTheme = value }
        if let value = s["sleepMode"]?.bool { p.sleepModeEnabled = value }
        if let value = s["sleepSpeed"]?.double { p.sleepRate = Float(value) }
        if let value = s["sleepPitch"]?.double { p.sleepPitchFactor = Float(value) }
        if let value = s["sleepFadeSeconds"]?.int64 { p.sleepFadeSeconds = Int(clamping: value) }
        if let value = s["remainingAtPlaybackSpeed"]?.bool { p.adjustTimeForRate = value }
        if let value = s["iosBackwardSeconds"]?.int64 { p.backwardSeconds = Int(clamping: value) }
        if let value = s["iosForwardSeconds"]?.int64 { p.forwardSeconds = Int(clamping: value) }
        if let value = s["iosTimeMode"]?.string { p.timeMode = value }
        if let value = s["iosResumeRewindEnabled"]?.bool { p.resumeRewindEnabled = value }
        if let value = s["iosResumeRewindMaxSeconds"]?.int64 { p.resumeRewindMaxSeconds = Int(clamping: value) }
        if let value = sound["pitchSemitones"]?.double { p.pitchSemitones = Float(value) }
        if let enabled = sound["enabled"]?.bool { p.eqEnabled = enabled }
        if let balance = sound["balance"]?.double { p.balance = Float(balance) }
        if let values = sound["gainsDb"]?.array { p.eqGains = values.map { Float($0.double ?? 0) } }
        player.applyPreferences(p)
        let theme = s["theme"]?.string?.lowercased() ?? currentAppearance
        return ["system", "light", "dark", "black"].contains(theme) ? theme : currentAppearance
    }
    static func portableSort(_ value: String) -> String {
        switch value { case "title": return "TITLE"; case "author": return "AUTHOR"; case "played": return "RECENT"; case "release": return "RELEASE_DATE"; case "duration": return "DURATION"; case "size": return "SIZE"; default: return "ADDED" }
    }
    static func nativeSort(_ value: String) -> String? {
        switch value { case "TITLE": return "title"; case "AUTHOR": return "author"; case "RECENT": return "played"; case "RELEASE_DATE": return "release"; case "DURATION": return "duration"; case "SIZE": return "size"; case "ADDED": return "added"; default: return nil }
    }
}
