import Foundation

/// Fixed local decoder outcome; never exposes framework diagnostics or source URLs.
enum DownloadAudioValidationError: Error, LocalizedError {
    case unsupportedOrInvalidAudio

    var errorDescription: String? {
        "This audio file could not be fully decoded. Existing library audio was kept. Try downloading the file again."
    }
}
