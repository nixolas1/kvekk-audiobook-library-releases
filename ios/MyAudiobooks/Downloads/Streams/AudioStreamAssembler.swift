import AVFoundation
import Foundation

enum AudioStreamAssembler {
    static let initializationLimit: Int64 = 4 * 1024 * 1024
    static let mediaLimit: Int64 = 128 * 1024 * 1024
    static let totalLimit: Int64 = 16 * 1024 * 1024 * 1024
    static func acceptsTransfer(role: StreamPartRole, completed: Int64, received: Int64, expected: Int64?) -> Bool {
        let cap = role == .initialization ? initializationLimit : mediaLimit
        guard completed >= 0, completed <= totalLimit, received >= 0, received <= cap,
              received <= totalLimit - completed else { return false }
        if let expected { return expected > 0 && expected <= cap && expected <= totalLimit - completed }
        return true
    }

    static func validatePart(_ url: URL, role: StreamPartRole) throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard values.isRegularFile == true, values.isSymbolicLink != true, let size = values.fileSize,
              size > 0, Int64(size) <= (role == .initialization ? initializationLimit : mediaLimit) else {
            throw DownloadFailure.invalid("A stream part exceeded its supported size or was not a regular file.")
        }
        let handle = try FileHandle(forReadingFrom: url); defer { try? handle.close() }
        var offset: UInt64 = 0, types: [String] = []
        while offset < UInt64(size) {
            try Task.checkCancellation()
            try handle.seek(toOffset: offset)
            guard let header = try handle.read(upToCount: 16), header.count >= 8 else { throw malformed }
            var length = UInt64(integer(header, 0, 4))
            let type = String(decoding: header[4..<8], as: UTF8.self)
            let minimum: UInt64
            if length == 1 { guard header.count == 16 else { throw malformed }; length = integer(header, 8, 8); minimum = 16 }
            else { minimum = 8 }
            // Unbounded boxes and unrelated containers are never interpreted as audio.
            guard length >= minimum, length <= UInt64(size) - offset, types.count < 50_000 else { throw malformed }
            types.append(type); offset += length
        }
        if role == .initialization {
            guard types.filter({ $0 == "ftyp" }).count == 1, types.filter({ $0 == "moov" }).count == 1,
                  !types.contains("moof"), !types.contains("mdat") else { throw malformed }
        } else {
            guard types.contains("moof"), types.contains("mdat"), !types.contains("moov"), !types.contains("ftyp") else { throw malformed }
        }
        return Int64(size)
    }

    static func assemble(_ parts: [(URL, StreamPartRole)], destination: URL) async throws -> Int64 {
        guard parts.count >= 2, parts.count <= 10_001, parts.first?.1 == .initialization,
              parts.dropFirst().allSatisfy({ $0.1 == .media }), !FileManager.default.fileExists(atPath: destination.path) else { throw malformed }
        var total: Int64 = 0
        for (file, role) in parts {
            let size = try validatePart(file, role: role)
            guard total <= totalLimit - size else { throw DownloadFailure.invalid("This stream is too large to save safely.") }
            total += size
        }
        if let capacity = try destination.deletingLastPathComponent().resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage {
            guard capacity > total * 2 + 64 * 1024 * 1024 else { throw DownloadFailure.invalid("Free storage before assembling this stream.") }
        }
        guard FileManager.default.createFile(atPath: destination.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]) else { throw malformed }
        var succeeded = false
        defer { if !succeeded { try? FileManager.default.removeItem(at: destination) } }
        let output = try FileHandle(forWritingTo: destination); defer { try? output.close() }
        for (file, _) in parts {
            let input = try FileHandle(forReadingFrom: file)
            do {
                while let bytes = try input.read(upToCount: 1024 * 1024), !bytes.isEmpty {
                    try Task.checkCancellation(); try output.write(contentsOf: bytes)
                }
                try input.close()
            } catch { try? input.close(); throw error }
        }
        try output.synchronize()
        // Container metadata is not sufficient: accept only a single AAC audio track,
        // then decode the entire assembled recording before it can reach the library.
        let asset = AVURLAsset(url: destination)
        let tracks = try await asset.load(.tracks)
        guard tracks.count == 1, tracks[0].mediaType == .audio else { throw malformed }
        let formats = try await tracks[0].load(.formatDescriptions)
        guard !formats.isEmpty, formats.allSatisfy({ CMFormatDescriptionGetMediaSubType($0) == kAudioFormatMPEG4AAC }) else {
            throw DownloadFailure.invalid("This stream is not supported AAC audio. Encrypted streams and other codecs cannot be saved.")
        }
        let bytes = try await DownloadAudioValidator.shared.validate(destination, expectedBytes: total)
        succeeded = true
        return bytes
    }
    private static var malformed: DownloadFailure { .invalid("This stream does not contain supported finite fMP4 audio.") }
    private static func integer(_ bytes: Data, _ offset: Int, _ count: Int) -> UInt64 {
        bytes[offset..<(offset + count)].reduce(0) { ($0 << 8) | UInt64($1) }
    }
}
