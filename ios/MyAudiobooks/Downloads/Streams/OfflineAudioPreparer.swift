import AVFoundation
import Foundation

private final class OfflineAudioCancellation: @unchecked Sendable {
    private let lock = NSLock()
    private var stopped = false
    let external: @Sendable () -> Bool
    init(_ external: @escaping @Sendable () -> Bool) { self.external = external }
    func cancel() { lock.withLock { stopped = true } }
    var cancelled: Bool { lock.withLock { stopped } || external() }
}
private let offlineCancellation: @convention(c) (UnsafeMutableRawPointer?) -> Int32 = { pointer in
    guard let pointer else { return 1 }
    return Unmanaged<OfflineAudioCancellation>.fromOpaque(pointer).takeUnretainedValue().cancelled ? 1 : 0
}

enum OfflineAudioPreparer {
    enum PartMode: Sendable {
        case automatic, forceAAC, libbyMP3Copy

        var bridgeValue: Int32 {
            switch self {
            case .automatic: 0
            case .forceAAC: 1
            case .libbyMP3Copy: Int32(MA_OFFLINE_LIBBY_MP3_COPY)
            }
        }
    }
    static func prepare(input: URL, output: URL, vorbis: Bool, maximumBytes: Int64,
                        cancelled: @escaping @Sendable () -> Bool = { false }) async throws -> URL {
        guard input.isFileURL, output.isFileURL, input != output,
              input.standardizedFileURL.resolvingSymlinksInPath() == input.standardizedFileURL,
              output.standardizedFileURL.resolvingSymlinksInPath() == output.standardizedFileURL,
              (try input.resourceValues(forKeys: [.isRegularFileKey])).isRegularFile == true,
              !FileManager.default.fileExists(atPath: output.path), maximumBytes > 44 else { throw LibraryError.unsafePath }
        let work = OfflineAudioCancellation(cancelled)
        let task = Task.detached(priority: .utility) {
            let retained = Unmanaged.passRetained(work)
            defer { retained.release() }
            return input.path.withCString { inputPath in output.path.withCString { outputPath in
                MAPrepareOfflineAudio(inputPath, outputPath, vorbis ? 1 : 0, maximumBytes, offlineCancellation, retained.toOpaque())
            } }
        }
        let result = await withTaskCancellationHandler { await task.value } onCancel: { work.cancel() }
        guard !Task.isCancelled, !work.cancelled else { try? FileManager.default.removeItem(at: output); throw CancellationError() }
        guard result == 0 else { throw StreamFailure.preparation(result) }
        return output
    }

    static func prepareParts(inputs: [URL], output: URL, maximumBytes: Int64,
                             chapters: [ProtectedAudioChapter] = [], mode: PartMode = .automatic,
                             cancelled: @escaping @Sendable () -> Bool = { false }) async throws -> URL {
        guard !inputs.isEmpty, inputs.count <= 1000, output.isFileURL,
              output.standardizedFileURL == output.standardizedFileURL.resolvingSymlinksInPath(),
              !FileManager.default.fileExists(atPath: output.path) else { throw LibraryError.unsafePath }
        var previousEnd = 0.0
        guard chapters.count <= 10000 else { throw ProtectedAudioError.invalidInput }
        for chapter in chapters {
            let end = chapter.startSeconds + chapter.durationSeconds
            guard !chapter.title.isEmpty, chapter.title.utf8.count <= 10000, chapter.startSeconds.isFinite, chapter.durationSeconds.isFinite,
                  chapter.startSeconds >= previousEnd, chapter.durationSeconds > 0, end.isFinite, end <= 31_536_000 else { throw ProtectedAudioError.invalidInput }
            previousEnd = end
        }
        for input in inputs {
            guard input.isFileURL, input != output,
                  input.standardizedFileURL == input.standardizedFileURL.resolvingSymlinksInPath(),
                  (try input.resourceValues(forKeys: [.isRegularFileKey])).isRegularFile == true else { throw LibraryError.unsafePath }
        }
        let work = OfflineAudioCancellation(cancelled)
        let task = Task.detached(priority: .utility) {
            let retained = Unmanaged.passRetained(work)
            defer { retained.release() }
            let ownedPaths = inputs.map { strdup($0.path) }
            defer { ownedPaths.forEach { free($0) } }
            let paths: [UnsafePointer<CChar>?] = ownedPaths.map { pointer in
                guard let pointer else { return nil }
                return UnsafePointer(pointer)
            }
            let titles = chapters.map { strdup($0.title) }; defer { titles.forEach { free($0) } }
            let native = chapters.enumerated().map { index, chapter in MAOfflineChapter(title: UnsafePointer(titles[index]),
                startMilliseconds: Int64((chapter.startSeconds * 1000).rounded()), endMilliseconds: Int64(((chapter.startSeconds + chapter.durationSeconds) * 1000).rounded())) }
            return paths.withUnsafeBufferPointer { paths in output.path.withCString { destination in native.withUnsafeBufferPointer { native in
                MAPrepareOfflineAudioChapteredParts(paths.baseAddress, Int32(paths.count), destination, mode.bridgeValue, maximumBytes,
                    native.baseAddress, Int32(native.count), offlineCancellation, retained.toOpaque())
            } } }
        }
        let result = await withTaskCancellationHandler { await task.value } onCancel: { work.cancel() }
        guard !Task.isCancelled, !work.cancelled else { try? FileManager.default.removeItem(at: output); throw CancellationError() }
        guard result == 0 else { throw StreamFailure.preparation(result) }
        return output
    }

    static func isVorbis(_ input: URL) throws -> Bool {
        let handle = try FileHandle(forReadingFrom: input)
        defer { try? handle.close() }
        let header = try handle.read(upToCount: 128) ?? Data()
        return header.starts(with: Data("OggS".utf8)) && header.range(of: Data([1] + Array("vorbis".utf8))) != nil
    }

    /// Never changes/removes the caller's compressed original. The playable companion is compressed AAC in an M4B container.
    static func vorbisCompanion(input: URL, directory: URL) async throws -> URL {
        let root = directory.standardizedFileURL.resolvingSymlinksInPath()
        let canonical = input.standardizedFileURL.resolvingSymlinksInPath()
        guard canonical.deletingLastPathComponent() == root,
              (try input.resourceValues(forKeys: [.isSymbolicLinkKey])).isSymbolicLink != true else { throw LibraryError.unsafePath }
        guard try isVorbis(canonical) else { throw StreamFailure.unsupported }
        let capacity = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
        guard let budget = OfflineAudioBudget.outputCapacity(available: capacity, libraryCopy: false) else { throw StreamFailure.invalid("Free storage before preparing this Ogg audiobook.") }
        let output = root.appending(path: UUID().uuidString + ".m4b")
        return try await prepare(input: canonical, output: output, vorbis: true, maximumBytes: budget)
    }
}
