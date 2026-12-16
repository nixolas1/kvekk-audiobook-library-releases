import AVFoundation
import MediaPlayer
import Observation
import UIKit

/// Plays imported audio files and resolved provider streams through separate renderers.
@MainActor @Observable
final class PlaybackService {
    @ObservationIgnored weak var castRouting: (any CastPlaybackRouting)?
    var isCasting: Bool { castRouting?.active == true }
    var onConfirmedListening: ((String, Int, Double, Double) -> Void)?
    @ObservationIgnored private(set) var lastConfirmedStartPosition: Double?
    @ObservationIgnored private(set) var lastConfirmedStartedAt: Date?
    var onPlaybackPositionIntent: ((String, Int, Double, Bool?) -> Void)?
    @ObservationIgnored private var castConfirmedOutput = false
    @ObservationIgnored private var castNeedsLocalRestore = false
    private enum RemoteIntent { case paused, activating, playing }
    private var remoteIntent = RemoteIntent.paused
    var playbackRequested: Bool { isPlaying || remoteIntent != .paused || pendingOutputPlay != nil }
    @ObservationIgnored private let makeRemotePlayback: @MainActor (any RemoteAudioAssetSource) -> RemoteAudioPlayback
    @ObservationIgnored private var remotePendingOrigin: PlaybackLocation?
    @ObservationIgnored private(set) var manualIntentGeneration = UUID()
    private var remoteAudio: RemoteAudioPlayback?
    @ObservationIgnored private var remoteResolver: (@MainActor (Int) async throws -> any RemoteAudioAssetSource)?
    @ObservationIgnored private var remoteLoadTask: Task<Void, Never>?
    private(set) var streamingBuffering = false
    var isProviderStreaming: Bool { remoteAudio != nil }

    /// Reserve the newest manual request before an asynchronous progress lookup.
    @discardableResult
    func beginManualPlayRequest() -> UUID {
        manualIntentGeneration = UUID()
        return manualIntentGeneration
    }

    func matchesLocalAudio(bookID: String, files: [URL]) -> Bool {
        !files.isEmpty && currentBookID == bookID && remoteAudio == nil && urls == files
    }

    let listeningActivity: ListeningActivityStore
    @ObservationIgnored private var activityClock = ListeningActivityClock()
    private(set) var isPlaying = false
    @ObservationIgnored private var sourcePositionSeconds: Double = 0
    /// Service logic always reads the live source position; hidden UI does not observe its updates.
    private(set) var positionSeconds: Double {
        get { access(keyPath: \.positionSeconds); return sourcePositionSeconds }
        set {
            if sceneActive { withMutation(keyPath: \.positionSeconds) { sourcePositionSeconds = newValue } }
            else { sourcePositionSeconds = newValue }
        }
    }
    private(set) var durationSeconds: Double = 0
    private(set) var title = ""
    private var author = ""
    @ObservationIgnored private var artwork: MPMediaItemArtwork?
    private struct ArtworkMetadataKey: Equatable { let bookID: String; let author: String; let cover: String?; let localCoverID: String? }
    @ObservationIgnored private var artworkMetadataKey: ArtworkMetadataKey?
    @ObservationIgnored private var artworkTask: Task<Void, Never>?
    @ObservationIgnored private var entranceState = PlayerEntranceState()
    private(set) var errorMessage: String?
    private(set) var rate: Float = 1
    private(set) var pitchSemitones: Float = 0
    private(set) var eqGains: [Float] = [0, 0, 0, 0, 0]
    private(set) var eqEnabled = false
    private(set) var balance: Float = 0
    private var localLoudnessRoute = false
    var loudnessAvailable: Bool { localLoudnessRoute && !isProviderStreaming && !isCasting }
    var effectiveLoudnessLevel: Int { loudnessAvailable ? preferences.loudnessLevel : 0 }
    private(set) var outputName = "Current output"
    private(set) var eqHeadroom: Float = 1
    private(set) var nighttimeBlackActive = false
    private(set) var sleepExpired = false
    private(set) var canSnooze = false
    private(set) var sleepRemainingSeconds: Int?
    private(set) var sleepTarget: PlaybackSleepTarget?
    private(set) var chargingSleepActive = false
    private(set) var sleepStart: PlaybackLocation?
    private(set) var currentBookID: String?
    private(set) var currentTrackIndex = 0
    private(set) var chapters: [PlaybackChapter] = [] {
        didSet {
            chapterTitles = ChapterNumbering.readableTitles(chapters.map(\.title))
            sleepClock = SleepChapterClock(bookID: currentBookID, chapters: chapters, durations: trackDurations)
        }
    }
    private(set) var chapterTitles: [String] = []
    private(set) var chapterLoading = false
    private(set) var trackDurations: [Double] = []
    private(set) var preferences: PlaybackPreferences
    var onCheckpoint: ((String, Int, Double) -> Void)?
    /// Only the active final file's natural playback completion finishes a book.
    var onCompleted: ((String) -> Void)?
    private(set) var completedBookID: String?
    private(set) var presentedPlayerCount = 0
    func playerPresentationChanged(_ presented: Bool) { presentedPlayerCount = max(0, presentedPlayerCount + (presented ? 1 : -1)) }
    func consumeCompletedBook() -> String? { let id = completedBookID; completedBookID = nil; return id }
    var onPlaybackStarted: ((String) -> Void)?
    var onHistoryEvent: ((PlaybackHistoryEvent) -> Void)?

    /// Created only when an effective sound setting needs signal processing.
    @MainActor private final class DSPGraph {
        let engine = AVAudioEngine()
        let player = AVAudioPlayerNode()
        let timePitch = AVAudioUnitTimePitch()
        let equalizer = AVAudioUnitEQ(numberOfBands: 5)
        let balance = makeAttenuationBalanceNode()
        init(file: AVAudioFile) {
            engine.attach(player); engine.attach(timePitch); engine.attach(equalizer); engine.attach(balance)
            for (index, band) in equalizer.bands.enumerated() {
                band.filterType = index == 0 ? .lowShelf : index == 4 ? .highShelf : .parametric
                band.frequency = EqualizerResponse.frequencies[index]
                band.bandwidth = 1.388484
            }
            engine.connect(player, to: timePitch, format: file.processingFormat)
            engine.connect(timePitch, to: equalizer, format: file.processingFormat)
            engine.connect(equalizer, to: balance, format: file.processingFormat)
            let stereo = AVAudioFormat(standardFormatWithSampleRate: file.processingFormat.sampleRate, channels: 2)!
            engine.connect(balance, to: engine.mainMixerNode, format: stereo)
            engine.prepare()
        }
    }
    private enum PreparedPlayback {
        case native(NativeLocalPlayback)
        case dsp(DSPGraph)
    }
    @ObservationIgnored private var dsp: DSPGraph?
    @ObservationIgnored private var native: NativeLocalPlayback?
    var usesNativePlayback: Bool { native != nil }
    var hasDSPGraph: Bool { dsp != nil }
    var nativePlaybackEligible: Bool {
        effectiveRate == 1 && effectivePitchSemitones == 0 && balance == 0 && effectiveLoudnessLevel == 0 &&
            (!eqEnabled || (eqGains.allSatisfy { $0 == 0 } && eqHeadroom == 1))
    }
    @ObservationIgnored private var urls: [URL] = []
    @ObservationIgnored private var file: AVAudioFile?
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var anchorPosition: Double = 0
    @ObservationIgnored private var anchorTime: TimeInterval = 0
    @ObservationIgnored private var scheduledPosition: Double = 0
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var sleepClock = SleepChapterClock()
    @ObservationIgnored private var powerMonitor: SleepPowerMonitor?
    @ObservationIgnored private let externalPower: (() -> Bool)?
    @ObservationIgnored private var snoozeConfirmation: AVAudioPlayer?
    @ObservationIgnored private var sleepExpiredAt: TimeInterval?
    @ObservationIgnored private var lastSleepNight: String?
    @ObservationIgnored private var sceneActive = true
    @ObservationIgnored private let sleepMotion = SleepMotionMonitor()
    @ObservationIgnored private let preferenceStore: PlaybackPreferenceStore
    @ObservationIgnored private let pauseStore: ResumePauseStore
    @ObservationIgnored private let outputEQStore: OutputEqualizerStore
    @ObservationIgnored private var outputKey: String?
    @ObservationIgnored private let outputPorts: () -> [AVAudioSession.Port]
    @ObservationIgnored private var remoteSeekingForward: Bool?
    @ObservationIgnored private let outputRoute: () -> (key: String, name: String)?
    @ObservationIgnored private let continuousOrigin = ContinuousClock().now
    @ObservationIgnored private let monotonicClock: (() -> TimeInterval)?
    @ObservationIgnored private let wallClock: () -> Date
    @ObservationIgnored private var chapterTask: Task<Void, Never>?
    @ObservationIgnored private var selectionID = UUID()
    @ObservationIgnored private var pausedAt: TimeInterval?
    @ObservationIgnored private var suppressResumeRewind = false
    @ObservationIgnored private var pendingOutputRewind: PlaybackLocation?
    private struct OutputPlay {
        let before: PlaybackLocation
        let snoozedTarget: PlaybackSleepTarget?
    }
    private var pendingOutputPlay: OutputPlay?
    @ObservationIgnored private var checkpointAt: TimeInterval?
    @ObservationIgnored private var sleepFadeGain: Float = 1
    @ObservationIgnored private var confirmationDuckGain: Float = 1
    @ObservationIgnored private var confirmationTask: Task<Void, Never>?
    @ObservationIgnored private(set) var maintenanceDelay: TimeInterval?
    private var targetGain: Float { sleepFadeGain * confirmationDuckGain }
    var outputGain: Float { native?.gain ?? dsp?.engine.mainMixerNode.outputVolume ?? targetGain }
    var isSnoozeConfirmationPlaying: Bool { snoozeConfirmation?.isPlaying ?? false }
    @ObservationIgnored private var observers: [NSObjectProtocol] = []
    @ObservationIgnored private var remoteTargets: [(MPRemoteCommand, Any)] = []
    @ObservationIgnored private var resumeAfterInterruption = false
    @ObservationIgnored private let audioSession = AudioSessionCoordinator()

