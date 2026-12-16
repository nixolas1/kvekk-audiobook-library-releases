import CryptoKit
import Foundation

struct CompanionEdition: Codable, Sendable {
    let version: Int
    let generation: UUID
    let index: CompanionIndex
    let candidate: CompanionCandidate?
    let alternatives: [CompanionCandidate]
    let fileSize: Int

    var upgrade: CompanionCandidate? {
        guard !index.hasInteriorArt, let candidate else { return nil }
        return alternatives.first { $0.illustrated || ($0.size ?? 0) > (candidate.size ?? fileSize) }
    }
}

struct CompanionVolume: Sendable {
    let edition: CompanionEdition
    let archive: CompanionArchive
    var index: CompanionIndex { edition.index }
}

struct CompanionPending: Codable, Sendable {
    let work: CompanionWork
    let choices: [CompanionCandidate]
    let alternatives: [CompanionCandidate]
    let partial: UUID
}

enum CompanionProgress: Sendable {
    case searching
    case downloading(CompanionCandidate, received: Int, total: Int?)
    case analyzing
}

struct CompanionCache: Sendable {
    let directory: URL

    init(root: URL, bookID: String) {
        let key = SHA256.hash(data: Data(bookID.utf8)).map { String(format: "%02x", $0) }.joined()
        directory = root.appending(path: "Companion", directoryHint: .isDirectory).appending(path: key, directoryHint: .isDirectory)
    }

    private var manifest: URL { directory.appending(path: "edition.json") }
    private var pendingURL: URL { directory.appending(path: "pending.json") }
    private func epub(_ id: UUID) -> URL { directory.appending(path: "\(id.uuidString).epub") }
    func partial(_ id: UUID) -> URL { directory.appending(path: "\(id.uuidString).part") }

    func prepare() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var local = directory, attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        try local.setResourceValues(attributes)
    }

    private func load<T: Decodable>(_ type: T.Type, at url: URL) throws -> T? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey])
        guard values.isRegularFile == true, values.isSymbolicLink != true, let bytes = values.fileSize, bytes <= 12 * 1024 * 1024
        else { throw CompanionError.unavailable }
        return try JSONDecoder().decode(type, from: Data(contentsOf: url))
    }

    func restore() throws -> CompanionVolume? {
        guard let edition = try load(CompanionEdition.self, at: manifest) else { return nil }
        let url = epub(edition.generation), index = edition.index
        guard edition.version == 1, try url.resourceValues(forKeys: [.fileSizeKey]).fileSize == edition.fileSize,
              !index.documents.isEmpty, !index.chapters.isEmpty, index.documents.count <= 1024,
              index.chapters.count <= 3072, index.images.count <= 4096,
              index.chapters.enumerated().allSatisfy({ $0.offset == $0.element.id && index.documents.indices.contains($0.element.document) }),
              index.images.enumerated().allSatisfy({ pair in
                  let image = pair.element
                  return image.id == pair.offset && index.chapters.indices.contains(image.chapter) &&
                    index.chapters[image.chapter].document == image.document && image.ordinal >= 0 &&
                    image.width > 0 && image.height > 0
              }) else { throw CompanionError.unavailable }
        let archive = try CompanionArchive(url: url)
        guard index.documents.allSatisfy({ archive.canonical($0.path) == $0.path }),
              index.images.allSatisfy({ archive.canonical($0.path) == $0.path }) else { throw CompanionError.unavailable }
        return CompanionVolume(edition: edition, archive: archive)
    }

    func pending() -> CompanionPending? {
        guard let state = try? load(CompanionPending.self, at: pendingURL),
              (1...3).contains(state.choices.count), state.alternatives.count <= 8 else { return nil }
        return state
    }

    func received(_ state: CompanionPending) -> Int {
        (try? partial(state.partial).resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
    }

    func remember(_ state: CompanionPending) throws {
        let previous = pending()
        try JSONEncoder().encode(state).write(to: pendingURL, options: .atomic)
        if let previous, previous.partial != state.partial { try? FileManager.default.removeItem(at: partial(previous.partial)) }
    }

    func discardPending() {
        if let previous = pending() { try? FileManager.default.removeItem(at: partial(previous.partial)) }
        try? FileManager.default.removeItem(at: pendingURL)
    }

    /// Publish the immutable EPUB before replacing the manifest. Until that final atomic
    /// write succeeds, the last working edition and all its artwork remain available.
    func publish(_ file: URL, candidate: CompanionCandidate?, alternatives: [CompanionCandidate]) throws -> CompanionVolume {
        let previous = try? load(CompanionEdition.self, at: manifest)
        let archive = try CompanionArchive(url: file)
        let index = try CompanionAnalyzer.analyze(archive)
        guard let size = try file.resourceValues(forKeys: [.fileSizeKey]).fileSize else { throw CompanionError.storage }
        let edition = CompanionEdition(version: 1, generation: UUID(), index: index, candidate: candidate,
                                       alternatives: alternatives, fileSize: size)
        let encoded = try JSONEncoder().encode(edition)
        guard encoded.count <= 12 * 1024 * 1024 else { throw CompanionError.tooLarge }
        try Task.checkCancellation()
        let destination = epub(edition.generation)
        try FileManager.default.moveItem(at: file, to: destination)
        do {
            try Task.checkCancellation()
            try encoded.write(to: manifest, options: .atomic)
        } catch {
            try? FileManager.default.removeItem(at: destination)
            throw error
        }
        discardPending()
        if let previous { try? FileManager.default.removeItem(at: epub(previous.generation)) }
        return CompanionVolume(edition: edition, archive: archive)
    }

    func importBook(_ url: URL) throws -> CompanionVolume {
        guard url.isFileURL else { throw CompanionError.unsafe }
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        try prepare()
        let staging = partial(UUID())
        defer { try? FileManager.default.removeItem(at: staging) }
        var coordinationError: NSError?
        var copied: Result<Void, Error>?
        NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &coordinationError) { source in
            copied = Result { try Self.copyBounded(source, to: staging) }
        }
        if let coordinationError { throw coordinationError }
        guard let copied else { throw CompanionError.unavailable }
        try copied.get()
        return try publish(staging, candidate: nil, alternatives: [])
    }

    private static func copyBounded(_ source: URL, to staging: URL) throws {
        let values = try source.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard values.isRegularFile == true, values.isSymbolicLink != true else { throw CompanionError.unsafe }
        guard (values.fileSize ?? 0) <= CompanionArchive.fileLimit else { throw CompanionError.tooLarge }
        let input = try FileHandle(forReadingFrom: source)
        defer { try? input.close() }
        guard FileManager.default.createFile(atPath: staging.path, contents: nil) else { throw CompanionError.storage }
        let output = try FileHandle(forWritingTo: staging)
        defer { try? output.close() }
        var count = 0
        while let block = try input.read(upToCount: 128 * 1024), !block.isEmpty {
            try Task.checkCancellation()
            count += block.count
            guard count <= CompanionArchive.fileLimit else { throw CompanionError.tooLarge }
            try output.write(contentsOf: block)
        }
    }
}

