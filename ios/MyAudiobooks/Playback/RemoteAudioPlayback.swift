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

/// AVPlayer owns the source clock; neither buffered bytes nor wall time imply listening.
@MainActor final class RemoteAudioPlayback {
    var onState: ((Double, Bool, Bool) -> Void)?
    var onEnded: (() -> Void)?
    var onFailure: (() -> Void)?
    private let player = AVPlayer()
    private var source: any RemoteAudioAssetSource
    private var clockObserver: Any?
    private var statusObserver: NSKeyValueObservation?
    private var controlObserver: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?
    private var seekID = UUID()
    private var seeking = false
    private var valid = true
    private var requestedPlay = false
    private var confirmedOutput = false
    private var lastPlayingPosition: Double?
    var position: Double { let value=player.currentTime().seconds;return value.isFinite ? max(0,value) : 0 }
    var isPlaying: Bool { valid && !seeking && player.timeControlStatus == .playing && player.rate > 0 }
    var buffering: Bool { valid && (seeking || player.timeControlStatus == .waitingToPlayAtSpecifiedRate) }
    var volume: Float { get { player.volume } set { player.volume=min(1,max(0,newValue)) } }
    init(source: any RemoteAudioAssetSource) {
        self.source=source
        let item=AVPlayerItem(asset:source.asset)
        item.audioTimePitchAlgorithm = .timeDomain
        player.automaticallyWaitsToMinimizeStalling=true
        player.replaceCurrentItem(with:item)
        statusObserver=item.observe(\.status,options:[.new]) { [weak self] item,_ in
            Task { @MainActor [weak self] in if item.status == .failed {self?.onFailure?()} }
        }
        controlObserver=player.observe(\.timeControlStatus,options:[.new]) { [weak self] _,_ in Task { @MainActor [weak self] in self?.emit() } }
        clockObserver=player.addPeriodicTimeObserver(forInterval:CMTime(seconds:0.5,preferredTimescale:600),queue:.main) { [weak self] _ in Task { @MainActor [weak self] in self?.emit() } }
        endObserver=NotificationCenter.default.addObserver(forName:.AVPlayerItemDidPlayToEndTime,object:item,queue:.main) { [weak self] _ in Task { @MainActor [weak self] in guard let self,self.valid,self.requestedPlay,self.confirmedOutput,!self.seeking else{return};self.requestedPlay=false;self.onEnded?() } }
    }
    private func emit() {
        guard valid else{return}
        guard source.isValid else{onFailure?();return}
        if isPlaying {if let old=lastPlayingPosition,position>old {confirmedOutput=true};lastPlayingPosition=position} else {lastPlayingPosition=nil}
        onState?(position,isPlaying,buffering)
    }
    func play(rate:Float) {guard valid,source.isValid else{return};requestedPlay=true;player.playImmediately(atRate:min(2,max(0.5,rate)))}
    func pause() {requestedPlay=false;player.pause();emit()}
    func setRate(_ rate:Float) {if isPlaying {player.rate=min(2,max(0.5,rate))}}
    func seek(_ position:Double,autoplay:Bool,rate:Float) {
        guard valid,position.isFinite else{return}
        seekID=UUID();let id=seekID;seeking=true;lastPlayingPosition=nil;requestedPlay=false;player.currentItem?.cancelPendingSeeks();emit()
        player.seek(to:CMTime(seconds:max(0,position),preferredTimescale:600),toleranceBefore:.zero,toleranceAfter:.zero) { [weak self] finished in
            Task { @MainActor [weak self] in
                guard let self,self.valid,self.seekID==id else{return};self.seeking=false
                if finished && autoplay && position < self.source.durationSeconds {self.play(rate:rate)} else if !autoplay {self.player.pause()}
                self.emit()
            }
        }
    }
    func stop() {
        valid=false;seekID=UUID();player.pause();player.currentItem?.cancelPendingSeeks();source.invalidate()
        if let clockObserver {player.removeTimeObserver(clockObserver)};clockObserver=nil
        if let endObserver {NotificationCenter.default.removeObserver(endObserver)};endObserver=nil
        statusObserver=nil;controlObserver=nil;player.replaceCurrentItem(with:nil)
    }
}