    init(defaults: UserDefaults = .standard, monotonicClock: (() -> TimeInterval)? = nil,
         wallClock: @escaping () -> Date = Date.init,
         externalPower: (() -> Bool)? = nil,
         makeRemotePlayback: @escaping @MainActor (any RemoteAudioAssetSource) -> RemoteAudioPlayback = { RemoteAudioPlayback(source: $0) },
         outputRoute: @escaping () -> (key: String, name: String)? = OutputEqualizerStore.currentRoute,
         outputPorts: @escaping () -> [AVAudioSession.Port] = { AVAudioSession.sharedInstance().currentRoute.outputs.map(\.portType) }) {
        self.listeningActivity = ListeningActivityStore(defaults: defaults, now: wallClock())
        self.monotonicClock = monotonicClock
        self.wallClock = wallClock
        self.externalPower = externalPower
        self.makeRemotePlayback = makeRemotePlayback
        self.outputRoute = outputRoute
        self.outputPorts = outputPorts
        preferenceStore = PlaybackPreferenceStore(defaults: defaults)
        pauseStore = ResumePauseStore(defaults: defaults)
        outputEQStore = OutputEqualizerStore(defaults: defaults)
        preferences = preferenceStore.load()
        applyPreferences(preferences)
        sleepMotion.onSnooze = { [weak self] in self?.snoozeSleep() }
        installNotifications()
        installRemoteCommands()
        refreshMaintenanceTimer()
    }

    deinit {
        timer?.invalidate()
        confirmationTask?.cancel()
        chapterTask?.cancel()
        artworkTask?.cancel()
        remoteLoadTask?.cancel()
        for observer in observers { NotificationCenter.default.removeObserver(observer) }
        for (command, target) in remoteTargets { command.removeTarget(target) }
    }

    func load(bookID: String, title: String, urls: [URL], trackIndex: Int = 0,
              positionSeconds: Double = 0, trackTitles: [String] = []) throws {
        manualIntentGeneration = UUID()
        guard !urls.isEmpty, urls.allSatisfy(\.isFileURL) else {
            throw PlaybackError.localFilesRequired
        }
        let index = min(max(0, trackIndex), urls.count - 1)
        // Open before replacing the previous book so a failed selection preserves it.
        let nextFile = try AVAudioFile(forReading: urls[index])
        try validate(nextFile)
        let durations = try urls.map { url -> Double in
            let audio = try AVAudioFile(forReading: url)
            try validate(audio)
            return Double(audio.length) / audio.processingFormat.sampleRate
        }
        let prepared = try preparePlayback(nextFile)
        pause()
        if currentBookID != bookID {
            if sleepTarget != nil { cancelSleep(suppressAutomatic: false) }
            lastSleepNight = nil
        }
        chapterTask?.cancel()
        selectionID = UUID()
        let loadID = selectionID
        pausedAt = nil
        suppressResumeRewind = false
        self.urls = urls
        trackDurations = durations
        clearRemotePlayback()
        castRouting?.revokeSelection()
        castConfirmedOutput = false
        castNeedsLocalRestore = false
        currentBookID = bookID
        self.title = title
        author = ""
        artworkMetadataKey = nil
        artwork = nil
        artworkTask?.cancel()
        currentTrackIndex = index
        errorMessage = nil
        configure(nextFile, position: positionSeconds, prepared: prepared)
        // Preserve a matching cold-restore pause, but a different deliberate
        // selection must not leave an older book/track's rewind armed.
        if let saved = pauseStore.load(),
           saved.bookID != bookID || saved.track != index || abs(saved.positionSeconds - self.positionSeconds) > 0.25 {
            pauseStore.clear()
        }
        chapters = urls.enumerated().flatMap { index, url in
            let fallback = trackTitles.indices.contains(index) ? trackTitles[index] : url.deletingPathExtension().lastPathComponent
            return PlaybackTimeline.chapters(track: index, filename: fallback,
                                      duration: durations[index], raw: [])
        }
        chapterLoading = true
        chapterTask = Task { [weak self] in
            var loaded: [PlaybackChapter] = []
            for (index, url) in urls.enumerated() {
                guard !Task.isCancelled else { return }
                let fallback = trackTitles.indices.contains(index) ? trackTitles[index] : url.deletingPathExtension().lastPathComponent
                loaded += await ChapterLoader.load(url: url, track: index, duration: durations[index], fallbackTitle: fallback)
            }
            guard !Task.isCancelled, let self, self.selectionID == loadID else { return }
            self.chapters = loaded
            self.chapterLoading = false
            self.publishNowPlaying()
        }
        checkpoint()
        if isCasting { castRouting?.seek(track: currentTrackIndex, position: self.positionSeconds, autoplay: false) }
    }

    func setHideNowPlayingMetadata(_ value: Bool) {
        preferences.hideNowPlayingMetadata = value
        preferenceStore.save(preferences)
    }

    #if DEBUG
    /// Explicit isolated QA presentation only: never configures or pretends to play audio.
    @discardableResult
    func seedPresentation(bookID: String, title: String, trackDurations: [Double], trackIndex: Int = 0,
                          position: Double = 0, chapters: [PlaybackChapter] = []) -> Bool {
        let args = ProcessInfo.processInfo.arguments
        guard args.contains("-qa-player-presentation"), let index = args.firstIndex(of: "-qa-library"),
              args.indices.contains(index + 1), UUID(uuidString: args[index + 1]) != nil,
              currentBookID == nil, !isPlaying, !trackDurations.isEmpty,
              trackDurations.allSatisfy({ $0.isFinite && $0 > 0 }), trackDurations.indices.contains(trackIndex),
              position.isFinite else { return false }
        self.currentBookID = bookID
        self.title = title
        self.trackDurations = trackDurations
        self.currentTrackIndex = trackIndex
        self.durationSeconds = trackDurations[trackIndex]
        self.positionSeconds = min(durationSeconds, max(0, position))
        self.chapters = chapters
        return true
    }
    #endif

    /// A selection animates once during this service's lifetime, including across sheet reopening.
    func consumePlayerEntrance() -> Bool { entranceState.consume(bookID: currentBookID) }

    func updateNowPlayingMetadata(bookID: String, author: String, coverURL: String?,
                                  localCoverID: String? = nil,
                                  loadLocalCover: (@MainActor () async -> UIImage?)? = nil) {
        guard currentBookID == bookID else { return }
        let key = ArtworkMetadataKey(bookID: bookID, author: author, cover: coverURL, localCoverID: localCoverID)
        guard artworkMetadataKey != key else { return }
        artworkMetadataKey = key
        self.author = author
        artworkTask?.cancel()
        artwork = nil
        publishNowPlaying()
        let remoteURL = BookArtworkLoader.address(coverURL)
        guard localCoverID != nil || remoteURL != nil else { return }
        artworkTask = Task { [weak self] in
            do {
                let image: UIImage
                if let localCoverID, !localCoverID.isEmpty,
                   let localImage = await loadLocalCover?() { image = localImage }
                else if let remoteURL { image = try await BookArtworkLoader.shared.image(for: remoteURL).image }
                else { return }
                guard !Task.isCancelled, let self, self.currentBookID == bookID,
                      self.artworkMetadataKey == key else { return }
                self.artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
                self.publishNowPlaying()
            } catch {
                if let self, self.artworkMetadataKey == key { self.artworkMetadataKey = nil }
                // Artwork failure must never interrupt listening.
            }
        }
    }

    func togglePlayback() { playbackRequested ? pause() : play() }
    func play() {
        manualIntentGeneration = UUID()
        startPlayback(record: true, applyRewind: true)
    }

