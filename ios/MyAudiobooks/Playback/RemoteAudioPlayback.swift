import AVFoundation
import Foundation

@MainActor protocol RemoteAudioAssetSource: AnyObject {
    var asset: AVURLAsset { get }
    var durationSeconds: Double { get }
    var identity: String { get }
    var isValid: Bool { get }
    func invalidate()
}
extension AuthenticatedRemoteAudioSource: RemoteAudioAssetSource {}
struct RemoteAudioTrack: Sendable { let title: String; let duration: Double }

/// Isolates AVPlayer's asynchronous callbacks from the user's most recent transport intent.
@MainActor protocol RemoteAudioOutput: AnyObject {
    var onChange: (() -> Void)? { get set }
    var onEnd: (() -> Void)? { get set }
    var onFailure: (() -> Void)? { get set }
    var position: Double { get }
    var playing: Bool { get }
    var waiting: Bool { get }
    var volume: Float { get set }
    func play(rate: Float)
    func pause()
    func seek(to position: Double, completion: @escaping @MainActor (Bool) -> Void)
    func stop()
}

@MainActor private final class AVRemoteAudioOutput: RemoteAudioOutput {
    var onChange: (() -> Void)?
    var onEnd: (() -> Void)?
    var onFailure: (() -> Void)?
    private let player = AVPlayer()
    private var clockObserver: Any?
    private var statusObserver: NSKeyValueObservation?
    private var controlObserver: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    var position: Double { player.currentTime().seconds }
    var playing: Bool { player.timeControlStatus == .playing && player.rate > 0 }
    var waiting: Bool { player.timeControlStatus == .waitingToPlayAtSpecifiedRate }
    var volume: Float { get { player.volume } set { player.volume = newValue } }

    init(asset: AVURLAsset) {
        let item = AVPlayerItem(asset: asset)
        item.audioTimePitchAlgorithm = .timeDomain
        player.automaticallyWaitsToMinimizeStalling = true
        player.replaceCurrentItem(with: item)
        statusObserver = item.observe(\.status, options: [.initial, .new]) { [weak self] item, _ in
            Task { @MainActor [weak self] in if item.status == .failed { self?.onFailure?() } }
        }
        controlObserver = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor [weak self] in self?.onChange?() }
        }
        clockObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.onChange?() }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.onEnd?() }
        }
    }

    func play(rate: Float) { player.playImmediately(atRate: rate) }
    func pause() { player.pause() }
    func seek(to position: Double, completion: @escaping @MainActor (Bool) -> Void) {
        player.currentItem?.cancelPendingSeeks()
        player.seek(to: CMTime(seconds: position, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) { finished in
            Task { @MainActor in completion(finished) }
        }
    }
    func stop() {
        player.pause()
        player.currentItem?.cancelPendingSeeks()
        if let clockObserver { player.removeTimeObserver(clockObserver) }
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        clockObserver = nil
        endObserver = nil
        statusObserver = nil
        controlObserver = nil
        player.replaceCurrentItem(with: nil)
    }
}

/// AVPlayer owns the source clock. Buffering, waiting and a requested seek are
/// never evidence of playback. Only the latest completed seek can resume audio.
@MainActor final class RemoteAudioPlayback {
    var onState: ((Double, Bool, Bool) -> Void)?
    var onEnded: (() -> Void)?
    var onFailure: (() -> Void)?
    private let output: any RemoteAudioOutput
    private let source: any RemoteAudioAssetSource
    private var seekID: UUID?
    private var target: Double = 0
    private var valid = true
    private var requestedRate: Float?
    private var confirmedOutput = false
    private var lastPlayingPosition: Double?
    var isSeeking: Bool { seekID != nil }
    var position: Double {
        guard !isSeeking else { return target }
        let value = output.position
        return value.isFinite ? max(0, value) : target
    }
    var isPlaying: Bool { valid && !isSeeking && requestedRate != nil && output.playing }
    var buffering: Bool { valid && (isSeeking || (requestedRate != nil && output.waiting)) }
    var volume: Float { get { output.volume } set { output.volume = min(1, max(0, newValue)) } }

    init(source: any RemoteAudioAssetSource, output: (any RemoteAudioOutput)? = nil) {
        self.source = source
        self.output = output ?? AVRemoteAudioOutput(asset: source.asset)
        self.output.onChange = { [weak self] in self?.emit() }
        self.output.onFailure = { [weak self] in
            guard let self, self.valid else { return }
            self.onFailure?()
        }
        self.output.onEnd = { [weak self] in
            guard let self, self.valid, self.source.isValid, self.requestedRate != nil,
                  self.confirmedOutput, !self.isSeeking else { return }
            self.requestedRate = nil
            self.onEnded?()
        }
    }

    private func emit() {
        guard valid else { return }
        guard source.isValid else { onFailure?(); return }
        let current = position
        if isPlaying {
            if let old = lastPlayingPosition, current > old { confirmedOutput = true }
            lastPlayingPosition = current
        } else { lastPlayingPosition = nil }
        onState?(current, isPlaying, buffering)
    }

    func play(rate: Float) {
        guard valid else { return }
        guard source.isValid else { onFailure?(); return }
        let rate = min(2, max(0.5, rate))
        requestedRate = rate
        if !isSeeking { output.play(rate: rate) }
    }

    func pause() {
        requestedRate = nil
        confirmedOutput = false
        output.pause()
        emit()
    }

    func setRate(_ rate: Float) {
        if requestedRate != nil { play(rate: rate) }
    }

    func seek(_ position: Double, autoplay: Bool, rate: Float, settled: @escaping @MainActor () -> Void = {}) {
        guard valid, position.isFinite else { return }
        let id = UUID()
        seekID = id
        target = max(0, position)
        requestedRate = autoplay ? min(2, max(0.5, rate)) : nil
        lastPlayingPosition = nil
        confirmedOutput = false
        output.pause()
        emit()
        guard valid, seekID == id else { return }
        output.seek(to: target) { [weak self] finished in
            guard let self, self.valid, self.seekID == id else { return }
            guard finished, self.source.isValid else { self.onFailure?(); return }
            self.seekID = nil
            self.emit()
            settled()
            // A newer seek, stop, play or pause can arrive while AVPlayer seeks.
            guard self.valid, !self.isSeeking, let rate = self.requestedRate,
                  self.target < self.source.durationSeconds else { return }
            self.output.play(rate: rate)
        }
    }

    func stop() {
        guard valid else { return }
        valid = false
        seekID = nil
        requestedRate = nil
        output.stop()
        source.invalidate()
    }
}
