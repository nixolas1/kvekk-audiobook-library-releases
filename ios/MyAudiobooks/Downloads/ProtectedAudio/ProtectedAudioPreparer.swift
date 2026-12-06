import AVFoundation
import Foundation

private final class ProtectedAudioWork: @unchecked Sendable {
    private let lock = NSLock()
    private var stopped = false
    let progress: @Sendable (Double) -> Void
    init(progress: @escaping @Sendable (Double) -> Void) { self.progress = progress }
    func cancel() { lock.withLock { stopped = true } }
    var isCancelled: Bool { lock.withLock { stopped } }
}
private let protectedCancellation: MACancelAudio = { opaque in
    guard let opaque else { return 1 }
    return Unmanaged<ProtectedAudioWork>.fromOpaque(opaque).takeUnretainedValue().isCancelled ? 1 : 0
}
private let protectedProgress: MAAudioProgress = { opaque, fraction in
    guard let opaque, fraction.isFinite else { return }
    let work = Unmanaged<ProtectedAudioWork>.fromOpaque(opaque).takeUnretainedValue()
    if !work.isCancelled { work.progress(min(1, max(0, fraction))) }
}

actor ProtectedAudioPreparer: ProtectedAudioPreparing {
    let directory: URL
    let inputRoot: URL
    init(directory: URL, inputRoot: URL? = nil) {
        self.directory = directory.standardizedFileURL.resolvingSymlinksInPath()
        self.inputRoot = (inputRoot ?? directory).standardizedFileURL.resolvingSymlinksInPath()
    }

    func prepare(input: URL, preparation: ProtectedAudioPreparation, chapters: [ProtectedAudioChapter],
                 expectedBytes: Int64?, progress: @escaping @Sendable (Double) -> Void) async throws -> PreparedProtectedAudio {
        try preparation.validate()
        // Normalize system aliases such as /var -> /private/var, then require the
        // caller-owned staging root. A leaf symlink never grants input authority.
        let canonicalInput = input.standardizedFileURL.resolvingSymlinksInPath()
        guard input.isFileURL, canonicalInput.deletingLastPathComponent().pathComponents == inputRoot.pathComponents,
              (try input.resourceValues(forKeys: [.isSymbolicLinkKey])).isSymbolicLink != true,
              chapters.count <= 10000 else { throw ProtectedAudioError.invalidInput }
        let attributes = try canonicalInput.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard attributes.isRegularFile == true, let count = attributes.fileSize, count > 0,
              count <= 16 * 1024 * 1024 * 1024, expectedBytes == nil || expectedBytes == Int64(count) else { throw ProtectedAudioError.invalidInput }
        var previousEnd = 0.0
        for chapter in chapters {
            let end = chapter.startSeconds + chapter.durationSeconds
            guard !chapter.title.isEmpty, chapter.title.utf8.count <= 10000, chapter.startSeconds.isFinite,
                  chapter.durationSeconds.isFinite, chapter.startSeconds >= previousEnd - 0.01,
                  chapter.durationSeconds > 0, end.isFinite, end <= 60 * 60 * 24 * 365 else { throw ProtectedAudioError.invalidInput }
            previousEnd = end
        }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        let output = directory.appending(path: UUID().uuidString + ".m4b")
        guard !FileManager.default.fileExists(atPath: output.path) else { throw ProtectedAudioError.invalidInput }
        var keepOutput = false
        defer { if !keepOutput { try? FileManager.default.removeItem(at: output) } }
        let work = ProtectedAudioWork(progress: progress)
        let retained = Unmanaged.passRetained(work)
        defer { retained.release() }
        let titles = chapters.map { strdup($0.title) }
        defer { titles.forEach { free($0) } }
        let nativeChapters = chapters.enumerated().map { index, chapter in
            MAAudioChapter(title: UnsafePointer(titles[index]), startMilliseconds: Int64((chapter.startSeconds * 1000).rounded()),
                           endMilliseconds: Int64(((chapter.startSeconds + chapter.durationSeconds) * 1000).rounded()))
        }
        var duration = 0.0
        let result: Int32 = await withTaskCancellationHandler {
            if Task.isCancelled { work.cancel() }
            return canonicalInput.path.withCString { inputPath in output.path.withCString { outputPath in
                nativeChapters.withUnsafeBufferPointer { chaptersBuffer in
                    let call: (Data, Data, Int32) -> Int32 = { key, iv, format in
                        key.withUnsafeBytes { keyBytes in iv.withUnsafeBytes { ivBytes in
                            MAPrepareProtectedAudio(inputPath, outputPath, format,
                                keyBytes.bindMemory(to: UInt8.self).baseAddress, Int32(key.count),
                                ivBytes.bindMemory(to: UInt8.self).baseAddress, Int32(iv.count),
                                chaptersBuffer.baseAddress, Int32(nativeChapters.count), protectedCancellation, protectedProgress,
                                retained.toOpaque(), &duration)
                        } }
                    }
                    switch preparation {
                    case .aax(let activation): return call(activation, Data(), 1)
                    case .aaxc(let key, let iv): return call(key, iv, 2)
                    }
                }
            } }
        } onCancel: { work.cancel() }
        try Task.checkCancellation()
        guard result == 0 else {
            switch result {
            case -10001: throw CancellationError()
            case -10002: throw ProtectedAudioError.invalidCredential
            case -10005: throw ProtectedAudioError.unsupported
            default: throw ProtectedAudioError.failed
            }
        }
        guard duration.isFinite, duration > 0 else { throw ProtectedAudioError.invalidInput }
        // Native decode independently verifies the actual output accepted by the playback stack.
        let bytes = try await DownloadAudioValidator.shared.validate(output, expectedBytes: nil)
        let audio = try AVAudioFile(forReading: output)
        let measuredDuration = Double(audio.length) / audio.processingFormat.sampleRate
        guard measuredDuration.isFinite, measuredDuration > 0,
              abs(measuredDuration - duration) <= max(0.25, duration * 0.01) else { throw ProtectedAudioError.invalidInput }
        try Task.checkCancellation()
        keepOutput = true
        return PreparedProtectedAudio(url: output, inputBytes: Int64(count), outputBytes: bytes, duration: measuredDuration)
    }
}