/// The session owns one repository per library and book. The actor keeps parsing and
/// local imports off the UI thread. A pending record contains no temporary download URL.
actor CompanionRepository {
    let cache: CompanionCache
    let provider: any CompanionProviding

    init(cache: CompanionCache, provider: any CompanionProviding = CompanionDiscovery()) {
        self.cache = cache
        self.provider = provider
    }

    func restore() throws -> CompanionVolume? { try cache.restore() }

    func resumeState(for work: CompanionWork) -> (CompanionPending, Int)? {
        guard let pending = cache.pending(), pending.work == work else { return nil }
        return (pending, cache.received(pending))
    }

    func importBook(_ url: URL) throws -> CompanionVolume { try cache.importBook(url) }

    func acquire(_ work: CompanionWork, selecting candidate: CompanionCandidate? = nil, alternatives: [CompanionCandidate] = [],
                 resume: Bool = false, progress: @escaping @Sendable (CompanionProgress) -> Void) async throws -> CompanionVolume {
        try cache.prepare()
        var current: CompanionPending
        if resume, let pending = cache.pending(), pending.work == work {
            current = pending
        } else if let candidate {
            current = CompanionPending(work: work, choices: [candidate], alternatives: alternatives, partial: UUID())
        } else {
            progress(.searching)
            let ranked = try await provider.search(work)
            guard !ranked.isEmpty else { throw CompanionError.notFound }
            current = CompanionPending(work: work, choices: Array(ranked.prefix(3)),
                                       alternatives: Array(ranked.prefix(8)), partial: UUID())
        }
        try Task.checkCancellation()
        var lastError = CompanionError.invalidBook
        while let edition = current.choices.first {
            try Task.checkCancellation()
            let state = current, part = cache.partial(state.partial)
            try cache.remember(state)
            do {
                progress(.downloading(edition, received: cache.received(state), total: nil))
                try await provider.download(edition, to: part) { count, total in
                    progress(.downloading(edition, received: count, total: total))
                }
                try Task.checkCancellation()
                progress(.analyzing)
                guard try Self.checksum(part) == edition.md5 else { throw CompanionError.checksum }
                return try cache.publish(part, candidate: edition, alternatives: state.alternatives.filter { $0.id != edition.id })
            } catch {
                try Task.checkCancellation()
                if error is CancellationError { throw error }
                guard let reason = error as? CompanionError else { throw CompanionError.storage }
                if reason == .storage { throw reason }
                lastError = reason
                if reason == .transfer && current.choices.count == 1 { throw reason }
                current = CompanionPending(work: work, choices: Array(state.choices.dropFirst()),
                                           alternatives: state.alternatives.filter { $0.id != edition.id }, partial: UUID())
            }
        }
        cache.discardPending()
        throw lastError
    }

    static func checksum(_ url: URL) throws -> String {
        let input = try FileHandle(forReadingFrom: url)
        defer { try? input.close() }
        var digest = Insecure.MD5()
        var count = 0
        while let block = try input.read(upToCount: 128 * 1024), !block.isEmpty {
            try Task.checkCancellation()
            count += block.count
            guard count <= CompanionArchive.fileLimit else { throw CompanionError.tooLarge }
            digest.update(data: block)
        }
        return digest.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