    private func resumeDestination(applyRewind: Bool) -> Double? {
        defer {
            pauseStore.clear()
            pausedAt = nil
            suppressResumeRewind = false
        }
        guard applyRewind, !suppressResumeRewind, positionSeconds > 0 else { return nil }
        let amount: Double
        if let pausedAt {
            amount = PlaybackTimeline.rewindSeconds(pauseSeconds: monotonicTimestamp - pausedAt,
                enabled: preferences.resumeRewindEnabled, maximum: preferences.resumeRewindMaxSeconds,
                maxPauseMinutes: preferences.resumeRewindMaxPauseMinutes)
        } else if !isCasting, !isProviderStreaming, let currentBookID, let saved = pauseStore.load() {
            amount = saved.rewindAmount(bookID: currentBookID, track: currentTrackIndex,
                position: positionSeconds, now: wallClock(), preferences: preferences)
        } else { amount = 0 }
        return amount > 0 ? max(0, positionSeconds - amount) : nil
    }

    func cancelPendingOutputPlayback() {
        pendingOutputPlay = nil
        pendingOutputRewind = nil
    }

    private func confirmOutputPlayback() {
        let play = pendingOutputPlay, rewind = pendingOutputRewind
        cancelPendingOutputPlayback()
        if let before = rewind, before.trackIndex == currentTrackIndex, positionSeconds < before.positionSeconds {
            emit("resume_rewind", before: before)
        }
        guard let play else { return }
        emit("play", before: rewind == nil ? play.before : nil)
        if let snooze = play.snoozedTarget, snooze == sleepTarget, !sleepExpired { playSnoozeConfirmation() }
    }

    private func startPlayback(record: Bool, applyRewind: Bool, snoozedTarget: PlaybackSleepTarget? = nil) {
        if record, currentBookID != nil, isCasting || isProviderStreaming, !playbackRequested {
            pendingOutputPlay = OutputPlay(before: locationSnapshot, snoozedTarget: snoozedTarget)
        }
        if isCasting {
            if !isPlaying, let destination = resumeDestination(applyRewind: applyRewind) {
                pendingOutputRewind = locationSnapshot
                castRouting?.seek(track: currentTrackIndex, position: destination, autoplay: true)
            } else { castRouting?.play() }
            return
        }
        if remoteAudio != nil {
            remoteIntent = .activating
            audioSession.activate { [weak self] result in
                guard let self, self.remoteIntent == .activating, let renderer = self.remoteAudio else { return }
                switch result {
                case .success:
                    self.remoteIntent = .playing
                    guard self.remoteLoadTask == nil else { return }
                    if !self.isPlaying, let destination = self.resumeDestination(applyRewind: applyRewind) {
                        self.pendingOutputRewind = self.locationSnapshot
                        self.seekRemoteAudio(renderer, position: destination, before: self.locationSnapshot, action: nil)
                    } else { renderer.play(rate: self.effectiveRate) }
                case .failure:
                    self.cancelPendingOutputPlayback()
                    self.remoteIntent = .paused
                    self.errorMessage = "Streaming playback couldn’t start."
                }
            }
            return
        }
        if castNeedsLocalRestore, let id = currentBookID {
            let targetURLs = urls, targetTrack = currentTrackIndex, targetPosition = positionSeconds, name = title
            do { try load(bookID: id, title: name, urls: targetURLs, trackIndex: targetTrack, positionSeconds: targetPosition) }
            catch { errorMessage = error.localizedDescription; return }
        }
        guard file != nil, !isPlaying else { return }
        audioSession.activate { [weak self] result in
            guard let self else { return }
            switch result {
            case .success:
                self.startLocalPlayback(record: record, applyRewind: applyRewind)
                if let snoozedTarget, snoozedTarget == self.sleepTarget, self.isPlaying {
                    self.playSnoozeConfirmation()
                }
            case .failure(let error): self.fail(error)
            }
        }
    }

    private func startLocalPlayback(record: Bool, applyRewind: Bool) {
        guard file != nil, !isPlaying else { return }
        resumeAfterInterruption = false
        do {
            let before = locationSnapshot
            let rewind = resumeDestination(applyRewind: applyRewind)
            if let rewind {
                move(track: currentTrackIndex, seconds: rewind, action: "resume_rewind", recordEvent: false)
            }
            refreshOutputEqualizer()
            if positionSeconds >= durationSeconds { move(track: currentTrackIndex, seconds: 0, action: "restart", recordEvent: false) }
            pausedAt = nil
            suppressResumeRewind = false
            try reconcilePlaybackForEffects()
            if let dsp, !dsp.engine.isRunning { try dsp.engine.start() }
            anchorPosition = positionSeconds
            anchorTime = ProcessInfo.processInfo.systemUptime
            if let native { try native.play() } else { dsp?.player.play() }
            activityClock.reset()
            isPlaying = true
            checkpoint()
            errorMessage = nil
            if let currentBookID { onPlaybackStarted?(currentBookID) }
            if rewind != nil { emit("resume_rewind", before: before) }
            if record { emit("play", before: rewind == nil ? before : nil) }
            publishNowPlaying()
            processSleep(at: monotonicTimestamp)
            refreshMaintenanceTimer()
        } catch { fail(error) }
    }

    func pause() {
        manualIntentGeneration = UUID()
        pause(reason: "pause")
    }

    private func pause(reason: String) {
        audioSession.invalidate()
        cancelPendingOutputPlayback()
        remoteSeekingForward = nil
        resumeAfterInterruption = false
        let wasPlaying = isPlaying
        if let remoteAudio {
            remoteIntent = .paused
            remoteAudio.pause()
            stopSnoozeConfirmation()
            if remotePendingOrigin == nil { positionSeconds = clampedPosition(remoteAudio.position) }
            isPlaying = false
            activityClock.reset()
            if wasPlaying { recordPause(reason) }
            checkpoint()
            publishNowPlaying()
            refreshMaintenanceTimer()
            return
        }
        if isCasting {
            updatePosition(); castRouting?.pause(); isPlaying = false; activityClock.reset()
            if wasPlaying { recordPause(reason) }
            checkpoint(); publishNowPlaying(); refreshMaintenanceTimer(); return
        }
        updatePosition()
        activityClock.reset()
        native?.pause()
        dsp?.player.pause()
        dsp?.engine.pause()
        isPlaying = false
        stopSnoozeConfirmation()
        if wasPlaying { recordPause(reason) }
        if native == nil, nativePlaybackEligible, let file {
            do { let prepared = try preparePlayback(file); configure(file, position: positionSeconds, prepared: prepared) }
            catch { errorMessage = error.localizedDescription }
        }
        checkpoint()
        publishNowPlaying()
        refreshMaintenanceTimer()
    }

    private func recordPause(_ reason: String) {
        if pausedAt == nil { pausedAt = monotonicTimestamp }
        if let currentBookID, !isCasting, !isProviderStreaming {
            pauseStore.save(SavedPlaybackPause(bookID: currentBookID, track: currentTrackIndex,
                positionSeconds: positionSeconds, at: wallClock()))
        }
        emit(reason, before: reason == "sleep_stop" ? sleepStart : nil)
    }

    func seek(to seconds: Double) {
        move(track: currentTrackIndex, seconds: clampedPosition(seconds), action: "seek")
    }

    func seek(trackIndex: Int, positionSeconds: Double, action: String = "seek") {
        move(track: trackIndex, seconds: positionSeconds, action: action)
    }

    private func move(track: Int, seconds: Double, action: String, recordEvent: Bool = true) {
        guard trackDurations.indices.contains(track), seconds.isFinite else { return }
        if recordEvent {
            manualIntentGeneration = UUID()
            pendingOutputRewind = nil
            pauseStore.clear()
            if !isPlaying { suppressResumeRewind = true }
        }
        if let remoteAudio {
            let before = remotePendingOrigin ?? locationSnapshot
            activityClock.reset()
            let event = recordEvent ? action : nil
            if track == currentTrackIndex {
                remoteLoadTask?.cancel()
                remoteLoadTask = nil
                seekRemoteAudio(remoteAudio, position: seconds, before: before, action: event)
            } else {
                loadRemoteTrack(track, position: seconds, before: before, action: event)
            }
            return
        }
        defer {
            if recordEvent, case .chapter = sleepTarget {
                processSleep(at: monotonicTimestamp)
                refreshMaintenanceTimer()
            }
        }
        if isCasting {
            let before = locationSnapshot, playing = isPlaying
            activityClock.reset(); currentTrackIndex = track; durationSeconds = trackDurations[track]
            positionSeconds = min(durationSeconds, max(0, seconds))
            castRouting?.seek(track: track, position: positionSeconds, autoplay: playing)
            checkpoint(); publishNowPlaying()
            if recordEvent { emit(action, before: before) }; return
        }
        guard urls.indices.contains(track), file != nil else { return }
        let resume = isPlaying
        updatePosition()
        activityClock.reset()
        let before = locationSnapshot
        let next: AVAudioFile
        do {
            if track == currentTrackIndex { next = file! }
            else { next = try AVAudioFile(forReading: urls[track]) }
            try validate(next)
        } catch { fail(error); return }
        let prepared: PreparedPlayback?
        do { prepared = track != currentTrackIndex ? try preparePlayback(next) : nil }
        catch { errorMessage = error.localizedDescription; return }
        isPlaying = false
        if !resume { suppressResumeRewind = true }
        if track != currentTrackIndex {
            currentTrackIndex = track
            configure(next, position: seconds, prepared: prepared!)
        } else if let native {
            positionSeconds = clampedPosition(seconds)
            native.seek(to: positionSeconds)
        } else { schedule(next, position: seconds) }
        if resume && positionSeconds < durationSeconds {
            // A seek within active playback still owns its audio session.
            // Re-activating it asynchronously would publish a spurious pause.
            startLocalPlayback(record: false, applyRewind: false)
        } else {
            native?.pause()
            dsp?.engine.pause()
        }
        checkpoint()
        publishNowPlaying()
        if recordEvent && (before.trackIndex != currentTrackIndex || abs(before.positionSeconds - positionSeconds) > 0.001) {
            emit(action, before: before)
        }
    }

