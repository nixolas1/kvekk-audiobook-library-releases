import SwiftUI
import AVFoundation
import Observation

/// Samples are deliberately separate from the library player, download queue, and listening history.
@MainActor @Observable final class BookSamplePlayer: NSObject, AVAudioPlayerDelegate {
    enum State: Equatable {
        case stopped, loading, playing, paused, failed
        var label: String {
            switch self {
            case .stopped: "Play sample"
            case .loading: "Cancel sample"
            case .playing: "Pause sample"
            case .paused: "Resume sample"
            case .failed: "Retry sample"
            }
        }
    }
    private(set) var state = State.stopped
    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var loading: Task<Void, Never>?
    @ObservationIgnored private var generation = UUID()
    @ObservationIgnored private let transport: any SourceTransport

    init(transport: any SourceTransport = URLSessionSourceTransport(accept: "audio/*")) {
        self.transport = transport
        super.init()
    }
    var remaining: String? {
        guard let player, player.duration.isFinite, player.currentTime.isFinite,
              player.duration > 0, player.duration < 86_400 else { return nil }
        let left = Int(ceil(max(0, player.duration - player.currentTime)))
        return String(format: "%d:%02d", left / 60, left % 60)
    }
    func toggle(_ recording: SourceBook, pauseBook: @escaping @MainActor () -> Void) {
        switch state {
        case .loading: stop()
        case .playing: player?.pause(); state = .paused
        case .paused:
            pauseBook()
            if player?.play() == true { state = .playing } else { stop(.failed) }
        case .stopped, .failed:
            guard let url = recording.validatedSample, let host = url.host else { stop(.failed); return }
            stop(.loading)
            let token = generation, transport = transport
            loading = Task { [weak self] in
                do {
                    let data = try await transport.fetch(url, hosts: [host])
                    guard !Task.isCancelled, let self, self.generation == token else { return }
                    let player = try AVAudioPlayer(data: data)
                    guard player.prepareToPlay() else { self.stop(.failed); return }
                    player.delegate = self
                    pauseBook()
                    guard player.play() else { self.stop(.failed); return }
                    self.player = player
                    self.state = .playing
                    self.loading = nil
                } catch {
                    guard let self, !Task.isCancelled, self.generation == token else { return }
                    self.stop(.failed)
                }
            }
        }
    }
    func stop(_ next: State = .stopped) {
        generation = UUID()
        loading?.cancel()
        loading = nil
        player?.stop()
        player = nil
        state = next
    }
    nonisolated func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        Task { @MainActor [weak self] in
            guard let self, self.player === player else { return }
            self.stop(flag ? .stopped : .failed)
        }
    }
    nonisolated func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        Task { @MainActor [weak self] in
            guard let self, self.player === player else { return }
            self.stop(.failed)
        }
    }
}

struct BookSampleView: View {
    let choices: [SourceBook]
    let catalog: SourceCatalog
    let player: PlaybackService
    @Environment(\.scenePhase) private var scenePhase
    @State private var sample = BookSamplePlayer()
    @State private var selectedID: String?
    private var selected: SourceBook? { choices.first { $0.recordingID == selectedID } ?? choices.first }
    var body: some View {
        if let selected {
            HStack(spacing: 8) {
                Button {
                    sample.toggle(selected) { if player.isPlaying { player.pause() } }
                } label: {
                    HStack(spacing: 6) {
                        if sample.state == .loading { ProgressView().controlSize(.small) }
                        else { Image(systemName: sample.state == .playing ? "pause.fill" : "play.fill") }
                        Text(sample.state.label)
                        if sample.state == .playing || sample.state == .paused {
                            TimelineView(.periodic(from: .now, by: 1)) { _ in
                                if let remaining = sample.remaining { Text(remaining).monospacedDigit() }
                            }
                        }
                    }.padding(.horizontal, 12).frame(minHeight: 44).contentShape(Capsule())
                }
                .buttonStyle(.plain).foregroundStyle(.tint).overlay(Capsule().stroke(.tint))
                .accessibilityValue(label(selected))
                if choices.count > 1 {
                    Menu {
                        ForEach(choices, id: \.recordingID) { recording in
                            Button {
                                selectedID = recording.recordingID
                            } label: {
                                if recording.recordingID == selected.recordingID { Label(label(recording), systemImage: "checkmark") }
                                else { Text(label(recording)) }
                            }
                        }
                    } label: {
                        Image(systemName: "chevron.down").frame(width: 44, height: 44).contentShape(Rectangle())
                    }.accessibilityLabel("Choose sample recording").accessibilityValue(label(selected))
                }
            }
            .onChange(of: selected.recordingID + (selected.sampleURL ?? "")) { _, _ in sample.stop() }
            .onChange(of: player.isPlaying) { _, playing in if playing { sample.stop() } }
            .onChange(of: scenePhase) { _, phase in if phase != .active { sample.stop() } }
            .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.interruptionNotification)) { _ in sample.stop() }
            .onReceive(NotificationCenter.default.publisher(for: AVAudioSession.routeChangeNotification)) { note in
                if note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue { sample.stop() }
            }
            .onDisappear { sample.stop() }
        }
    }
    private func label(_ recording: SourceBook) -> String {
        [catalog.package(recording.sourceID)?.name ?? recording.sourceID, recording.narrator,
         recording.durationSeconds > 0 ? durationLabel(recording.durationSeconds) : nil]
            .compactMap { $0 }.joined(separator: " · ")
    }
}
