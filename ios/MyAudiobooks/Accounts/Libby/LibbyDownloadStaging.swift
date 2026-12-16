import AVFoundation
import CryptoKit
import Foundation

/// Staging names are derived locally. A provider URL, title or restored string is
/// never used as a path component. Check the root again before destructive work.
struct LibbyDownloadStaging: Sendable {
    let root: URL
    let jobID: UUID
    let revision: String
    let directory: URL

    init(root: URL, jobID: UUID, revision: String) throws {
        guard revision.utf8.count == 64, revision.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) }) else {
            throw LibraryError.unsafePath
        }
        self.root = root
        self.jobID = jobID
        self.revision = revision
        let job = root.appending(path: jobID.uuidString, directoryHint: .isDirectory)
        directory = job.appending(path: revision, directoryHint: .isDirectory)
        for location in [root, job, directory] {
            try Self.check(location)
            try FileManager.default.createDirectory(at: location, withIntermediateDirectories: true,
                attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            try Self.check(location)
        }
    }

    static func check(_ url: URL) throws {
        guard url.isFileURL, url.standardizedFileURL.pathComponents == url.resolvingSymlinksInPath().pathComponents,
              (try? url.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink) != true else { throw LibraryError.unsafePath }
    }

    func availableBytes() throws -> Int64 {
        let values = try directory.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey, .volumeAvailableCapacityKey])
        let available = values.volumeAvailableCapacityForImportantUsage ?? Int64(values.volumeAvailableCapacity ?? 0)
        guard available > OfflineAudioBudget.reserve else { throw LibbyTransferError.insufficientSpace }
        return available - OfflineAudioBudget.reserve
    }

    func part(_ index: Int, kind: LibbyAudioReceipt.Kind) -> URL {
        directory.appending(path: String(format: "%04d", index) + "." + kind.rawValue)
    }
    var book: URL { directory.appending(path: "book.m4b") }
    private var manifest: URL { directory.appending(path: "publication.json") }
    var hasPublication: Bool {
        (try? Self.check(manifest)) != nil && FileManager.default.fileExists(atPath: manifest.path)
    }

    func store(_ publication: LibbyPublication) throws {
        try Self.check(manifest)
        guard publication.revision == revision, publication.jobID == jobID else { throw LibbyTransferError.stagingLost }
        let data = try JSONEncoder().encode(publication)
        guard data.count <= 8 * 1_024 * 1_024 else { throw LibbyError.invalidResponse }
        try data.write(to: manifest, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func load() throws -> LibbyPublication {
        try Self.check(manifest)
        let values = try manifest.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, let size = values.fileSize, size > 0, size <= 8 * 1_024 * 1_024 else {
            throw LibbyTransferError.stagingLost
        }
        let record = try JSONDecoder().decode(LibbyPublication.self, from: Data(contentsOf: manifest))
        guard record.jobID == jobID, record.revision == revision, record.parts.count <= 1_000,
              record.chapters.count <= 10_000, !record.parts.isEmpty,
              Set(record.parts.map(\.digest)).count == record.parts.count else { throw LibbyTransferError.stagingLost }
        return record
    }

    func removeOwned(_ location: URL) throws {
        guard location.deletingLastPathComponent().pathComponents == directory.pathComponents else { throw LibraryError.unsafePath }
        try Self.check(location)
        if FileManager.default.fileExists(atPath: location.path) {
            let values = try location.resourceValues(forKeys: [.isRegularFileKey, .isDirectoryKey])
            let scratch = values.isDirectory == true && UUID(uuidString: location.lastPathComponent) != nil
            guard values.isRegularFile == true || scratch else { throw LibraryError.unsafePath }
            try FileManager.default.removeItem(at: location)
        }
    }

    func discardAfterPublication() {
        guard (try? Self.check(directory)) != nil else { return }
        try? FileManager.default.removeItem(at: directory)
    }
}

struct LibbyAudioReceipt: Codable, Equatable, Sendable {
    enum Kind: String, Codable, Sendable { case mp3, m4a, m4b, aac }
    let kind: Kind
    let bytes: Int64
    let duration: Double
    let digest: String

    static func kind(of url: URL) throws -> Kind {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        let prefix = try handle.read(upToCount: 16) ?? Data()
        if prefix.dropFirst(4).starts(with: Data("ftyp".utf8)) { return .m4a }
        if prefix.starts(with: Data("ID3".utf8)) { return .mp3 }
        guard prefix.count >= 2, prefix[0] == 0xff, prefix[1] & 0xe0 == 0xe0 else {
            throw LibbyTransferError.unsafeRepresentation
        }
        return prefix[1] & 0x06 == 0 ? .aac : .mp3
    }

    static func hash(_ url: URL) async throws -> String {
        try LibbyDownloadStaging.check(url)
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var hash = SHA256()
        while let chunk = try file.read(upToCount: 512 * 1_024), !chunk.isEmpty {
            try Task.checkCancellation()
            hash.update(data: chunk)
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }

    static func inspect(_ url: URL, kind: Kind, expectedBytes: Int64?, duration: Double?) async throws -> Self {
        try LibbyDownloadStaging.check(url)
        let bytes = try await DownloadAudioValidator().validate(url, expectedBytes: expectedBytes)
        let file = try AVAudioFile(forReading: url)
        let seconds = Double(file.length) / file.processingFormat.sampleRate
        guard seconds.isFinite, seconds > 0 else { throw LibbyTransferError.invalidOutput }
        if let duration {
            guard duration.isFinite, duration > 0, abs(seconds - duration) <= max(0.25, min(2, duration * 0.01)) else {
                throw LibbyTransferError.unsafeRepresentation
            }
        }
        return Self(kind: kind, bytes: bytes, duration: seconds, digest: try await hash(url))
    }

    func verify(_ url: URL) async throws {
        try LibbyDownloadStaging.check(url)
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard values.isRegularFile == true, bytes > 0, bytes <= OfflineAudioBudget.maximum,
              duration.isFinite, duration > 0, Int64(values.fileSize ?? -1) == bytes,
              try await Self.hash(url) == digest else { throw LibbyTransferError.stagingLost }
    }
}

struct LibbyPartProgress: Sendable {
    let index: Int
    let attempt: Int
    let bytes: Int64
    let complete: Bool
    let reused: Bool
}

enum LibbyPartBatch {
    typealias Progress = @Sendable (LibbyPartProgress) async throws -> Void
    private struct Result: Sendable {
        let index: Int
        let attempt: Int
        let receipt: LibbyAudioReceipt
        let temporary: URL?
    }

    static func expectedBytes(_ parts: [LibbyAudioPart]) throws -> Int64? {
        guard !parts.isEmpty, parts.count <= 1_000 else { throw LibbyError.invalidResponse }
        var known: Int64 = 0
        for part in parts {
            guard part.durationSeconds.isFinite, part.durationSeconds > 0 else { throw LibbyError.invalidResponse }
            if let bytes = part.expectedBytes {
                guard bytes > 0, bytes <= OfflineAudioBudget.maximum - known else { throw LibbyError.invalidResponse }
                known += bytes
            }
        }
        return parts.allSatisfy { $0.expectedBytes != nil } ? known : nil
    }

    static func receive(_ player: LibbyResolvedPlayer, stage: LibbyDownloadStaging, fetch: @escaping LibbyPartFetch,
                        progress: @escaping Progress) async throws -> [LibbyAudioReceipt] {
        let parts = player.plan.parts
        _ = try expectedBytes(parts)
        guard let web = player.web, LibbyDownloadOrigin.player(web),
              parts.allSatisfy({ LibbyDownloadOrigin.media($0.url, player: web) }),
              Set(parts.map { $0.url.path }).count == parts.count else { throw LibbyTransferError.unsafeRepresentation }
        let work = stage.directory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
        try LibbyDownloadStaging.check(work)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: false,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        // A throwing task group drains both workers before this directory can go away.
        defer { try? stage.removeOwned(work) }
        var ordered = [LibbyAudioReceipt?](repeating: nil, count: parts.count)
        var used: [String: Int] = [:]
        var total: Int64 = 0
        try await withThrowingTaskGroup(of: Result.self) { group in
            var next = 0
            func submit(_ index: Int, to group: inout ThrowingTaskGroup<Result, Error>) {
                group.addTask {
                    try await receivePart(index: index, player: player, stage: stage, work: work, fetch: fetch, progress: progress)
                }
            }
            while next < min(2, parts.count) { submit(next, to: &group); next += 1 }
            while let result = try await group.next() {
                try Task.checkCancellation()
                let receipt = result.receipt
                if let other = used[receipt.digest] {
                    // Either copy could be the wrong part. Do not keep one
                    // solely because its transfer happened to finish first.
                    if let duplicate = ordered[other] { try stage.removeOwned(stage.part(other, kind: duplicate.kind)) }
                    if result.temporary == nil { try stage.removeOwned(stage.part(result.index, kind: receipt.kind)) }
                    throw LibbyTransferError.duplicate
                }
                used[receipt.digest] = result.index
                guard receipt.bytes <= OfflineAudioBudget.maximum - total else { throw LibbyTransferError.unsafeRepresentation }
                total += receipt.bytes
                if let temporary = result.temporary {
                    let destination = stage.part(result.index, kind: receipt.kind)
                    try LibbyDownloadStaging.check(destination)
                    try FileManager.default.moveItem(at: temporary, to: destination)
                }
                ordered[result.index] = receipt
                try await progress(.init(index: result.index, attempt: result.attempt, bytes: receipt.bytes, complete: true,
                                         reused: result.temporary == nil))
                if next < parts.count { submit(next, to: &group); next += 1 }
            }
        }
        return try ordered.map { guard let file = $0 else { throw LibbyTransferError.incomplete }; return file }
    }

    private static func receivePart(index: Int, player: LibbyResolvedPlayer, stage: LibbyDownloadStaging, work: URL,
                                    fetch: @escaping LibbyPartFetch, progress: @escaping Progress) async throws -> Result {
        let part = player.plan.parts[index]
        for kind in [LibbyAudioReceipt.Kind.mp3, .m4a, .aac] {
            let existing = stage.part(index, kind: kind)
            try LibbyDownloadStaging.check(existing)
            guard FileManager.default.fileExists(atPath: existing.path) else { continue }
            do {
                let file = try await LibbyAudioReceipt.inspect(existing, kind: kind, expectedBytes: part.expectedBytes,
                                                               duration: part.durationSeconds)
                return Result(index: index, attempt: 0, receipt: file, temporary: nil)
            } catch is CancellationError { throw CancellationError() }
            catch {
                try Task.checkCancellation()
                try stage.removeOwned(existing)
            }
        }
        for attempt in 1...3 {
            try Task.checkCancellation()
            try await progress(.init(index: index, attempt: attempt, bytes: 0, complete: false, reused: false))
            let raw = work.appending(path: UUID().uuidString + ".partial")
            let limit = min(try stage.availableBytes(), OfflineAudioBudget.maximum)
            guard (part.expectedBytes ?? 1) <= limit else { throw LibbyTransferError.insufficientSpace }
            do {
                try await fetch(part, player, raw, limit) { count in
                    Task { try? await progress(.init(index: index, attempt: attempt, bytes: count, complete: false, reused: false)) }
                }
                try Task.checkCancellation()
                try LibbyDownloadStaging.check(raw)
                let kind = try LibbyAudioReceipt.kind(of: raw)
                let named = raw.deletingPathExtension().appendingPathExtension(kind.rawValue)
                try FileManager.default.moveItem(at: raw, to: named)
                let receipt = try await LibbyAudioReceipt.inspect(named, kind: kind, expectedBytes: part.expectedBytes,
                                                                  duration: part.durationSeconds)
                return Result(index: index, attempt: attempt, receipt: receipt, temporary: named)
            } catch {
                try Task.checkCancellation()
                guard attempt < 3, LibbyMediaPolicy.retryable(error) else { throw error }
                try? FileManager.default.removeItem(at: raw)
                try await Task.sleep(for: .milliseconds(350 * attempt))
            }
        }
        throw LibbyTransferError.incomplete
    }
}