    func skip(seconds: Double) {
        updatePosition()
        guard seconds.isFinite, let absolute = bookPositionSeconds,
              let target = PlaybackTimeline.location(absolute: absolute + seconds, durations: trackDurations) else { return }
        move(track: target.track, seconds: target.seconds, action: seconds < 0 ? "skip_back" : "skip_forward")
    }

    func seekBook(to seconds: Double) {
        guard let target = PlaybackTimeline.location(absolute: seconds, durations: trackDurations) else { return }
        move(track: target.track, seconds: target.seconds, action: "seek")
    }

    func returnTo(_ location: PlaybackLocation) {
        move(track: location.trackIndex, seconds: location.positionSeconds, action: "history_return")
    }

    var currentChapterIndex: Int? { PlaybackTimeline.chapterIndex(chapters: chapters, track: currentTrackIndex, seconds: positionSeconds) }
    var currentChapter: PlaybackChapter? { currentChapterIndex.map { chapters[$0] } }
    var bookPositionSeconds: Double? { PlaybackTimeline.absolute(track: currentTrackIndex, seconds: positionSeconds, durations: trackDurations) }
    var bookDurationSeconds: Double? {
        guard !trackDurations.isEmpty, trackDurations.allSatisfy({ $0.isFinite && $0 > 0 }) else { return nil }
        return trackDurations.reduce(0, +)
    }
    var currentLocation: PlaybackLocation { updatePosition(); return locationSnapshot }
    private var locationSnapshot: PlaybackLocation {
        PlaybackLocation(trackIndex: currentTrackIndex, positionSeconds: positionSeconds, chapterTitle: currentChapter?.title ?? "")
    }
    func selectChapter(_ index: Int) {
        guard chapters.indices.contains(index) else { return }
        let chapter = chapters[index]
        move(track: chapter.trackIndex, seconds: chapter.startSeconds, action: "chapter")
    }
    func previousChapter() {
        updatePosition()
        guard let index = currentChapterIndex else { return }
        selectChapter(positionSeconds - chapters[index].startSeconds >= 3 ? index : max(0, index - 1))
    }
    func nextChapter() {
        guard let index = currentChapterIndex, index + 1 < chapters.count else { return }
        selectChapter(index + 1)
    }

    func checkpointProgress() { updatePosition(); checkpoint(); publishNowPlaying() }

    func setRate(_ value: Float) {
        if maximumRate == 2, value > maximumRate { errorMessage = "This output supports speeds from 0.5× to 2×."; return }
        guard value.isFinite else { return }
        updatePosition()
        rate = min(max(value, 0.5), 3)
        preferences.rate = rate
        preferenceStore.save(preferences)
        applyEffectivePace()
        anchorPosition = positionSeconds
        anchorTime = ProcessInfo.processInfo.systemUptime
        if case .chapter = sleepTarget { processSleep(at: monotonicTimestamp); refreshMaintenanceTimer() }
        publishNowPlaying()
    }

    func setPitch(_ value: Float) {
        guard value.isFinite else { return }
        editOutputSound { $0.pitchSemitones = value }
    }

    func setEQ(gains: [Float]) {
        editOutputSound { $0.eqGains = gains; $0.eqEnabled = true }
    }

    func setEQEnabled(_ enabled: Bool) {
        editOutputSound { $0.eqEnabled = enabled }
    }

    func setBalance(_ value: Float) {
        guard value.isFinite else { return }
        editOutputSound { $0.balance = value }
    }

    private func editOutputSound(_ change: (inout PlaybackPreferences) -> Void) {
        var value = preferences
        value.eqEnabled = eqEnabled
        value.eqGains = eqGains
        value.pitchSemitones = pitchSemitones
        value.balance = balance
        change(&value)
        value = value.sanitized()
        if preferences.rememberOutputEQ {
            // An unresolved route must never leak an edit into the portable defaults.
            guard let outputKey else { return }
            outputEQStore.save(OutputEqualizerPreset(enabled: value.eqEnabled, gains: value.eqGains,
                pitchSemitones: value.pitchSemitones, balance: value.balance), for: outputKey)
        } else {
            preferences = value
            preferenceStore.save(preferences)
        }
        refreshOutputEqualizer()
    }

