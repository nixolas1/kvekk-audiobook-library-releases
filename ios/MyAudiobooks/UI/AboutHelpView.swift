import SwiftUI
import UIKit
import UniformTypeIdentifiers

enum KvekkSupportLinks {
    static let project = URL(string: "https://github.com/nixolas1/kvekk-audiobook-library-releases")!
    static let issues = project.appending(path: "issues")
    static let sourceRequests = URL(string: issues.absoluteString + "?q=is%3Aissue+label%3Asource-request")!
    static let sources = project.appending(path: "tree/main/marketplace")
    static let notices = project.appending(path: "blob/main/OPEN_SOURCE_NOTICES.txt")
    static let lootTable = URL(string: "https://github.com/Feanaroo/loot-table")!
}

struct SupportDiagnostics: Equatable {
    let appVersion: String
    let build: String
    let systemVersion: String
    let environment: String
    let architecture: String
    let timestamp: String
    let sources: [String]

    // Never use community-supplied names, identifiers, URLs, error text or
    // account data in a report. Only known catalog names and counts can leave.
    private static let labels = [
        "audible": "Audible", "audiobookbay": "AudiobookBay", "soulseek": "Soulseek",
        "no.deichman.libby": "Libby", "downpour": "Downpour",
        "kobo": "Kobo", "librofm": "Libro.fm", "org.librivox.official": "LibriVox (official)",
        "org.archive.librivox": "LibriVox (Internet Archive)", "goodreads": "Goodreads",
        "org.openlibrary.metadata": "Open Library", "audiobookdb": "AudiobookDB"
    ]

