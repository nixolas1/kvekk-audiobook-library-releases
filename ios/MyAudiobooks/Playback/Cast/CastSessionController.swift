import Foundation
import GoogleCast
import Observation
import UIKit

@MainActor @Observable final class CastSessionController: NSObject, @preconcurrency GCKSessionManagerListener, @preconcurrency GCKRemoteMediaClientListener, @preconcurrency GCKRequestDelegate, CastPlaybackRouting {
    private(set) var active=false
    private(set) var errorMessage:String?
    var position:Double { client?.approximateStreamPosition() ?? handoff.point?.position ?? 0 }
    @ObservationIgnored private weak var player:PlaybackService?
    @ObservationIgnored private weak var library:LibraryStore?
    @ObservationIgnored private var client:GCKRemoteMediaClient?
    @ObservationIgnored private let server=CastHTTPServer()
    @ObservationIgnored private var handoff=CastPlaybackHandoff()
    @ObservationIgnored private var pendingLoad:GCKRequest?
    @ObservationIgnored private var pendingPlay: GCKRequest?
    @ObservationIgnored private var authorizedURL:URL?
    @ObservationIgnored private var loadGeneration=UUID()
    @ObservationIgnored private var work:Task<Void,Never>?
    @ObservationIgnored private var backgroundObserver: NSObjectProtocol?
    init(player:PlaybackService,library:LibraryStore) {
        self.player=player;self.library=library
        super.init()
        Self.configure()
        GCKCastContext.sharedInstance().sessionManager.add(self)
        player.castRouting=self
        backgroundObserver=NotificationCenter.default.addObserver(forName:UIApplication.didEnterBackgroundNotification,object:nil,queue:.main) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self,self.active else{return}
                self.client?.pause()
                self.errorMessage="Local casting paused in the background. Keep Kvekk open and reconnect to continue."
                self.disconnect()
                GCKCastContext.sharedInstance().sessionManager.endSessionAndStopCasting(true)
            }
        }
    }
    func clearError() { errorMessage=nil }
    static func configure() {
        guard !GCKCastContext.isSharedInstanceInitialized() else{return}
        let options=GCKCastOptions(discoveryCriteria:GCKDiscoveryCriteria(applicationID:kGCKDefaultMediaReceiverApplicationID))
        options.disableDiscoveryAutostart=false // Paired with first-tap discovery below; SDK documents that combination.
        options.startDiscoveryAfterFirstTapOnCastButton=true
        options.disableAnalyticsLogging=true
        GCKCastContext.setSharedInstanceWith(options)
    }
    func sessionManager(_ sessionManager:GCKSessionManager,didStart session:GCKSession) { start(sessionManager.currentCastSession) }
    func sessionManager(_ sessionManager:GCKSessionManager,didResume session:GCKSession) { start(sessionManager.currentCastSession) }
    func sessionManager(_ sessionManager:GCKSessionManager,didEnd session:GCKSession,withError error:Error?) { disconnect() }
    func sessionManager(_ sessionManager:GCKSessionManager,didFailToStart session:GCKSession,withError error:Error) { errorMessage="Couldn’t connect to the Cast device. Check Wi-Fi and Local Network access, then try again.";disconnect() }
    private func start(_ session:GCKCastSession?) {
        guard let session,let player,let id=player.currentBookID else{errorMessage="Open a downloaded book before casting.";return}
        guard (0.5...2).contains(player.effectiveRate) else {errorMessage="Choose a speed from 0.5× to 2× before casting.";return}
        let point=CastPlaybackPoint(bookID:id,track:player.currentTrackIndex,position:player.positionSeconds,playing:player.isPlaying)
        player.suspendLocalForCast() // Invalidates local completion callbacks before receiver output.
        client=session.remoteMediaClient;client?.add(self)
        active=true;_ = handoff.begin(point)
        seek(track:point.track,position:point.position,autoplay:point.playing)
    }
    func play() {
        guard let client else { player?.cancelPendingOutputPlayback(); return }
        pendingPlay?.delegate = nil
        pendingPlay = client.play()
        pendingPlay?.delegate = self
    }
    func pause() {
        pendingPlay?.delegate = nil
        pendingPlay = nil
        client?.pause()
    }
    func setRate(_ rate:Float){client?.setPlaybackRate(min(2,max(0.5,rate)))}
    func setVolume(_ volume:Float){client?.setStreamVolume(min(1,max(0,volume)))}
    func seek(track:Int,position:Double,autoplay:Bool) {
        guard active,let player,let library,let id=player.currentBookID,
              let book=library.books.first(where:{$0.id==id}),library.hasAudio(book),
              !book.tracks.contains(where:{ track in
                  let fields=track.portableData.flatMap{try? JSONDecoder().decode([String:JSONValue].self,from:$0)}
                  return fields?["offlinePackage"]?.bool==true
              }) else {errorMessage=CastMediaError.unsupported.localizedDescription;revokeSelection();client?.stop();return}
        let files=library.urls(for:book)
        guard files.indices.contains(track),!files[track].pathExtension.lowercased().hasPrefix("aax") else {
            player.cancelPendingOutputPlayback()
            errorMessage = CastMediaError.unsupported.localizedDescription
            return
        }
        pendingLoad?.delegate = nil
        pendingLoad = nil
        pendingPlay?.delegate = nil
        pendingPlay = nil
        let generation=UUID();loadGeneration=generation;work?.cancel();server.revoke()
        let point=CastPlaybackPoint(bookID:id,track:track,position:max(0,position),playing:autoplay)
        let token=handoff.begin(point)
        work=Task { @MainActor [weak self] in
            guard let self else{return}
            do {
                self.server.stop();try await self.server.start();try Task.checkCancellation()
                guard self.active,self.loadGeneration==generation,player.currentBookID==id,library.books.contains(where:{$0.id==id && library.hasAudio($0)}) else{throw CancellationError()}
                let media=try CastAuthorizedMedia(url:files[track]);let url=try self.server.authorize(media);self.authorizedURL=url
                let metadata=GCKMediaMetadata(metadataType:.musicTrack)
                metadata.setString(book.title,forKey:kGCKMetadataKeyTitle);metadata.setString(book.author,forKey:kGCKMetadataKeyArtist)
                let builder=GCKMediaInformationBuilder(contentURL:url);builder.contentType=media.mime;builder.streamType = .buffered;builder.streamDuration=book.tracks[track].duration;builder.metadata=metadata
                let request=GCKMediaLoadRequestDataBuilder();request.mediaInformation=builder.build();request.autoplay=NSNumber(value:autoplay);request.startTime=point.position;request.playbackRate=min(2,max(0.5,player.effectiveRate))
                self.pendingLoad = self.client?.loadMedia(with:request.build()); self.pendingLoad?.delegate = self
                if self.pendingLoad == nil { player.cancelPendingOutputPlayback() }
                _ = token // receiver status must match the newly authorized content URL.
                self.errorMessage=nil
            } catch is CancellationError {} catch {
                guard self.active, self.loadGeneration == generation else { return }
                player.cancelPendingOutputPlayback()
                self.errorMessage = error.localizedDescription
                self.server.stop()
            }
        }
    }
    func remoteMediaClient(_ client:GCKRemoteMediaClient,didUpdate mediaStatus:GCKMediaStatus?) {
        guard active,let player,let status=mediaStatus,let url=authorizedURL,
              status.mediaInformation?.contentID==url.absoluteString,let old=handoff.point,player.currentBookID==old.bookID else{return}
        let point=CastPlaybackPoint(bookID:old.bookID,track:old.track,position:status.streamPosition,playing:status.playerState == .playing)
        guard handoff.receive(point,generation:handoff.generation) else{return}
        player.receiveCastState(track:point.track,position:point.position,playing:point.playing,finished:status.playerState == .idle && status.idleReason == .finished)
    }
    func request(_ request:GCKRequest,didFailWithError error:GCKError) {
        if pendingPlay === request {
            pendingPlay = nil
            player?.cancelPendingOutputPlayback()
            errorMessage = "The receiver couldn’t resume playback. Try again or disconnect."
            return
        }
        guard active,pendingLoad === request else{return};pendingLoad=nil
        player?.cancelPendingOutputPlayback()
        errorMessage="The receiver couldn’t play this recording. Its audio format may be unsupported. Your phone’s audio and position were kept."
        server.revoke();authorizedURL=nil;client?.pause()
    }
    func requestDidComplete(_ request: GCKRequest) {
        if pendingLoad === request { pendingLoad = nil }
        if pendingPlay === request { pendingPlay = nil }
    }
    func request(_ request: GCKRequest, didAbortWith reason: GCKRequestAbortReason) {
        guard pendingPlay === request || pendingLoad === request else { return }
        requestDidComplete(request)
        player?.cancelPendingOutputPlayback()
    }
    func revokeSelection() {
        pendingLoad?.delegate = nil
        pendingLoad = nil
        work?.cancel()
        loadGeneration = UUID()
        server.revoke()
        authorizedURL = nil
        player?.cancelPendingOutputPlayback()
        pause()
    }
    func stop() { disconnect(restore:false); GCKCastContext.sharedInstance().sessionManager.endSessionAndStopCasting(true) }
    private func disconnect(restore:Bool=true) {
        pendingPlay?.delegate = nil
        pendingPlay = nil
        if active { player?.cancelPendingOutputPlayback() }
        work?.cancel();pendingLoad?.delegate=nil;pendingLoad=nil;loadGeneration=UUID();server.stop();authorizedURL=nil
        client?.remove(self);client=nil
        guard active else{return};active=false
        if let point=handoff.disconnect(), restore {player?.finishCastHandoff(track:point.track,position:point.position)}
    }
}