    func setLoudness(_ level: Int) {
        preferences.loudnessLevel = min(5, max(0, level))
        preferenceStore.save(preferences)
        (dsp?.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessAllowed = loudnessAvailable
        (dsp?.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessLevel = effectiveLoudnessLevel
        reconcilePlaybackAfterSettingChange()
    }

    func applyPreferences(_ value: PlaybackPreferences) {
        if sleepTarget == nil, (!preferences.autoSleep && value.autoSleep ||
            !preferences.autoSleepOnlyWhileCharging && value.autoSleepOnlyWhileCharging) { lastSleepNight = nil }
        preferences = value.sanitized()
        if preferences.autoSleep && preferences.autoSleepOnlyWhileCharging && externalPower == nil {
            if powerMonitor == nil { powerMonitor = SleepPowerMonitor() }
        } else { powerMonitor = nil }
        updatePosition()
        rate = preferences.rate
        refreshOutputEqualizer()
        applyEffectivePace()
        let commands = MPRemoteCommandCenter.shared()
        commands.skipBackwardCommand.preferredIntervals = [NSNumber(value: preferences.backwardSeconds)]
        commands.skipForwardCommand.preferredIntervals = [NSNumber(value: preferences.forwardSeconds)]
        preferenceStore.save(preferences)
        processSleep(at: monotonicTimestamp)
        refreshMaintenanceTimer()
    }

    var maximumRate: Float { isCasting || isProviderStreaming ? 2 : 3 }
    var activeRate: Float { min(rate, maximumRate) }
    var effectiveRate: Float { sleepModeActive ? preferences.sleepRate : activeRate }
    var effectivePitchSemitones: Float {
        pitchSemitones + (sleepModeActive ? 12 * log2(preferences.sleepPitchFactor) : 0)
    }
    var sleepModeActive: Bool { (preferences.sleepModeEnabled || chargingSleepActive) && sleepTarget != nil && !sleepExpired }
    var monotonicTimestamp: TimeInterval {
        if let monotonicClock { return monotonicClock() }
        let elapsed = continuousOrigin.duration(to: ContinuousClock().now).components
        return Double(elapsed.seconds) + Double(elapsed.attoseconds) / 1e18
    }

    private func applyEffectivePace() {
        if let remoteAudio {remoteAudio.setRate(effectiveRate);publishNowPlaying();return}
        if isCasting { castRouting?.setRate(effectiveRate); publishNowPlaying(); return }
        dsp?.timePitch.rate = effectiveRate
        dsp?.timePitch.pitch = effectivePitchSemitones * 100
        reconcilePlaybackAfterSettingChange()
        anchorPosition = positionSeconds
        anchorTime = ProcessInfo.processInfo.systemUptime
        publishNowPlaying()
    }

    private func refreshOutputEqualizer() {
        let route = outputRoute()
        outputKey = route?.key
        outputName = route?.name ?? "Unknown output"
        localLoudnessRoute = SpeakerLoudness.effectiveLevel(1, ports: outputPorts()) == 1
        (dsp?.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessAllowed = loudnessAvailable
        (dsp?.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessLevel = effectiveLoudnessLevel
        var preset = OutputEqualizerPreset(enabled: preferences.eqEnabled, gains: preferences.eqGains,
                                           pitchSemitones: preferences.pitchSemitones, balance: preferences.balance)
        if preferences.rememberOutputEQ, let outputKey {
            if let saved = outputEQStore.profiles()[outputKey] { preset = saved }
            else { outputEQStore.save(preset, for: outputKey) }
        }
        var settings = preferences
        settings.eqGains = preset.gains
        settings.pitchSemitones = preset.pitchSemitones ?? preferences.pitchSemitones
        settings.balance = preset.balance ?? preferences.balance
        let clean = settings.sanitized()
        eqGains = clean.eqGains
        eqEnabled = preset.enabled
        pitchSemitones = clean.pitchSemitones
        balance = clean.balance
        dsp?.timePitch.pitch = effectivePitchSemitones * 100
        (dsp?.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.balance = balance
        let sampleRate = file?.processingFormat.sampleRate ?? 44100
        for (index, band) in (dsp?.equalizer.bands ?? []).enumerated() {
            band.frequency = min(EqualizerResponse.frequencies[index], Float(sampleRate * 0.45))
            band.gain = eqGains[index]
            band.bypass = !eqEnabled
        }
        eqHeadroom = EqualizerResponse.headroom(gains: eqGains, sampleRate: sampleRate, enabled: eqEnabled)
        dsp?.equalizer.globalGain = 20 * log10(eqHeadroom)
        reconcilePlaybackAfterSettingChange()
    }

    var sleepChapterOptions: [SleepChapterOption] {
        guard !chapterLoading, let position = bookPositionSeconds else { return [] }
        let targetRate = (preferences.sleepModeEnabled || chargingSleepActive) ? preferences.sleepRate : activeRate
        return sleepClock.options(at: position, rate: Double(targetRate))
    }

    var sleepStopPosition: Double? {
        guard let sleepTarget, !sleepExpired else { return nil }
        switch sleepTarget {
        case .chapter(let boundary): return boundary.end
        case .duration(_, let deadline):
            guard let position = bookPositionSeconds else { return nil }
            return position + max(0, deadline - monotonicTimestamp) * Double(effectiveRate)
        }
    }

    @discardableResult
    func setChapterSleep(_ boundary: SleepChapterBoundary) -> Bool {
        updatePosition()
        guard !chapterLoading, currentBookID == boundary.bookID, let position = bookPositionSeconds,
              sleepClock.accepts(boundary, at: position) else { return false }
        armSleep(.chapter(boundary))
        return true
    }

    func setSleep(minutes: Int?) {
        updatePosition()
        guard let minutes, minutes > 0 else { cancelSleep(suppressAutomatic: true); return }
        armDuration(minutes)
    }

    private func cancelSleep(suppressAutomatic: Bool) {
        if suppressAutomatic, preferences.autoSleep, SleepNightWindow.contains(wallClock(), startsAt: preferences.sleepHour) {
            lastSleepNight = SleepNightWindow.key(for: wallClock())
        }
        sleepTarget = nil; sleepStart = nil; sleepRemainingSeconds = nil
        chargingSleepActive = false
        sleepExpired = false; sleepExpiredAt = nil; canSnooze = false
        sleepMotion.stop()
        stopSnoozeConfirmation()
        sleepFadeGain = 1
        applyOutputVolume()
        applyEffectivePace()
        refreshMaintenanceTimer()
    }

    private func armDuration(_ minutes: Int, charging: Bool = false, snooze: Bool = false) {
        let duration = min(180, max(1, minutes))
        armSleep(.duration(minutes: duration, deadline: monotonicTimestamp + Double(duration * 60)),
                 charging: charging, snooze: snooze)
    }

    private func armSleep(_ target: PlaybackSleepTarget, charging: Bool = false, snooze: Bool = false) {
        stopSnoozeConfirmation()
        if !snooze { sleepStart = locationSnapshot }
        sleepTarget = target
        chargingSleepActive = charging
        sleepExpired = false; sleepExpiredAt = nil
        sleepRemainingSeconds = target.remaining(at: monotonicTimestamp, position: bookPositionSeconds,
                                                 rate: Double(effectiveRate)).map { displaySeconds(ceil($0)) }
        canSnooze = nextSnoozeAvailable
        sleepFadeGain = 1
        applyOutputVolume()
        applyEffectivePace()
        emit(snooze ? "sleep_snooze" : "sleep_start")
        refreshMaintenanceTimer()
    }

    func stop() {
        manualIntentGeneration = UUID()
        if isCasting { castRouting?.stop() }
        pause()
        clearRemotePlayback()
        generation += 1
        remoteSeekingForward = nil
        native?.stop()
        native = nil
        dsp?.player.stop()
        dsp?.engine.stop()
        dsp = nil
        chapterTask?.cancel()
        selectionID = UUID()
        chapterLoading = false
        chapters = []
        trackDurations = []
        pausedAt = nil
        suppressResumeRewind = false
        pauseStore.clear()
        file = nil
        urls = []
        artworkMetadataKey = nil
        artworkTask?.cancel()
        currentBookID = nil
        currentTrackIndex = 0
        positionSeconds = 0
        durationSeconds = 0
        title = ""
        cancelSleep(suppressAutomatic: false)
        lastSleepNight = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        audioSession.deactivate()
    }

    private func preparePlayback(_ file: AVAudioFile) throws -> PreparedPlayback {
        if nativePlaybackEligible, let prepared = try? NativeLocalPlayback(url: file.url, generation: generation + 1) {
            return .native(prepared)
        }
        return .dsp(DSPGraph(file: file))
    }

    private func clampedPosition(_ position: Double) -> Double {
        position.isFinite ? min(max(0, position), durationSeconds) : 0
    }

    private func configure(_ file: AVAudioFile, position: Double, prepared: PreparedPlayback) {
        generation += 1
        native?.stop()
        dsp?.player.stop()
        dsp?.engine.stop()
        native = nil; dsp = nil
        self.file = file
        refreshOutputEqualizer()
        durationSeconds = Double(file.length) / file.processingFormat.sampleRate
        positionSeconds = clampedPosition(position)
        switch prepared {
        case .native(let destination):
            native = destination
            destination.gain = targetGain
            destination.seek(to: positionSeconds)
            let token = generation
            destination.onEnded = { [weak self, weak destination] _ in
                guard let self, let destination, self.native === destination else { return }
                self.completed(generation: token)
            }
            destination.onFailure = { [weak self, weak destination] _, error in
                guard let self, let destination, self.native === destination, token == self.generation else { return }
                self.fail(error)
            }
        case .dsp(let destination):
            dsp = destination
            applyDSPSettings()
            schedule(file, position: positionSeconds)
        }
        publishNowPlaying()
    }

    private func applyDSPSettings() {
        guard let dsp else { return }
        dsp.timePitch.rate = effectiveRate
        dsp.timePitch.pitch = effectivePitchSemitones * 100
        (dsp.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.balance = balance
        (dsp.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessAllowed = loudnessAvailable
        (dsp.balance.auAudioUnit as? AttenuationBalanceAudioUnit)?.loudnessLevel = effectiveLoudnessLevel
        let sampleRate = file?.processingFormat.sampleRate ?? 44100
        for (index, band) in dsp.equalizer.bands.enumerated() {
            band.frequency = min(EqualizerResponse.frequencies[index], Float(sampleRate * 0.45))
            band.gain = eqGains[index]; band.bypass = !eqEnabled
        }
        dsp.equalizer.globalGain = 20 * log10(eqHeadroom)
        dsp.engine.mainMixerNode.outputVolume = targetGain
    }

    private func reconcilePlaybackAfterSettingChange() {
        guard !isCasting, !isProviderStreaming else { return }
        do { try reconcilePlaybackForEffects() }
        catch { errorMessage = error.localizedDescription }
    }

    private func reconcilePlaybackForEffects() throws {
        if native == nil, dsp != nil, !isPlaying, nativePlaybackEligible, let file,
           let destination = try? NativeLocalPlayback(url: file.url, generation: generation + 1) {
            configure(file, position: positionSeconds, prepared: .native(destination))
            return
        }
        guard native != nil, !nativePlaybackEligible, let file else { return }
        // Prepare/start the silent destination before releasing the current source.
        let destination = DSPGraph(file: file)
        if isPlaying { try destination.engine.start() }
        updatePosition()
        let resume = isPlaying
        configure(file, position: positionSeconds, prepared: .dsp(destination))
        if resume { destination.player.play() }
    }

    private func schedule(_ file: AVAudioFile, position: Double) {
        generation += 1
        let token = generation
        guard let dsp else { return }
        dsp.player.stop()
        positionSeconds = clampedPosition(position)
        scheduledPosition = positionSeconds
        anchorPosition = positionSeconds
        anchorTime = ProcessInfo.processInfo.systemUptime
        let start = min(file.length, AVAudioFramePosition(positionSeconds * file.processingFormat.sampleRate))
        let remaining = file.length - start
        guard remaining > 0 else { return }
        // A single scheduleSegment is limited to UInt32 frames. Longer books are split
        // into contiguous chunks and only the final chunk advances to the next file.
        var cursor = start
        while cursor < file.length {
            let count = AVAudioFrameCount(min(file.length - cursor, Int64(UInt32.max)))
            let isLast = cursor + Int64(count) == file.length
            dsp.player.scheduleSegment(file, startingFrame: cursor, frameCount: count, at: nil,
                                   completionCallbackType: .dataPlayedBack) { [weak self] _ in
                guard isLast else { return }
                Task { @MainActor [weak self] in self?.completed(generation: token) }
            }
            cursor += Int64(count)
        }
    }

    private func completed(generation token: Int) {
        guard token == generation, isPlaying else { return }
        positionSeconds = durationSeconds
        recordConfirmedActivity()
        activityClock.reset()
        pauseStore.clear()
        pausedAt = nil
        checkpoint()
        if expireAtFileBoundary() { return }
        isPlaying = false
        guard currentTrackIndex + 1 < urls.count else {
            pause()
            emit("complete")
            if let currentBookID { onCompleted?(currentBookID); completedBookID = currentBookID }
            return
        }
        do {
            let index = currentTrackIndex + 1
            let next = try AVAudioFile(forReading: urls[index])
            try validate(next)
            let prepared = try preparePlayback(next)
            currentTrackIndex = index
            configure(next, position: 0, prepared: prepared)
            checkpoint()
            startPlayback(record: false, applyRewind: false)
        } catch { fail(error) }
    }

    private func updatePosition() {
        guard isPlaying else { return }
        if let remoteAudio {positionSeconds=min(durationSeconds,remoteAudio.position);if remoteAudio.isPlaying {recordConfirmedActivity()};return}
        if isCasting { positionSeconds = min(durationSeconds, max(0, castRouting?.position ?? positionSeconds)); return }
        if let native { positionSeconds = min(durationSeconds, native.positionSeconds); recordConfirmedActivity(); return }
        guard let player = dsp?.player else { return }
        // The player node is upstream of time/pitch processing, so its sample clock
        // advances in source frames even when the output runs at a different rate.
        // This avoids accumulating wall-clock drift over long listening sessions.
        if let renderTime = player.lastRenderTime,
           renderTime.isSampleTimeValid || renderTime.isHostTimeValid,
           let sourceTime = player.playerTime(forNodeTime: renderTime), sourceTime.isSampleTimeValid, sourceTime.sampleRate > 0 {
            positionSeconds = min(durationSeconds, scheduledPosition +
                Double(sourceTime.sampleTime) / sourceTime.sampleRate)
            recordConfirmedActivity()
        } else {
            positionSeconds = min(durationSeconds, anchorPosition +
                (ProcessInfo.processInfo.systemUptime - anchorTime) * Double(effectiveRate))
        }
    }

    func loadRemote(bookID: String, title: String, tracks: [RemoteAudioTrack], trackIndex: Int = 0,
                    position: Double = 0, resolver: @escaping @MainActor (Int) async throws -> any RemoteAudioAssetSource) async throws {
        guard !tracks.isEmpty, tracks.count <= 1000, tracks.indices.contains(trackIndex),
              tracks.allSatisfy({ $0.duration.isFinite && $0.duration > 0 }), position.isFinite else { throw PlaybackError.emptyAudio }
        let previousSelection = selectionID
        let request = beginManualPlayRequest()
        let source = try await resolver(trackIndex)
        guard !Task.isCancelled else { source.invalidate(); throw CancellationError() }
        guard selectionID == previousSelection, request == manualIntentGeneration, source.isValid else {
            source.invalidate()
            throw CancellationError()
        }
        stop()
        currentBookID = bookID
        self.title = title
        trackDurations = tracks.map(\.duration)
        currentTrackIndex = trackIndex
        durationSeconds = tracks[trackIndex].duration
        // Until AVPlayer has actually sought, preserve the saved location through
        // Play, Pause, background checkpoints and an interrupted provider load.
        positionSeconds = clampedPosition(position)
        remoteResolver = resolver
        errorMessage = nil
        chapters = tracks.enumerated().flatMap {
            PlaybackTimeline.chapters(track: $0.offset, filename: $0.element.title, duration: $0.element.duration, raw: [])
        }
        installRemoteAudio(source, position: positionSeconds, before: locationSnapshot, action: nil)
        publishNowPlaying()
    }

    private func installRemoteAudio(_ source: any RemoteAudioAssetSource, position: Double,
                                    before: PlaybackLocation, action: String?) {
        let renderer = makeRemotePlayback(source)
        remoteAudio = renderer
        activityClock.reset()
        renderer.volume = targetGain
        renderer.onState = { [weak self, weak renderer] position, playing, buffering in
            guard let self, let renderer, self.remoteAudio === renderer, self.remoteLoadTask == nil else { return }
            let started = playing && !self.isPlaying
            if !playing { self.activityClock.reset() }
            self.isPlaying = playing
            self.streamingBuffering = buffering
            self.positionSeconds = self.clampedPosition(position)
            if playing { self.recordConfirmedActivity() }
            if started, let id = self.currentBookID {
                self.confirmOutputPlayback()
                self.onPlaybackStarted?(id)
                self.processSleep(at: self.monotonicTimestamp)
            }
            self.publishNowPlaying()
            self.refreshMaintenanceTimer()
        }
        renderer.onFailure = { [weak self, weak renderer] in
            guard let self, let renderer, self.remoteAudio === renderer, self.remoteLoadTask == nil else { return }
            self.invalidateRemotePlayback()
        }
        renderer.onEnded = { [weak self, weak renderer] in
            guard let self, let renderer, self.remoteAudio === renderer, self.remoteLoadTask == nil,
                  self.remoteIntent == .playing, self.remotePendingOrigin == nil else { return }
            self.positionSeconds = self.durationSeconds
            self.recordConfirmedActivity()
            self.checkpoint()
            if self.expireAtFileBoundary() { return }
            self.isPlaying = false
            let next = self.currentTrackIndex + 1
            if self.trackDurations.indices.contains(next) {
                self.loadRemoteTrack(next, position: 0, before: self.locationSnapshot, action: nil)
            } else {
                self.remoteIntent = .paused
                self.emit("complete")
                if let id = self.currentBookID { self.onCompleted?(id); self.completedBookID = id }
                self.publishNowPlaying()
                self.refreshMaintenanceTimer()
            }
        }
        seekRemoteAudio(renderer, position: position, before: before, action: action)
    }

    private func seekRemoteAudio(_ renderer: RemoteAudioPlayback, position: Double, before: PlaybackLocation, action: String?) {
        remotePendingOrigin = before
        renderer.seek(clampedPosition(position), autoplay: remoteIntent == .playing, rate: effectiveRate) { [weak self, weak renderer] in
            guard let self, let renderer, self.remoteAudio === renderer, self.remoteLoadTask == nil else { return }
            self.remotePendingOrigin = nil
            if self.positionSeconds >= self.durationSeconds {
                self.cancelPendingOutputPlayback()
                self.remoteIntent = .paused
                renderer.pause()
            }
            self.checkpoint()
            if let action, before.trackIndex != self.currentTrackIndex || abs(before.positionSeconds - self.positionSeconds) > 0.001 {
                self.emit(action, before: before)
            }
            if case .chapter = self.sleepTarget {
                self.processSleep(at: self.monotonicTimestamp)
                self.refreshMaintenanceTimer()
            }
        }
    }

    private func loadRemoteTrack(_ index: Int, position: Double, before: PlaybackLocation, action: String?) {
        guard let resolver = remoteResolver, trackDurations.indices.contains(index) else { return }
        remoteLoadTask?.cancel()
        let token = selectionID
        remotePendingOrigin = before
        activityClock.reset()
        isPlaying = false
        streamingBuffering = true
        remoteLoadTask = Task { @MainActor [weak self] in
            do {
                let source = try await resolver(index)
                guard !Task.isCancelled, let self, self.selectionID == token else { source.invalidate(); return }
                guard source.isValid else { source.invalidate(); self.invalidateRemotePlayback(); return }
                self.remoteAudio?.stop()
                self.remoteLoadTask = nil
                self.currentTrackIndex = index
                self.durationSeconds = self.trackDurations[index]
                self.installRemoteAudio(source, position: position, before: before, action: action)
            } catch {
                guard !Task.isCancelled, let self, self.selectionID == token else { return }
                self.invalidateRemotePlayback()
            }
        }
        remoteAudio?.pause()
        publishNowPlaying()
        refreshMaintenanceTimer()
    }

    private func clearRemotePlayback() {
        cancelPendingOutputPlayback()
        remoteLoadTask?.cancel()
        remoteLoadTask = nil
        remoteAudio?.stop()
        remoteAudio = nil
        remoteResolver = nil
        remoteIntent = .paused
        remotePendingOrigin = nil
        streamingBuffering = false
    }

    func invalidateRemotePlayback() {
        guard remoteAudio != nil else { return }
        audioSession.invalidate()
        stopSnoozeConfirmation()
        if let origin = remotePendingOrigin {
            currentTrackIndex = origin.trackIndex
            durationSeconds = trackDurations[origin.trackIndex]
            positionSeconds = origin.positionSeconds
        }
        clearRemotePlayback()
        isPlaying = false
        activityClock.reset()
        checkpoint()
        publishNowPlaying()
        refreshMaintenanceTimer()
        errorMessage = "The server stream is no longer available. Your position was kept. Reconnect and choose Stream again."
    }

    func suspendLocalForCast() {
        pause(); generation += 1; native?.pause(); dsp?.player.stop(); dsp?.engine.pause()
        pauseStore.clear(); pausedAt = nil; suppressResumeRewind = false
    }
    func receiveCastState(track: Int, position: Double, playing: Bool, finished: Bool) {
        guard isCasting, trackDurations.indices.contains(track), position.isFinite else { return }
        let wasPlaying = isPlaying
        currentTrackIndex = track; durationSeconds = trackDurations[track]
        positionSeconds = min(durationSeconds, max(0, position))
        if wasPlaying { recordConfirmedActivity() }
        isPlaying = playing
        if playing && !wasPlaying {
            confirmOutputPlayback()
            activityClock.reset()
            recordConfirmedActivity()
            if let currentBookID { onPlaybackStarted?(currentBookID) }
            processSleep(at: monotonicTimestamp)
        }
        if finished && castConfirmedOutput {
            if expireAtFileBoundary() { return }
            if track + 1 < trackDurations.count {
                activityClock.reset(); currentTrackIndex = track + 1; durationSeconds = trackDurations[track + 1]; positionSeconds = 0
                castRouting?.seek(track: track + 1, position: 0, autoplay: true)
            } else {
                isPlaying = false; emit("complete")
                if let currentBookID { onCompleted?(currentBookID); completedBookID = currentBookID }
                castConfirmedOutput = false
            }
        }
        checkpoint(); publishNowPlaying(); refreshMaintenanceTimer()
    }
    func finishCastHandoff(track: Int, position: Double) {
        guard currentBookID != nil, trackDurations.indices.contains(track), position.isFinite else { return }
        cancelPendingOutputPlayback()
        isPlaying = false; activityClock.reset(); castConfirmedOutput = false; castNeedsLocalRestore = true
        native?.pause(); dsp?.player.pause(); dsp?.engine.pause()
        currentTrackIndex = track; durationSeconds = trackDurations[track]; positionSeconds = min(durationSeconds, max(0, position))
        checkpoint(); publishNowPlaying(); refreshMaintenanceTimer(); emit("cast_disconnect")
    }

    private func recordConfirmedActivity() {
        guard isPlaying, let currentBookID else { activityClock.reset(); return }
        let prior = activityClock.previous
        let uptime = monotonicTimestamp
        if let seconds = activityClock.sample(book: currentBookID, track: currentTrackIndex, position: positionSeconds, uptime: uptime, rate: Double(effectiveRate)) {
            let end = wallClock()
            if listeningActivity.enabled {
                listeningActivity.record(bookID: currentBookID, title: title, seconds: seconds, endingAt: end,
                                         selectionID: selectionID, author: isProviderStreaming ? (artworkMetadataKey?.author ?? "") : author)
            }
            lastConfirmedStartPosition = prior?.position
            lastConfirmedStartedAt = prior.map { end.addingTimeInterval($0.uptime - uptime) }
            onConfirmedListening?(currentBookID, currentTrackIndex, positionSeconds, seconds)
            if isCasting { castConfirmedOutput = true }
        }
    }

    private func validate(_ file: AVAudioFile) throws {
        guard file.length > 0, file.processingFormat.sampleRate.isFinite,
              file.processingFormat.sampleRate > 0 else { throw PlaybackError.emptyAudio }
    }

    private func tick() {
        timer = nil
        if sceneActive || (sleepTarget != nil && !sleepExpired) { updatePosition() }
        let now = monotonicTimestamp
        processSleep(at: now)
        if isPlaying, now >= (checkpointAt ?? now) {
            updatePosition()
            checkpoint()
            publishNowPlaying()
        }
        refreshMaintenanceTimer()
    }

    private func refreshMaintenanceTimer() {
        timer?.invalidate()
        timer = nil
        let needsNightCheck = (sceneActive && preferences.autoSleep && preferences.nighttimeBlackTheme) ||
            (preferences.autoSleep && isPlaying && sleepTarget == nil)
        let nextNightCheck: TimeInterval?
        if needsNightCheck {
            let date = wallClock()
            nextNightCheck = Calendar.current.dateInterval(of: .hour, for: date)?.end.timeIntervalSince(date) ?? 60
        } else { nextNightCheck = nil }
        let now = monotonicTimestamp
        var sleepDeadline: TimeInterval?
        if let target = sleepTarget, !sleepExpired {
            switch target {
            case .duration(_, let deadline): sleepDeadline = deadline
            case .chapter:
                if isPlaying, let remaining = target.remaining(at: now, position: bookPositionSeconds, rate: Double(effectiveRate)) {
                    sleepDeadline = now + remaining
                }
            }
        }
        maintenanceDelay = PlaybackMaintenanceSchedule.nextDelay(now: now,
            playing: isPlaying, sceneActive: sceneActive, checkpointAt: checkpointAt,
            sleepDeadline: sleepDeadline, sleepFadeSeconds: preferences.sleepFadeSeconds,
            motionSnooze: preferences.shakeSnooze, expiredAt: sleepExpiredAt, nextNightCheck: nextNightCheck)
        guard let delay = maintenanceDelay else { return }
        let next = Timer(timeInterval: delay, repeats: false) { [weak self] _ in
            Task { @MainActor [weak self] in self?.tick() }
        }
        timer = next
        RunLoop.main.add(next, forMode: .common)
    }

    func setSceneActive(_ active: Bool) {
        if active && !sceneActive {
            // Sample while notifications are suppressed, then publish once, even if paused.
            updatePosition()
            sceneActive = true
            withMutation(keyPath: \.positionSeconds) {}
        } else {
            sceneActive = active
            updatePosition()
        }
        publishNowPlaying()
        processSleep(at: monotonicTimestamp)
        refreshMaintenanceTimer()
    }

    private var nextSnoozeAvailable: Bool {
        switch sleepTarget {
        case .duration: return true
        case .chapter(let boundary):
            guard let position = bookPositionSeconds else { return false }
            return sleepClock.next(after: max(boundary.end, position)) != nil
        case nil: return false
        }
    }

    func snoozeSleep() {
        guard canSnooze, let target = sleepTarget else { return }
        updatePosition()
        switch target {
        case .duration(let minutes, _):
            armDuration(minutes, charging: chargingSleepActive, snooze: true)
        case .chapter(let boundary):
            guard let position = bookPositionSeconds,
                  let next = sleepClock.next(after: max(boundary.end, position)) else { return }
            armSleep(.chapter(next), snooze: true)
        }
        if isPlaying { playSnoozeConfirmation() }
        else { startPlayback(record: true, applyRewind: false, snoozedTarget: sleepTarget) }
    }

    /// Handle natural file-end callbacks before queue advancement. A paused
    /// boundary remains resumable at the start of the following file.
    private func expireAtFileBoundary() -> Bool {
        guard !sleepExpired, case .chapter(let boundary) = sleepTarget,
              let position = bookPositionSeconds, position >= boundary.end else { return false }
        expireSleep(at: monotonicTimestamp)
        return true
    }

    private func expireSleep(at uptime: TimeInterval) {
        let atEnd = positionSeconds >= durationSeconds
        sleepRemainingSeconds = nil
        sleepExpiredAt = uptime; sleepExpired = true
        chargingSleepActive = false
        pause(reason: "sleep_stop")
        if atEnd, case .chapter = sleepTarget, currentTrackIndex + 1 < trackDurations.count {
            move(track: currentTrackIndex + 1, seconds: 0, action: "track", recordEvent: false)
        }
        sleepFadeGain = 1
        applyOutputVolume()
        applyEffectivePace()
        canSnooze = nextSnoozeAvailable
        refreshMaintenanceTimer()
    }

    func processSleep(at uptime: TimeInterval) {
        if let expiredAt = sleepExpiredAt, uptime - expiredAt > 120 {
            sleepExpiredAt = nil; sleepExpired = false; sleepTarget = nil; sleepStart = nil
        }
        // Calendar conversion is unnecessary for ordinary background playback.
        let checkNight = (sceneActive && preferences.autoSleep && preferences.nighttimeBlackTheme) ||
            (preferences.autoSleep && isPlaying && sleepTarget == nil)
        if checkNight {
            let date = wallClock()
            let night = SleepNightWindow.contains(date, startsAt: preferences.sleepHour)
            nighttimeBlackActive = preferences.nighttimeBlackTheme && night
            if preferences.autoSleep, night, isPlaying, sleepTarget == nil {
                let nightKey = SleepNightWindow.key(for: date)
                let needsPower = preferences.autoSleepOnlyWhileCharging
                if lastSleepNight != nightKey, !needsPower || (externalPower?() ?? powerMonitor?.connected ?? false) {
                    lastSleepNight = nightKey
                    armDuration(preferences.sleepMinutes, charging: needsPower)
                }
            }
        } else if !preferences.autoSleep || !preferences.nighttimeBlackTheme { nighttimeBlackActive = false }
        let confirmedPosition = remotePendingOrigin.flatMap {
            PlaybackTimeline.absolute(track: $0.trackIndex, seconds: $0.positionSeconds, durations: trackDurations)
        } ?? bookPositionSeconds
        let remaining = sleepExpired ? nil : sleepTarget?.remaining(at: uptime, position: confirmedPosition, rate: Double(effectiveRate))
        if let remaining {
            let seconds = displaySeconds(ceil(remaining))
            if sleepRemainingSeconds != seconds { sleepRemainingSeconds = seconds }
            let gain = PlaybackTimeline.fadeGain(remaining: remaining, fadeSeconds: preferences.sleepFadeSeconds)
            if gain != sleepFadeGain { sleepFadeGain = gain; applyOutputVolume() }
            if remaining == 0 { expireSleep(at: uptime) }
        }
        let expiredAgo = sleepExpiredAt.map { uptime - $0 }
        canSnooze = nextSnoozeAvailable
        let shouldMonitor = canSnooze && preferences.shakeSnooze && (sceneActive || isPlaying)
            && SleepNightWindow.motionWindow(remaining: remaining,
                expiredAgo: expiredAgo, fadeSeconds: preferences.sleepFadeSeconds)
        if shouldMonitor { sleepMotion.start() } else { sleepMotion.stop() }
    }

    private func applyOutputVolume() {
        if let remoteAudio {remoteAudio.volume=targetGain;return}
        if isCasting { castRouting?.setVolume(targetGain); return }
        native?.gain = targetGain
        dsp?.engine.mainMixerNode.outputVolume = targetGain
    }

    private func playSnoozeConfirmation() {
        guard !isCasting else { return }
        stopSnoozeConfirmation()
        guard preferences.sleepSnoozeSound,
              let tone = try? AVAudioPlayer(data: SleepConfirmationTone.wav()) else { return }
        tone.volume = 0.18
        tone.prepareToPlay()
        confirmationDuckGain = 0.25
        applyOutputVolume()
        guard tone.play() else { stopSnoozeConfirmation(); return }
        snoozeConfirmation = tone
        confirmationTask = Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .seconds(tone.duration + 0.05)) }
            catch { return }
            self?.stopSnoozeConfirmation()
        }
    }

    private func stopSnoozeConfirmation() {
        confirmationTask?.cancel()
        confirmationTask = nil
        snoozeConfirmation?.stop()
        snoozeConfirmation = nil
        confirmationDuckGain = 1
        applyOutputVolume()
    }

    private func emit(_ kind: String, before: PlaybackLocation? = nil) {
        guard let currentBookID else { return }
        if kind == "complete" {
            listeningActivity.recordCompletion(bookID: currentBookID, at: wallClock(), selectionID: selectionID)
            onPlaybackPositionIntent?(currentBookID, currentTrackIndex, positionSeconds, true)
        } else if ["seek", "chapter", "history_return", "skip_forward", "skip_back", "track"].contains(kind) {
            onPlaybackPositionIntent?(currentBookID, currentTrackIndex, positionSeconds, nil)
        }
        let remaining = bookDurationSeconds.flatMap { duration in bookPositionSeconds.map { max(0, duration - $0) } }
        onHistoryEvent?(PlaybackHistoryEvent(bookID: currentBookID, kind: kind,
            location: locationSnapshot, before: before, remainingSeconds: remaining))
    }

    private func checkpoint() {
        listeningActivity.flush()
        guard remotePendingOrigin == nil else { return }
        if let currentBookID { onCheckpoint?(currentBookID, currentTrackIndex, positionSeconds) }
        checkpointAt = monotonicTimestamp + PlaybackMaintenanceSchedule.checkpointInterval
    }

    private func fail(_ error: Error) {
        pause()
        errorMessage = error.localizedDescription
    }

    private func publishNowPlaying() {
        guard currentBookID != nil else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPMediaItemPropertyArtist: author,
            MPMediaItemPropertyPlaybackDuration: bookDurationSeconds ?? durationSeconds,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: bookPositionSeconds ?? positionSeconds,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? effectiveRate : 0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: effectiveRate
        ]

        if let artwork { info[MPMediaItemPropertyArtwork] = artwork }
        CarPlaySceneDelegate.decorate(&info, player: self)
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    /// Headset track buttons use the configured skip intervals; chapter UI remains separate.
    func handleRemoteSkip(forward: Bool) {
        skip(seconds: forward ? Double(preferences.forwardSeconds) : -Double(preferences.backwardSeconds))
    }

    /// MPSeekCommandEvent has BeginSeeking/EndSeeking, not a distance. One configured
    /// jump per press begins here; release only rearms it. No hold polling or playback-state change.
    func handleRemoteSeek(forward: Bool, began: Bool) {
        if began {
            guard remoteSeekingForward != forward else { return }
            remoteSeekingForward = forward
            handleRemoteSkip(forward: forward)
        } else if remoteSeekingForward == forward { remoteSeekingForward = nil }
    }

    private func installRemoteCommands() {
        let commands = MPRemoteCommandCenter.shared()
        func bind(_ command: MPRemoteCommand, _ action: @escaping @MainActor (MPRemoteCommandEvent) -> Void) {
            let target = command.addTarget { event in
                Task { @MainActor in action(event) }
                return .success
            }
            remoteTargets.append((command, target))
        }
        bind(commands.playCommand) { [weak self] _ in self?.play() }
        bind(commands.pauseCommand) { [weak self] _ in self?.pause() }
        bind(commands.togglePlayPauseCommand) { [weak self] _ in
            self?.togglePlayback()
        }
        commands.skipBackwardCommand.preferredIntervals = [NSNumber(value: preferences.backwardSeconds)]
        commands.skipForwardCommand.preferredIntervals = [NSNumber(value: preferences.forwardSeconds)]
        bind(commands.skipBackwardCommand) { [weak self] _ in
            guard let self else { return }; self.skip(seconds: -Double(self.preferences.backwardSeconds))
        }
        bind(commands.skipForwardCommand) { [weak self] _ in
            guard let self else { return }; self.skip(seconds: Double(self.preferences.forwardSeconds))
        }
        commands.nextTrackCommand.isEnabled = true
        commands.previousTrackCommand.isEnabled = true
        commands.seekForwardCommand.isEnabled = true
        commands.seekBackwardCommand.isEnabled = true
        bind(commands.nextTrackCommand) { [weak self] _ in self?.handleRemoteSkip(forward: true) }
        bind(commands.previousTrackCommand) { [weak self] _ in self?.handleRemoteSkip(forward: false) }
        bind(commands.seekForwardCommand) { [weak self] event in
            guard let event = event as? MPSeekCommandEvent else { return }
            switch event.type {
            case .beginSeeking: self?.handleRemoteSeek(forward: true, began: true)
            case .endSeeking: self?.handleRemoteSeek(forward: true, began: false)
            @unknown default: break
            }
        }
        bind(commands.seekBackwardCommand) { [weak self] event in
            guard let event = event as? MPSeekCommandEvent else { return }
            switch event.type {
            case .beginSeeking: self?.handleRemoteSeek(forward: false, began: true)
            case .endSeeking: self?.handleRemoteSeek(forward: false, began: false)
            @unknown default: break
            }
        }
        bind(commands.changePlaybackPositionCommand) { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return }
            guard let self else { return }
            if CarPlaySceneDelegate.seek(to: event.positionTime, player: self) { return }
            if self.bookPositionSeconds != nil { self.seekBook(to: event.positionTime) }
            else { self.seek(to: event.positionTime) }
        }
    }

    private func installNotifications() {
        let center = NotificationCenter.default
        for name in [UIApplication.significantTimeChangeNotification, Notification.Name.NSSystemTimeZoneDidChange,
                     UIDevice.batteryStateDidChangeNotification] {
            observers.append(center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.processSleep(at: self.monotonicTimestamp)
                    self.refreshMaintenanceTimer()
                }
            })
        }
        observers.append(center.addObserver(forName: AVAudioSession.interruptionNotification,
                                            object: nil, queue: .main) { [weak self] notification in
            let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let options = notification.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
            Task { @MainActor [weak self] in
                guard let self else { return }
                if raw == AVAudioSession.InterruptionType.began.rawValue {
                    let wasPlaying = self.isPlaying
                    self.pause(reason: "interruption")
                    self.resumeAfterInterruption = wasPlaying
                } else if raw == AVAudioSession.InterruptionType.ended.rawValue {
                    if self.resumeAfterInterruption && AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume) {
                        self.play()
                    }
                    self.resumeAfterInterruption = false
                }
            }
        })
        observers.append(center.addObserver(forName: AVAudioSession.routeChangeNotification,
                                            object: nil, queue: .main) { [weak self] notification in
            let reason = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            Task { @MainActor [weak self] in
                guard let self else { return }
                if reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue { self.pause() }
                self.refreshOutputEqualizer()
            }
        })
        observers.append(center.addObserver(forName: .AVAudioEngineConfigurationChange,
                                            object: nil, queue: .main) { [weak self] notification in
            let changedEngine = notification.object as? AVAudioEngine
            Task { @MainActor [weak self] in
                guard let self, let file = self.file, let engine = self.dsp?.engine, changedEngine === engine else { return }
                self.pause()
                do { let prepared = try self.preparePlayback(file); self.configure(file, position: self.positionSeconds, prepared: prepared) }
                catch { self.errorMessage = error.localizedDescription }
            }
        })
    }
}

enum PlaybackError: LocalizedError {
    case localFilesRequired
    case emptyAudio
    var errorDescription: String? {
        switch self {
        case .localFilesRequired:
            return "Choose a downloaded or imported audio file. This import can’t play a remote link directly."
        case .emptyAudio:
            return "This file contains no playable audio."
        }
    }
}
