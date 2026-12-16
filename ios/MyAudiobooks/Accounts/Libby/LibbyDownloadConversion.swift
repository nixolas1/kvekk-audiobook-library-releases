import AVFoundation
import Foundation

/// All fields are nonsecret and local. Audio access URLs and the browser's jar
/// live only in LibbyResolvedPlayer and cannot be restored after interruption.
struct LibbyPublication: Codable, Sendable {
    struct Chapter: Codable, Sendable {
        let title: String
        let start: Double
    }
    let jobID: UUID
    let revision: String
    let parts: [LibbyAudioReceipt]
    let chapters: [Chapter]
    var converted: LibbyAudioReceipt?

    init(stage: LibbyDownloadStaging, parts: [LibbyAudioReceipt], chapters: [ProtectedAudioChapter]) {
        jobID = stage.jobID
        revision = stage.revision
        self.parts = parts
        self.chapters = chapters.map { Chapter(title: $0.title, start: $0.startSeconds) }
    }

    func verify(_ stage: LibbyDownloadStaging, output: LibbyDownloadOutput, phase: LibbyDownloadJob.Phase) async throws {
        if output == .singleM4B && phase == .publish {
            guard let converted, converted.kind == .m4b else { throw LibbyTransferError.stagingLost }
            try await converted.verify(stage.book)
        } else {
            for (index, part) in parts.enumerated() {
                try Task.checkCancellation()
                let file = stage.part(index, kind: part.kind)
                do { try await part.verify(file) }
                catch LibbyTransferError.stagingLost {
                    // A valid-length altered file must not pass a subsequent
                    // partial-transfer retry by size and duration alone.
                    try stage.removeOwned(file)
                    throw LibbyTransferError.stagingLost
                }
            }
        }
    }

    func files(stage: LibbyDownloadStaging, output: LibbyDownloadOutput, title: String) throws -> [DownloadedAudioFile] {
        if output == .singleM4B {
            guard converted != nil else { throw LibbyTransferError.invalidOutput }
            return [DownloadedAudioFile(url: stage.book, title: title, filename: "book.m4b")]
        }
        return parts.enumerated().map { index, part in
            let url = stage.part(index, kind: part.kind)
            let label = parts.count == 1 ? title : "Part \(index + 1)"
            return DownloadedAudioFile(url: url, title: label, filename: String(format: "Part %04d.", index + 1) + part.kind.rawValue)
        }
    }
}

enum LibbyDownloadConversion {
    /// Keep the provider's chapter boundaries. When no TOC is supplied there
    /// is still one honest, navigable chapter per audio part.
    static func chapterTrack(_ publication: LibbyPublication) throws -> [ProtectedAudioChapter] {
        var offset = 0.0
        var fallback: [LibbyPublication.Chapter] = []
        for (index, part) in publication.parts.enumerated() {
            guard part.duration.isFinite, part.duration > 0 else { throw LibbyTransferError.invalidOutput }
            fallback.append(.init(title: "Part \(index + 1)", start: offset))
            offset += part.duration
        }
        guard offset.isFinite, offset > 0, offset <= 7 * 86_400 else { throw LibbyTransferError.invalidOutput }
        let source = publication.chapters.isEmpty ? fallback : publication.chapters
        let sorted = source.sorted { $0.start < $1.start }
        var boundaries: [(String, Double)] = []
        for chapter in sorted {
            guard chapter.start.isFinite, chapter.start >= 0, chapter.start < offset,
                  !chapter.title.isEmpty, !chapter.title.contains("\0"), chapter.title.utf8.count <= 10_000 else {
                throw LibbyTransferError.invalidOutput
            }
            let start = (chapter.start * 1_000).rounded() / 1_000
            if boundaries.last?.1 != start { boundaries.append((chapter.title, start)) }
        }
        return try boundaries.enumerated().map { index, chapter in
            let end = index + 1 < boundaries.count ? boundaries[index + 1].1 : offset
            var duration = end - chapter.1
            if chapter.1 + duration > end { duration = duration.nextDown }
            guard duration >= 0.0005 else { throw LibbyTransferError.invalidOutput }
            return ProtectedAudioChapter(title: chapter.0, startSeconds: chapter.1, durationSeconds: duration)
        }
    }