    static func preview(bundle: Bundle = .main, systemVersion: String, at date: Date = Date(),
                        installed: Set<String> = [], enabled: Set<String> = [], failures: Int = 0) -> Self {
        func clean(_ value: String?) -> String {
            guard let value, value.count <= 40,
                  value.range(of: #"^[0-9]{1,10}(?:\.[0-9]{1,10}){0,4}\z"#, options: .regularExpression) != nil else { return "Unknown" }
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
        var sources = installed.compactMap { id in
            labels[id].map { $0 + (enabled.contains(id) ? " · enabled" : " · disabled") }
        }.sorted()
        let other = installed.subtracting(labels.keys).filter { !NativeSourceProviders.isHidden($0) }
        if !other.isEmpty {
            sources.append("Other sources · \(other.intersection(enabled).count) of \(other.count) enabled")
        }
        if failures > 0 { sources.append("Sources that couldn’t load · \(failures)") }
        return Self(appVersion: clean(bundle.infoDictionary?["CFBundleShortVersionString"] as? String),
                    build: clean(bundle.infoDictionary?["CFBundleVersion"] as? String), systemVersion: clean(systemVersion),
                    environment: environment, architecture: architecture, timestamp: date.ISO8601Format(), sources: sources)
    }

    var text: String {
        (["Kvekk \(appVersion) (\(build))", "iOS \(systemVersion)", "\(environment) · \(architecture)",
          "Generated \(timestamp)"] + sources).joined(separator: "\n")
    }
}

struct BundledNotice: Identifiable {
    let name: String
    let filename: String
    var id: String { filename }
    static let all = [
        Self(name: "Kvekk · GNU GPL 3.0", filename: "MyAudiobooks-LICENSE"),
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
    @Environment(SourceCatalog.self) private var catalog: SourceCatalog?
    @Environment(\.openURL) private var openURL
    @State private var capturedAt = Date()
    @State private var copied = false
    @State private var unavailableLink: URL?

    private var report: SupportDiagnostics {
        SupportDiagnostics.preview(systemVersion: UIDevice.current.systemVersion, at: capturedAt,
            installed: Set(catalog?.packages.map(\.id) ?? []), enabled: catalog?.enabledIDs ?? [],
            failures: catalog?.loadErrors.count ?? 0)
    }

    var body: some View {
        let diagnostics = report
        ListenerFlow {
            Section("Kvekk Audiobook Library") {
                LabeledContent("Version", value: "\(diagnostics.appVersion) (\(diagnostics.build))")
                Text("Keep your library and listening progress on this iPhone. You can use Kvekk without creating an account.")
                Button("Replay welcome setup", systemImage: "sparkles.rectangle.stack", action: replaySetup)
            }
            Section("Help and support") {
                supportLink("Open GitHub Issues", KvekkSupportLinks.issues)
                supportLink("Source catalog and add-ons", KvekkSupportLinks.sources)
                supportLink("Request a source", KvekkSupportLinks.sourceRequests)
                supportLink("Kvekk project", KvekkSupportLinks.project)
                Text("Include the source, what you tried and when the problem happened. GitHub issues are public. Leave out passwords, sign-in codes, card numbers, private links, backups and recovery copies.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            listenerHelp
            privacy
            Section("Diagnostics preview") {
                Text("This local snapshot shows the time in UTC, app and device software, CPU architecture and catalog settings. It excludes accounts, books, logs and custom source names. No network test runs and nothing is sent automatically.")
                    .font(.footnote).foregroundStyle(.secondary)
                Text(diagnostics.text).font(.body.monospaced()).textSelection(.enabled)
                Button(copied ? "Copied on this iPhone" : "Copy diagnostics", systemImage: "doc.on.doc") {
                    UIPasteboard.general.setItems([[UTType.plainText.identifier: diagnostics.text]],
                        options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(600)])
                    copied = true
                }
                ShareLink(item: diagnostics.text) { Label("Share diagnostics", systemImage: "square.and.arrow.up") }
            }
            licenses
        }
        .navigationTitle("About and help").navigationBarTitleDisplayMode(.inline)
        .onChange(of: diagnostics.sources) { _, _ in capturedAt = Date(); copied = false }
        .alert("Couldn’t open this link", isPresented: Binding(get: { unavailableLink != nil }, set: { if !$0 { unavailableLink = nil } })) {
            Button("Copy link") {
                if let url = unavailableLink { UIPasteboard.general.string = url.absoluteString }
            }
            Button("Cancel", role: .cancel) {}
        } message: { Text(unavailableLink?.absoluteString ?? "") }
    }

    private func supportLink(_ title: String, _ destination: URL) -> some View {
        Button(title, systemImage: "arrow.up.right.square") {
            openURL(destination) { opened in if !opened { unavailableLink = destination } }
        }.accessibilityAddTraits(.isLink)
    }

    private var listenerHelp: some View {
        Section("Listening and downloads") {
            DisclosureGroup("Find the right recording") {
                Text("In Profile, choose Manage Sources to enable or reorder catalogs. Open a book to compare narrators, lengths and download options. A search result or sample alone doesn’t establish access to a full recording.")
                Text("Connect Audible, Downpour, Kobo or Libro.fm to check purchases. Manage library cards and loans in Libby. Some recordings require the provider’s website or app.")
                Text("Use Goodreads to import public shelves. Goodreads, Open Library and AudiobookDB supply book information, not audio.")
            }
            DisclosureGroup("Listen offline") {
                Text("Open Downloads to check progress, retry a failed transfer or resume after iOS paused work. Let audio finish preparing before listening offline. Library loans can expire.")
                Text("Import Audio Files copies audio into Kvekk. Keep the original files. Removing downloaded audio keeps your saved book and progress.")
            }
            DisclosureGroup("Understand listening dates") {
                Text("Activity counts confirmed listening. Marking a book finished by hand changes its reading status. It doesn’t add listening time or a playback completion.")
                Text("New sessions use the local date and hour where you listened. Older sessions without a saved time zone use your current one and may appear at an approximate time.")
            }
            DisclosureGroup("Move to another phone") {
                Text("In Profile, open Backup and Restore to export a portable backup or set up a weekly one in Files. Keep your audio separately. After restoring, reconnect audio and sign in again.")
                Text("A private recovery ZIP is for troubleshooting a library that can’t open. Backup and Restore accepts portable JSON backups.")
            }
        }
    }

    private var privacy: some View {
        Section("Privacy") {
            DisclosureGroup("Catalogs and accounts") {
                Text("Browsing, searching and comparing recordings can send titles, authors and search terms to enabled catalogs. Images load from their hosts. Community sources and provider websites have their own privacy practices.")
                Text("Connecting a service sends it account and library requests. Audiobookshelf can sync progress with your server. Casting shares the selected media with the device you choose.")
                Text("Portable backups leave out sign-ins and audio. Protect your backups and remove unwanted copies in Files. Deleting Kvekk can remove app data and imported audio.")
            }
            DisclosureGroup("Downloads and peer connections") {
                Text("Downloads contact the file host. Direct torrents also contact trackers and peers. TorBox uses your cloud account. Peers can see your network address when you connect directly.")
                Text("AudiobookBay and Soulseek require your agreement before enabling them. Kvekk searches Soulseek only when you ask. Only access books you have permission to use.")
            }
        }
    }

    private var licenses: some View {
        Section("Offline licenses") {
            Text("Original Kvekk code is licensed under GNU GPL 3.0. Kvekk trademarks, names and brand artwork are reserved. Third-party materials keep their own licenses.")
            Text("Kvekk is independent of the catalog and account providers. These licenses grant no rights to audiobooks or provider services.")
            Text("Series picks uses work from Loot Table by Feanaro under the MIT License. Its community catalog can include incorrect estimates and doesn’t establish regional availability.")
            supportLink("Loot Table on GitHub", KvekkSupportLinks.lootTable)
            supportLink("Published open-source notices", KvekkSupportLinks.notices)
            ForEach(BundledNotice.all) { notice in
                NavigationLink(notice.name) {
                    ScrollView {
                        Text(notice.text() ?? "The bundled notice could not be read.")
                            .font(.caption.monospaced()).textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading).padding()
                    }.listenerPage().navigationTitle(notice.name).navigationBarTitleDisplayMode(.inline)
                }
            }
        }
    }
}
