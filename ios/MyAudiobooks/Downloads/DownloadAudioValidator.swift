import AVFoundation
import Foundation

enum DownloadAudioValidationMode: Sendable, Equatable {
    case fullDecode
    /// Only after every selected torrent piece has passed the native hash verifier.
    /// Hashing supplies byte integrity; these bounded reads establish playable media.
    case hashVerifiedTorrent
}

actor DownloadAudioValidator {
    static let shared = DownloadAudioValidator()
    func validate(_ url: URL, expectedBytes: Int64?, mode: DownloadAudioValidationMode = .fullDecode) async throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard values.isRegularFile == true, let count = values.fileSize, count > 0,
              count <= 16 * 1024 * 1024 * 1024, expectedBytes == nil || Int64(count) == expectedBytes else {
            throw DownloadFailure.invalid("A downloaded file had an unexpected size. Retry to request fresh links.")
        }
        do { return try validateNative(url, bytes: Int64(count), mode: mode) }
        catch is CancellationError { throw CancellationError() }
        catch {
            guard (try? OfflineAudioPreparer.isVorbis(url)) == true else { throw error }
            let playable = try await OfflineAudioPreparer.vorbisCompanion(input: url, directory: url.deletingLastPathComponent())
            defer { try? FileManager.default.removeItem(at: playable) }
            _ = try validateNative(playable, bytes: Int64(count), mode: mode)
            return Int64(count)
        }
    }
    private func validateNative(_ url: URL, bytes: Int64, mode: DownloadAudioValidationMode) throws -> Int64 {
        do {
            let file = try AVAudioFile(forReading: url)
            guard file.length > 0, file.processingFormat.sampleRate.isFinite, file.processingFormat.sampleRate > 0,
                  let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 16_384) else {
                throw DownloadAudioValidationError.unsupportedOrInvalidAudio
            }
            let duration = Double(file.length) / file.processingFormat.sampleRate
            guard duration.isFinite, duration > 0 else { throw DownloadAudioValidationError.unsupportedOrInvalidAudio }
            if mode == .hashVerifiedTorrent {
                // Bound work independently of audiobook duration. Include the tail;
                // opening a container or decoding its first packet alone isn't enough.
                let window = min(Int64(buffer.frameCapacity), file.length)
                let starts = Set([Int64(0), max(0, (file.length - window) / 2), file.length - window]).sorted()
                for start in starts {
                    try Task.checkCancellation()
                    file.framePosition = start
                    let before = file.framePosition
                    try file.read(into: buffer, frameCount: AVAudioFrameCount(min(window, file.length - before)))
                    guard buffer.frameLength > 0, file.framePosition > before,
                          file.framePosition <= file.length else { throw DownloadAudioValidationError.unsupportedOrInvalidAudio }
                }
            } else {
                var frames: Int64 = 0
                while file.framePosition < file.length {
                    try Task.checkCancellation()
                    let before = file.framePosition
                    let count = AVAudioFrameCount(min(Int64(buffer.frameCapacity), file.length - before))
                    try file.read(into: buffer, frameCount: count)
                    guard buffer.frameLength > 0, file.framePosition > before,
                          file.framePosition <= file.length else { throw DownloadAudioValidationError.unsupportedOrInvalidAudio }
                    frames += Int64(buffer.frameLength)
                }
                guard frames > 0 else { throw DownloadAudioValidationError.unsupportedOrInvalidAudio }
            }
            return bytes
        } catch is CancellationError { throw CancellationError() }
        catch let failure as DownloadFailure { throw failure }
        catch let failure as DownloadAudioValidationError { throw failure }
        catch { throw DownloadAudioValidationError.unsupportedOrInvalidAudio }
    }
}