    static func convert(_ publication: LibbyPublication, stage: LibbyDownloadStaging,
                        preparingFallback: @escaping @Sendable () async throws -> Void = {},
                        checking: @escaping @Sendable () async throws -> Void) async throws -> LibbyAudioReceipt {
        try Task.checkCancellation()
        let chapters = try chapterTrack(publication)
        let copyMP3 = publication.parts.allSatisfy { $0.kind == .mp3 }
        if copyMP3 {
            do {
                return try await prepare(publication, stage: stage, chapters: chapters, mode: .libbyMP3Copy, checking: checking)
            } catch is CancellationError { throw CancellationError() }
            catch let error as LibbyError { throw error }
            catch let error as LibraryError { throw error }
            catch LibbyTransferError.insufficientSpace { throw LibbyTransferError.insufficientSpace }
            catch {
                // The muxer may accept a stream that this device's decoder or
                // chapter reader cannot open. Keep the original parts for AAC.
                try Task.checkCancellation()
                try await preparingFallback()
            }
        }
        return try await prepare(publication, stage: stage, chapters: chapters,
                                 mode: copyMP3 ? .forceAAC : .automatic, checking: checking)
    }

    private static func prepare(_ publication: LibbyPublication, stage: LibbyDownloadStaging,
                                chapters: [ProtectedAudioChapter], mode: OfflineAudioPreparer.PartMode,
                                checking: @escaping @Sendable () async throws -> Void) async throws -> LibbyAudioReceipt {
        let budget = min(OfflineAudioBudget.maximum, try stage.availableBytes() / 2)
        guard budget > 44 else { throw LibbyTransferError.insufficientSpace }
        let inputs = publication.parts.enumerated().map { stage.part($0.offset, kind: $0.element.kind) }
        let temporary = stage.directory.appending(path: UUID().uuidString + ".m4b")
        defer { try? stage.removeOwned(temporary) }
        try Task.checkCancellation()
        // The bridge returns only after its native worker has exited. Keep all
        // inputs until the selected representation passes a complete decode.
        _ = try await OfflineAudioPreparer.prepareParts(inputs: inputs, output: temporary,
                                                       maximumBytes: budget, chapters: chapters, mode: mode)
        try Task.checkCancellation()
        try await checking()
        let duration = publication.parts.reduce(0) { $0 + $1.duration }
        let receipt = try await LibbyAudioReceipt.inspect(temporary, kind: .m4b, expectedBytes: nil, duration: duration)
        let audio = try AVAudioFile(forReading: temporary)
        guard let sample = AVAudioPCMBuffer(pcmFormat: audio.processingFormat, frameCapacity: 4_096) else {
            throw LibbyTransferError.invalidOutput
        }
        // A sequential decode alone does not establish that saved-position
        // playback can seek back into an MP3-in-MP4 recording.
        for offset in [audio.length / 2, max(0, audio.length - 8_192), 0] {
            try Task.checkCancellation()
            audio.framePosition = offset
            try audio.read(into: sample)
            guard sample.frameLength > 0, audio.framePosition > offset else { throw LibbyTransferError.invalidOutput }
        }
        let asset = AVURLAsset(url: temporary)
        guard let locale = try await asset.load(.availableChapterLocales).first else { throw LibbyTransferError.invalidOutput }
        let loaded = try await asset.loadChapterMetadataGroups(withTitleLocale: locale, containingItemsWithCommonKeys: [])
        guard loaded.count == chapters.count, zip(loaded, chapters).allSatisfy({ group, chapter in
            abs(group.timeRange.start.seconds - chapter.startSeconds) < 0.1
        }) else { throw LibbyTransferError.invalidOutput }
        try Task.checkCancellation()
        try stage.removeOwned(stage.book)
        try FileManager.default.moveItem(at: temporary, to: stage.book)
        return receipt
    }
}
