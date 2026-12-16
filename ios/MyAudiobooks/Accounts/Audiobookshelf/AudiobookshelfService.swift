import Foundation
import Observation
import ImageIO
import CryptoKit

@MainActor @Observable final class AudiobookshelfService {
    private(set) var connection: AudiobookshelfConnection?
    private(set) var libraries: [AudiobookshelfLibrary] = []
    private(set) var books: [AudiobookshelfItem] = []
    private(set) var total = 0
    private(set) var page = 0
    private(set) var query = ""
    private(set) var busy = false
    private(set) var error: String?
    private(set) var syncMessage: String?
    private(set) var generation = UUID()
    private(set) var mappings: [AudiobookshelfMapping] = []
    private(set) var uploads: [AudiobookshelfUploadReceipt] = []
    private(set) var coverRevision = 0
    let root: URL
    let library: LibraryStore
    private let secrets: any AccountSecretStore
    private let transport: any AudiobookshelfTransport
    private var knownConnections: [AudiobookshelfConnection] = []
    private var ledgerAvailable = true
    @ObservationIgnored weak var progressOutbox: AudiobookshelfProgressOutbox?
    @ObservationIgnored private(set) var client: AudiobookshelfClient?
    @ObservationIgnored private var requestGeneration = UUID()
    @ObservationIgnored private var credentialGeneration = UUID()

    private struct State: Codable {
        var connection: AudiobookshelfConnection?
        var mappings: [AudiobookshelfMapping]
        // Both fields are absent from pre-receipt installations.
        var knownConnections: [AudiobookshelfConnection]?
        var uploads: [AudiobookshelfUploadReceipt]?
    }
    private static let maxStateBytes = 64 * 1024 * 1024

    init(library: LibraryStore, secrets: any AccountSecretStore, root: URL, transport: any AudiobookshelfTransport = NativeAudiobookshelfTransport()) {
        self.library = library; self.secrets = secrets; self.root = root; self.transport = transport
        do {
            try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            let file = root.appending(path: "state.json")
            guard FileManager.default.fileExists(atPath: file.path) else { return }
            let data = try Data(contentsOf: file, options: .mappedIfSafe)
            guard data.count <= Self.maxStateBytes else { throw AudiobookshelfError.invalidResponse }
            let state = try JSONDecoder().decode(State.self, from: data)
            mappings = state.mappings
            uploads = state.uploads ?? []
            knownConnections = state.knownConnections ?? []
            recoverArchiveStaging()
            if let saved = state.connection {
                knownConnections.removeAll { $0.id == saved.id }
                knownConnections.append(saved)
                guard let data = try secrets.read(account: "abs." + saved.id.uuidString) else {
                    error = "Sign in again to use your saved server books."
                    return
                }
                let credentials = try JSONDecoder().decode(AudiobookshelfCredentials.self, from: data)
                guard credentials.userID == saved.userID else { throw AudiobookshelfError.staleAccount }
                client = try makeClient(saved, credentials: credentials)
                connection = saved
            }
        } catch {
            ledgerAvailable = false
            self.error = "The saved server connection could not be opened. Existing records and local audio were kept."
        }
    }

    var scope: AudiobookshelfScope? {
        guard let connection, let libraryID = connection.libraryID, client != nil else { return nil }
        return AudiobookshelfScope(generation: generation, removalGeneration: library.removalGeneration,
                                   connectionID: connection.id, userID: connection.userID, libraryID: libraryID)
    }

    func requireCurrent(_ original: AudiobookshelfScope) throws {
        try Task.checkCancellation()
        guard original == scope else { throw AudiobookshelfError.staleAccount }
    }

    private func makeClient(_ connection: AudiobookshelfConnection, credentials: AudiobookshelfCredentials) throws -> AudiobookshelfClient {
        let key = "abs." + connection.id.uuidString, secrets = self.secrets, token = credentialGeneration
        return AudiobookshelfClient(policy: try AudiobookshelfURLPolicy(connection.endpoint.absoluteString), credentials: credentials, transport: transport) { @MainActor [weak self] next in
            guard let self, self.credentialGeneration == token, self.connection?.id == connection.id,
                  self.connection?.userID == connection.userID, next.userID == connection.userID else { throw AudiobookshelfError.staleAccount }
            try secrets.write(try JSONEncoder().encode(next), account: key)
        }
    }

