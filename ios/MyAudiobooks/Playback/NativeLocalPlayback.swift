import AVFoundation
import Foundation

/// Neutral local renderer. The service owns session policy, listening state, and external identity.
@MainActor final class NativeLocalPlayback {
    enum Failure: LocalizedError {
        case localFileRequired, emptyAudio, preparationFailed, playbackFailed, stopped, atEnd, decodeFailed
        var errorDescription: String? {
            switch self {
            case .localFileRequired: return "Choose an audio file saved on this device."
            case .emptyAudio: return "This audio file has no playable duration."
            case .preparationFailed: return "The audio file could not be prepared for playback."
            case .playbackFailed: return "Playback could not start."
            case .stopped: return "This playback selection has been stopped."
            case .atEnd: return "Choose a position before the end of the audio."
            case .decodeFailed: return "The audio could not be decoded."
            }
        }
    }

    var onEnded: ((Int) -> Void)?
    var onFailure: ((Int, Error) -> Void)?
    let generation: Int
    private let audio: AVAudioPlayer
    private var delegate: NativeLocalPlaybackDelegate?
    private var callbackEpoch = 0
    private var invalidated = false
    private var atEnd = false
    private var stoppedPosition: Double?
    var durationSeconds: Double { audio.duration }
    var positionSeconds: Double {
        if let stoppedPosition { return stoppedPosition }
        return atEnd ? durationSeconds : min(durationSeconds, max(0, audio.currentTime))
    }
    var isPlaying: Bool { !invalidated && audio.isPlaying }
    var gain: Float {
        get { audio.volume }
        set { if newValue.isFinite { audio.volume = min(1, max(0, newValue)) } }
    }

    init(url: URL, generation: Int) throws {
        guard url.isFileURL else { throw Failure.localFileRequired }
        let candidate = try AVAudioPlayer(contentsOf: url)
        guard candidate.duration.isFinite, candidate.duration > 0 else { throw Failure.emptyAudio }
        candidate.enableRate = false
        candidate.numberOfLoops = 0
        guard candidate.prepareToPlay() else { throw Failure.preparationFailed }
        self.audio = candidate
        self.generation = generation
    }

    func play() throws {
        guard !invalidated else { throw Failure.stopped }
        guard !atEnd, positionSeconds < durationSeconds else { throw Failure.atEnd }
        guard !audio.isPlaying else { return }
        armCallbacks()
        guard audio.play() else { disarmCallbacks(); throw Failure.playbackFailed }
    }

    func pause() {
        guard !invalidated else { return }
        audio.pause()
        disarmCallbacks()
    }

    func seek(to seconds: Double) {
        guard !invalidated else { return }
        let resume = audio.isPlaying
        audio.pause()
        disarmCallbacks()
        let target = seconds.isFinite ? min(durationSeconds, max(0, seconds)) : 0
        atEnd = target >= durationSeconds
        audio.currentTime = target
        guard resume, !atEnd else { return }
        do { try play() }
        catch { onFailure?(generation, error) }
    }

    /// Permanently retire this selection, including already-enqueued delegate deliveries.
    func stop() {
        guard !invalidated else { return }
        stoppedPosition = positionSeconds
        invalidated = true
        disarmCallbacks()
        audio.stop()
    }

    private func armCallbacks() {
        callbackEpoch += 1
        let epoch = callbackEpoch
        let proxy = NativeLocalPlaybackDelegate(ended: { [weak self] succeeded in
            Task { @MainActor [weak self] in self?.finished(succeeded: succeeded, epoch: epoch) }
        }, failed: { [weak self] error in
            Task { @MainActor [weak self] in self?.failed(error, epoch: epoch) }
        })
        delegate = proxy
        audio.delegate = proxy
    }
    private func disarmCallbacks() {
        callbackEpoch += 1
        audio.delegate = nil
        delegate = nil
    }
    private func finished(succeeded: Bool, epoch: Int) {
        guard !invalidated, callbackEpoch == epoch else { return }
        disarmCallbacks()
        if succeeded { atEnd = true; onEnded?(generation) }
        else { onFailure?(generation, Failure.decodeFailed) }
    }
    private func failed(_ error: Error?, epoch: Int) {
        guard !invalidated, callbackEpoch == epoch else { return }
        audio.pause()
        disarmCallbacks()
        onFailure?(generation, error ?? Failure.decodeFailed)
    }
}

/// Delegate methods may arrive outside the main actor. Only immutable Sendable callbacks cross it.
private final class NativeLocalPlaybackDelegate: NSObject, AVAudioPlayerDelegate {
    let ended: @Sendable (Bool) -> Void
    let failed: @Sendable (Error?) -> Void
    init(ended: @escaping @Sendable (Bool) -> Void, failed: @escaping @Sendable (Error?) -> Void) {
        self.ended = ended
        self.failed = failed
    }
    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) { ended(flag) }
    func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) { failed(error) }
}
