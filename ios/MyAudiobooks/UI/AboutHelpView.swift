import SwiftUI

struct SupportDiagnostics: Equatable {
    let appVersion: String
    let build: String
    let systemVersion: String
    let environment: String
    let architecture: String
    static func preview(bundle: Bundle = .main, systemVersion: String) -> Self {
        func clean(_ value: String?) -> String {
            guard let value, !value.isEmpty, value.count <= 40,
                  value.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || [45, 46].contains($0) }) else { return "Unknown" }
            return value
        }
        #if targetEnvironment(simulator)
        let environment = "iOS Simulator"
        #else
        let environment = "iPhone"
        #endif
        #if arch(arm64)
        let architecture = "arm64"
        #elseif arch(x86_64)
        let architecture = "x86_64"
        #else
        let architecture = "Unknown architecture"
        #endif
        return Self(appVersion: clean(bundle.infoDictionary?["CFBundleShortVersionString"] as? String),
                    build: clean(bundle.infoDictionary?["CFBundleVersion"] as? String), systemVersion: clean(systemVersion), environment: environment, architecture: architecture)
    }
    var text: String { "Kvekk \(appVersion) (\(build))\niOS \(systemVersion)\n\(environment) · \(architecture)" }
}

struct BundledNotice: Identifiable {
    let name: String
    let filename: String
    var id: String { filename }
    static let all = [
        Self(name: "Kvekk · PolyForm Noncommercial", filename: "MyAudiobooks-LICENSE"),
        Self(name: "Kotlin runtime · Apache 2.0", filename: "Kotlin-Apache-2.0"),
        Self(name: "SwiftSoup · MIT", filename: "SwiftSoup-LICENSE"),
        Self(name: "Google Cast SDK dependencies", filename: "GoogleCast-LICENSES"),
        Self(name: "FFmpeg · LGPL 2.1", filename: "FFmpeg-LGPL-2.1"),
        Self(name: "libtorrent · BSD", filename: "libtorrent-COPYING"),
        Self(name: "Boost · Boost Software License", filename: "Boost-LICENSE"),
        Self(name: "OpenSSL · Apache 2.0", filename: "OpenSSL-LICENSE"),
        Self(name: "Loot Table catalog · MIT", filename: "LootTable-LICENSE"),
        Self(name: "Material Icons · Apache 2.0", filename: "MaterialIcons-LICENSE"),
        Self(name: "Fraunces · OFL", filename: "Fraunces-LICENSE"),
        Self(name: "Noto Serif · OFL", filename: "NotoSerif-LICENSE"),
        Self(name: "Roboto · Apache 2.0", filename: "Roboto-LICENSE"),
        Self(name: "Series picks catalog", filename: "SeriesPicks-LICENSE")
    ]
    func text(bundle: Bundle = .main) -> String? {
        guard let url = bundle.url(forResource: filename, withExtension: "txt") ?? bundle.url(forResource: filename, withExtension: "txt", subdirectory: "ThirdPartyNotices") else { return nil }
        return try? String(contentsOf: url, encoding: .utf8)
    }
}

struct AboutHelpView: View {
    var replaySetup: () -> Void = {}
    var body: some View {
        Form {
            Section("Kvekk Audiobook Library") {
                Text("A personal audiobook library, with local listening data and optional source accounts.")
                Text("Books, listening progress and settings stay on this phone unless you export a backup. Audio and sign-ins are not in portable backups.").foregroundStyle(.secondary)
            }
            Section { Button("Replay welcome setup", systemImage: "sparkles.rectangle.stack", action: replaySetup) }
            Section("Listening and downloads") {
                Text("Search enabled sources, open a book and compare its recordings. Download audio, choose torrent files, or open the exact store or borrowing page offered by the source.")
                Text("Imported audio is copied into this app. Deleting downloaded audio keeps your saved book and progress. Removing a book from the library keeps its audio files.")
                Text("Back up your library from Profile → Backup and restore. Backups contain metadata and supported settings; copy or relink audio separately. Account secrets are never included.")
                Text("Libby borrowing and holds open in Libby. Public shelf imports add metadata. Neither action downloads a full audiobook into this app.")
            }
            Section("Privacy") {
                Text("Search queries and selected recordings are sent to the sources you enable. Direct torrents communicate with peers and trackers. Public catalog metadata does not prove ownership or permission to download. Source websites and account providers apply their own privacy policies.")
                Text("Account credentials and verified sessions stay in this iPhone’s Keychain and are excluded from library backups. Download links can contain private tokens; do not share them in support reports.")
            }
            Section("Support") {
                Link("Project and Issues", destination: URL(string: "https://github.com/nixolas1/myaudiobooks/issues")!)
                Link("Source Add-ons", destination: URL(string: "https://github.com/nixolas1/myaudiobooks-sources")!)
                Link("Contributing", destination: URL(string: "https://github.com/nixolas1/myaudiobooks/blob/main/CONTRIBUTING.md")!)
                Text("Repository access may be required. This app is not affiliated with Audible or the other providers.").font(.caption).foregroundStyle(.secondary)
                Text("When reporting a problem, include the app version, source name and visible error. Keep account credentials and private download links out of reports.").font(.footnote).foregroundStyle(.secondary)
            }
            Section("Platform limits") {
                Text("iOS controls background execution. Motion snooze may stop after playback pauses; return to the app to snooze. Audio format and provider compatibility vary. Protected audio must finish downloading and preparing before playback.")
            }
            Section("Diagnostics preview") {
                Text("Only app/build version, iOS version and runtime architecture are shown. No book, account, identifier, path or log data is collected here. Nothing is sent automatically.").font(.caption).foregroundStyle(.secondary)
                Text(SupportDiagnostics.preview(systemVersion: UIDevice.current.systemVersion).text)
                    .font(.body.monospaced()).textSelection(.enabled)
            }
            Section("Offline licenses") {
                ForEach(BundledNotice.all) { notice in
                    NavigationLink(notice.name) {
                        ScrollView { Text(notice.text() ?? "The bundled notice could not be read.").font(.caption.monospaced()).textSelection(.enabled).frame(maxWidth: .infinity, alignment: .leading).padding() }
                            .navigationTitle(notice.name).navigationBarTitleDisplayMode(.inline)
                    }
                }
                Link("Loot Table catalog upstream", destination: URL(string: "https://github.com/Feanaroo/loot-table")!)
            }
        }.navigationTitle("About and help").navigationBarTitleDisplayMode(.inline)
    }
}
