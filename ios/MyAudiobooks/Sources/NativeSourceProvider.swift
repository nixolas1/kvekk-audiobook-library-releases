import Foundation
import SwiftUI

/// One app-scoped connection per provider. All catalog sessions reuse it so that
/// sign-out, owned editions and refreshed delivery links agree across screens.
@MainActor protocol NativeSourceProvider: AnyObject, Sendable {
    var id: String { get }
    var name: String { get }
    var summary: String { get }
    var hosts: Set<String> { get }

    func search(_ query: String) async throws -> [SourceBook]
    func details(_ book: SourceBook) async throws -> SourceBook
    func browse(_ topic: String) async throws -> [SourceBook]
    func topics(force: Bool) async throws -> [SourceTopicReference]
    func books(topic: SourceTopicReference) async throws -> [SourceBook]
    func resolve(_ book: SourceBook) async throws -> SourceAcquisition
    func accountView(catalog: SourceCatalog, store: LibraryStore) -> AnyView
    func offerView(book: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView
    func manualSearchView(seed: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView?

    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore)
    func refreshDownload(_ job: DownloadJob) async throws -> DownloadPlan?
    func sceneBecameActive()
}

extension NativeSourceProvider {
    func details(_ book: SourceBook) async throws -> SourceBook { book }
    func browse(_ topic: String) async throws -> [SourceBook] { try await search(topic) }
    func topics(force: Bool) async throws -> [SourceTopicReference] { [] }
    func books(topic: SourceTopicReference) async throws -> [SourceBook] { try await browse(topic.value) }
    func resolve(_ book: SourceBook) async throws -> SourceAcquisition {
        .unavailable("Check your account for this recording in Sources.")
    }
    func manualSearchView(seed: SourceBook, targetBookID: String?, catalog: SourceCatalog, store: LibraryStore) -> AnyView? { nil }
    func connectDownloads(_ downloads: DownloadStore, store: LibraryStore) {}
    func refreshDownload(_ job: DownloadJob) async throws -> DownloadPlan? { nil }
    func sceneBecameActive() {}
}

enum NativeSourceProviders {
    static let ids: Set<String> = ["downpour", "kobo", "librofm", "soulseek"]
    // Keep the identifier reserved without constructing an account or opening
    // its Keychain data while protected playback is unavailable on iOS.
    static let hiddenIDs: Set<String> = ["hoopla"]
    static func isHidden(_ id: String) -> Bool { hiddenIDs.contains(id.lowercased()) }
    static func isHiddenListing(name: String) -> Bool {
        name.lowercased().split { !$0.isLetter && !$0.isNumber }.contains { hiddenIDs.contains(String($0)) }
    }
    static func isHiddenHost(_ host: String) -> Bool {
        let value = host.lowercased()
        return value == "hoopladigital.com" || value.hasSuffix(".hoopladigital.com")
    }
    static func isHiddenArtwork(_ url: URL) -> Bool {
        url.host?.lowercased() == "marvel-b1-cdn.bc0a.com" && url.path.lowercased().contains("/cover.hoopladigital.com/")
    }
    static let explicitSearchOnly: Set<String> = ["soulseek"]
    static let optIn: Set<String> = ["audiobookbay", "soulseek"]

    @MainActor static func make(defaults: UserDefaults, secrets: any AccountSecretStore) -> [any NativeSourceProvider] {
        [
            SoulseekProvider(defaults: defaults, secrets: secrets),
            DownpourProvider(defaults: defaults, secrets: secrets),
            KoboProvider(defaults: defaults, secrets: secrets),
            LibroProvider(defaults: defaults, secrets: secrets)
        ]
    }
}