    func connect(endpoint: String, username: String, password: String, apiKey: String) async {
        guard ledgerAvailable else { return }
        let token = UUID(); requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let policy = try AudiobookshelfURLPolicy(endpoint)
            let credentials: AudiobookshelfCredentials, user: AudiobookshelfUser
            if !apiKey.isEmpty {
                guard !apiKey.contains("\n"), !apiKey.contains("\r") else { throw AudiobookshelfError.invalidResponse }
                let provisional = AudiobookshelfCredentials(accessToken: apiKey, refreshToken: nil, userID: "", apiKey: true)
                let candidate = AudiobookshelfClient(policy: policy, credentials: provisional, transport: transport)
                user = try await candidate.me()
                credentials = AudiobookshelfCredentials(accessToken: apiKey, refreshToken: nil, userID: user.id, apiKey: true)
            } else {
                (credentials, user) = try await AudiobookshelfClient(policy: policy, transport: transport).login(username: username, password: password)
            }
            try Task.checkCancellation()
            guard requestGeneration == token else { return }
            // Reuse a disconnected namespace only after fresh proof of the exact server and user.
            let saved = knownConnections.last { $0.endpoint == policy.endpoint && $0.userID == user.id }
            let value = AudiobookshelfConnection(id: saved?.id ?? UUID(), endpoint: policy.endpoint, userID: user.id, username: user.username,
                libraryID: saved?.libraryID, canDownload: user.canDownload, canUpload: user.canUpload)
            let old = connection
            try secrets.write(try JSONEncoder().encode(credentials), account: "abs." + value.id.uuidString)
            try saveConnection(value)
            credentialGeneration = UUID()
            client = try makeClient(value, credentials: credentials)
            libraries = []
            invalidateSelection()
            if let old, old.id != value.id { try? secrets.remove(account: "abs." + old.id.uuidString) }
            await refreshLibraries()
        } catch is CancellationError { }
        catch { if requestGeneration == token { self.error = safe(error) } }
    }

    func disconnect() throws {
        let old = connection
        try saveConnection(nil)
        credentialGeneration = UUID()
        client = nil; libraries = []
        invalidateSelection()
        if let old { try secrets.remove(account: "abs." + old.id.uuidString) }
    }

    private func invalidateSelection() {
        generation = UUID()
        cancelLookup()
        books = []; page = 0; total = 0; query = ""; syncMessage = nil
        progressOutbox?.scopeChanged()
    }

    func cancelLookup() { requestGeneration = UUID(); busy = false }

    func refreshLibraries() async {
        guard let client else { return }
        let account = generation, token = UUID(); requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let found = try await client.libraries()
            try Task.checkCancellation()
            guard account == generation, token == requestGeneration else { return }
            libraries = found
            if var current = connection, let id = current.libraryID, !found.contains(where: { $0.id == id }) {
                current.libraryID = nil
                try saveConnection(current)
                invalidateSelection()
            }
        } catch is CancellationError { }
        catch { if account == generation, token == requestGeneration { self.error = safe(error) } }
    }

    func selectLibrary(_ id: String) throws {
        guard var current = connection, libraries.contains(where: { $0.id == id }) else { throw AudiobookshelfError.permission }
        guard current.libraryID != id else { return }
        current.libraryID = id
        try saveConnection(current)
        invalidateSelection()
    }

    func browse(query: String, next: Bool = false) async {
        guard let client, let scope else { return }
        let token = UUID(), target = next ? page + 1 : 0
        requestGeneration = token; busy = true; error = nil
        defer { if requestGeneration == token { busy = false } }
        do {
            let found = try await client.browse(library: scope.libraryID, page: target, query: query)
            try requireCurrent(scope)
            guard token == requestGeneration else { return }
            if !next { books = [] }
            var seen = Set(books.map(\.id))
            books += found.books.filter { seen.insert($0.id).inserted }
            self.query = query; page = target; total = found.total
        } catch is CancellationError { }
        catch { if token == requestGeneration { self.error = safe(error) } }
    }

    /// Only a complete, unfiltered, stable scan can retire a previously indexed server item.
    /// Each import is independently durable. A cancelled scan can safely start again at page zero.
    func syncLibrary(activeBookID: String? = nil, currentBookID: @MainActor () -> String? = { nil }) async {
        guard let client, let scope else { error = "Connect and choose a server library first."; return }
        let token = UUID()
        requestGeneration = token; busy = true; error = nil; syncMessage = nil
        defer { if requestGeneration == token { busy = false } }
        func check() throws {
            try requireCurrent(scope)
            guard requestGeneration == token else { throw CancellationError() }
        }
        do {
            var seen = Set<String>(), expected: Int?, page = 0
            repeat {
                let batch = try await client.browse(library: scope.libraryID, page: page, query: "")
                try check()
                guard expected == nil || expected == batch.total,
                      !batch.books.isEmpty || batch.total == 0 else { throw AudiobookshelfError.invalidResponse }
                expected = batch.total
                for row in batch.books {
                    try check()
                    guard seen.insert(row.id).inserted, seen.count <= batch.total else { throw AudiobookshelfError.invalidResponse }
                    let item = row.tracks.isEmpty ? try await client.item(row.id) : row
                    try check()
                    guard item.libraryID == scope.libraryID else { throw AudiobookshelfError.staleAccount }
                    guard !item.tracks.isEmpty else { continue }
                    let book = try importItem(item)
                    if book.id != activeBookID {
                        await progressOutbox?.refreshBeforePlayback(bookID: book.id, validatedItem: item, currentBookID: currentBookID)
                        try check()
                    }
                    if book.sourceID == "audiobookshelf", cachedCover(bookID: book.id) == nil {
                        _ = try? await cacheCover(itemID: item.id)
                        try check()
                    }
                    syncMessage = "Synced \(seen.count) of \(batch.total) books"
                }
                page += 1
            } while seen.count < (expected ?? 0)
            try check()
            var next = mappings
            var changed = false
            for i in next.indices where scope.owns(next[i]) && !seen.contains(next[i].itemID) && next[i].unavailable != true {
                next[i].unavailable = true
                changed = true
            }
            if changed { try saveRecords(next, uploads: uploads) }
            syncMessage = "Synced \(seen.count) \(seen.count == 1 ? "book" : "books")."
        } catch is CancellationError { }
        catch { if token == requestGeneration { self.error = safe(error) } }
    }

    func importItem(_ item: AudiobookshelfItem) throws -> LibraryBook {
        guard let scope, scope.libraryID == item.libraryID else { throw AudiobookshelfError.staleAccount }
        if let mapping = mappings.first(where: { scope.owns($0) && $0.itemID == item.id }),
           let book = liveBook(for: mapping) {
            if !item.tracks.isEmpty { try adoptExpandedMedia(item, bookID: book.id) }
            return book
        }
        let identity = [scope.connectionID.uuidString, scope.userID, item.libraryID, item.id].joined(separator: ":")
        let book = try library.saveCatalogBook(sourceID: "audiobookshelf", sourceBookID: identity, title: item.title, author: item.author,
            summary: item.summary, coverURL: nil, series: item.series, narrator: item.narrator, releaseDate: nil, durationSeconds: item.duration, sizeBytes: item.bytes)
        var next = mappings.filter { !(scope.owns($0) && $0.itemID == item.id) }
        next.append(AudiobookshelfMapping(id: UUID(), connectionID: scope.connectionID, userID: scope.userID, libraryID: item.libraryID,
            itemID: item.id, bookID: book.id, revision: item.mediaRevision, tracks: item.tracks, addedAt: book.addedAt))
        try saveRecords(next, uploads: uploads)
        if !item.tracks.isEmpty { try adoptExpandedMedia(item, bookID: book.id) }
        return book
    }

    func adoptExpandedMedia(_ item: AudiobookshelfItem, bookID: String) throws {
        guard let scope, scope.libraryID == item.libraryID,
              let i = mappings.firstIndex(where: { scope.owns($0) && $0.itemID == item.id && $0.bookID == bookID }),
              let book = liveBook(for: mappings[i]), !item.tracks.isEmpty else { throw AudiobookshelfError.staleAccount }
        let mapping = mappings[i]
        // An already interpreted recording cannot inherit new offsets silently.
        guard mapping.revision == item.mediaRevision || (mapping.tracks.isEmpty && !library.hasAudio(book)) else {
            if mapping.unavailable != true {
                var next = mappings
                next[i].unavailable = true
                try saveRecords(next, uploads: uploads)
            }
            throw AudiobookshelfError.staleAccount
        }
        if book.tracks.isEmpty {
            book.tracks = item.tracks.map { AudioTrack(filename: "", title: $0.title, duration: $0.duration) }
            do { try library.context.save() } catch { library.context.rollback(); throw error }
        }
        if mapping.revision != item.mediaRevision || mapping.unavailable == true {
            var next = mappings
            next[i].revision = item.mediaRevision; next[i].tracks = item.tracks; next[i].unavailable = nil
            try saveRecords(next, uploads: uploads)
        }
    }

    func liveBook(for mapping: AudiobookshelfMapping) -> LibraryBook? {
        library.books.first { $0.id == mapping.bookID && (mapping.addedAt == nil || $0.addedAt == mapping.addedAt) }
    }

    func mapping(itemID: String) -> AudiobookshelfMapping? {
        guard let scope else { return nil }
        return mappings.first { scope.owns($0) && $0.itemID == itemID && liveBook(for: $0) != nil }
    }

    func mapping(bookID: String) -> AudiobookshelfMapping? {
        guard let scope else { return nil }
        return mappings.first { scope.owns($0) && $0.bookID == bookID && $0.unavailable != true && liveBook(for: $0) != nil }
    }

    func receipt(bookID: String) -> AudiobookshelfUploadReceipt? {
        guard let scope, let book = library.books.first(where: { $0.id == bookID }) else { return nil }
        return uploads.last { scope.owns($0) && $0.bookID == bookID && $0.addedAt == book.addedAt }
    }

    var cloudBookIDs: Set<String> { cloudBookIDs(includingReceipts: true) }
    var streamableBookIDs: Set<String> { cloudBookIDs(includingReceipts: false) }

    private func cloudBookIDs(includingReceipts: Bool) -> Set<String> {
        guard let scope else { return [] }
        let live = Dictionary(uniqueKeysWithValues: library.books.map { ($0.id, $0.addedAt) })
        var ids = Set<String>()
        for row in mappings where scope.owns(row) && !row.tracks.isEmpty && row.unavailable != true {
            guard let date = live[row.bookID], row.addedAt == nil || date == row.addedAt else { continue }
            ids.insert(row.bookID)
        }
        guard includingReceipts else { return ids }
        for receipt in uploads where scope.owns(receipt) && receipt.status == .accepted && live[receipt.bookID] == receipt.addedAt {
            // Acceptance is a durable copy receipt. Streaming and local removal still require verification.
            ids.insert(receipt.bookID)
        }
        return ids
    }

    func acceptBaseline(mappingID: UUID, progress: AudiobookshelfRemoteProgress?) throws {
        guard let scope, let i = mappings.firstIndex(where: { $0.id == mappingID && scope.owns($0) && $0.unavailable != true }),
              liveBook(for: mappings[i]) != nil else { throw AudiobookshelfError.staleAccount }
        guard mappings[i].baseline != progress else { return }
        var next = mappings; next[i].baseline = progress
        try saveRecords(next, uploads: uploads)
    }

    func applyServerProgress(bookID: String, progress: AudiobookshelfRemoteProgress) throws {
        guard let mapping = mapping(bookID: bookID), let book = liveBook(for: mapping),
              let track = mapping.tracks.lastIndex(where: { $0.offset <= progress.position }),
              book.tracks.indices.contains(track) else { throw AudiobookshelfError.invalidResponse }
        let position = min(mapping.tracks[track].duration, max(0, progress.position - mapping.tracks[track].offset))
        guard book.trackIndex != track || book.positionSeconds != position || book.finished != progress.finished else { return }
        book.trackIndex = track; book.positionSeconds = position
        do {
            if book.finished != progress.finished { try library.setLibraryFinished(book, progress.finished) }
            else { try library.context.save() }
        } catch { library.context.rollback(); throw error }
    }

    private func saveConnection(_ next: AudiobookshelfConnection?) throws {
        var known = knownConnections
        if let next {
            known.removeAll { $0.id == next.id }
            known.append(next)
        }
        try persist(State(connection: next, mappings: mappings, knownConnections: known, uploads: uploads))
        knownConnections = known; connection = next
    }

    /// Publish only after the whole association (receipt, recording and progress baseline) is durable.
    func saveRecords(_ next: [AudiobookshelfMapping], uploads: [AudiobookshelfUploadReceipt]) throws {
        try persist(State(connection: connection, mappings: next, knownConnections: knownConnections, uploads: uploads))
        mappings = next; self.uploads = uploads
        progressOutbox?.scheduleIfNeeded()
    }

    func requireDurableArchive(_ receipt: AudiobookshelfUploadReceipt, mapping: AudiobookshelfMapping) throws {
        let data = try Data(contentsOf: root.appending(path: "state.json"), options: .mappedIfSafe)
        guard data.count <= Self.maxStateBytes else { throw AudiobookshelfArchiveError.unconfirmed }
        let state = try JSONDecoder().decode(State.self, from: data)
        guard state.connection == connection, state.uploads?.contains(receipt) == true,
              state.mappings.contains(where: { $0.id == mapping.id && $0.connectionID == receipt.connectionID &&
                  $0.userID == receipt.userID && $0.libraryID == receipt.libraryID && $0.itemID == receipt.itemID &&
                  $0.bookID == receipt.bookID && $0.revision == mapping.revision && $0.tracks == mapping.tracks &&
                  $0.unavailable != true }) else { throw AudiobookshelfArchiveError.unconfirmed }
    }

    private func persist(_ state: State) throws {
        guard ledgerAvailable else { throw AudiobookshelfError.invalidResponse }
        let data = try JSONEncoder().encode(state)
        guard data.count <= Self.maxStateBytes else { throw AudiobookshelfError.invalidResponse }
        try data.write(to: root.appending(path: "state.json"), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func safe(_ error: Error) -> String {
        (error as? AudiobookshelfError)?.localizedDescription ?? (error as? AudiobookshelfArchiveError)?.localizedDescription
            ?? "The server could not complete the request. Local books and audio were kept."
    }
    func reportRecoveryProblem() {
        error = "A previous cleanup was interrupted. Your server link and remaining files were kept."
    }
}

extension AudiobookshelfService {
    private func coverFile(_ mapping: AudiobookshelfMapping) -> URL {
        coverFile(connectionID: mapping.connectionID, userID: mapping.userID, libraryID: mapping.libraryID, itemID: mapping.itemID)
    }
    private func coverFile(connectionID: UUID, userID: String, libraryID: String, itemID: String) -> URL {
        let key = (try? JSONEncoder().encode([userID, libraryID, itemID])) ?? Data()
        let name = SHA256.hash(data: key).map { String(format: "%02x", $0) }.joined()
        return root.appending(path: "Covers").appending(path: connectionID.uuidString).appending(path: name + ".image")
    }

    /// A saved book keeps its own private cached image while disconnected. No bearer URL is exposed.
    func cachedCover(bookID: String) -> URL? {
        _ = coverRevision
        guard let mapping = mappings.first(where: { $0.bookID == bookID && liveBook(for: $0)?.sourceID == "audiobookshelf" }) else { return nil }
        let file = coverFile(mapping)
        guard FileManager.default.fileExists(atPath: file.path) else { return nil }
        return file
    }

    func cacheCover(itemID: String) async throws -> URL {
        guard let client, let scope else { throw AudiobookshelfError.notConnected }
        var url = URLComponents(url: try client.policy.url("api", "items", itemID, "cover"), resolvingAgainstBaseURL: false)!
        url.queryItems = [URLQueryItem(name: "width", value: "600"), URLQueryItem(name: "format", value: "jpeg")]
        let data = try await client.raw(url.url!, limit: 2 * 1024 * 1024)
        try requireCurrent(scope)
        guard let source = CGImageSourceCreateWithData(data as CFData, nil), CGImageSourceGetCount(source) == 1,
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any], let width = props[kCGImagePropertyPixelWidth] as? Int,
              let height = props[kCGImagePropertyPixelHeight] as? Int, width > 0, height > 0, width <= 4096, height <= 4096, width * height <= 16_000_000 else { throw AudiobookshelfError.invalidResponse }
        let file = coverFile(connectionID: scope.connectionID, userID: scope.userID, libraryID: scope.libraryID, itemID: itemID)
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        coverRevision &+= 1
        return file
    }
}
