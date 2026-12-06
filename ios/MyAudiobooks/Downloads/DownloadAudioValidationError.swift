import Foundation

/// Fixed local decoder outcome; never exposes framework diagnostics or source URLs.
enum DownloadAudioValidationError: Error, LocalizedError {
    case unsupportedOrInvalidAudio

    var errorDescription: String? {
        "This audio file could not be fully decoded. Opus is supported; Ogg Vorbis is not supported yet. Existing library audio was kept."
    }
}
