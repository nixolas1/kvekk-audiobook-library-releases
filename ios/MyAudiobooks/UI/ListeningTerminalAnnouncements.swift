import SwiftUI

/// Only operation identity and terminal summaries participate in observation. Byte counts,
/// playback position and peer/progress updates never become announcement events.
struct ListeningTerminalEvent: Equatable {
    let operation: String
    let message: String?
    let recordID: String
    let active: Bool
    init(operation: String, message: String?, recordID: String? = nil, active: Bool = true) {
        self.operation = operation; self.message = message
        self.recordID = recordID ?? operation; self.active = active
    }
}

/// Mounting history stays silent. A visible known record may complete a new retry
/// synchronously, without SwiftUI rendering its intermediate active state.
@MainActor final class ListeningTerminalObserver {
    private let announcer: TerminalAccessibilityAnnouncer
    private var recordID: String?
    private var operation: String?
    private var token: UUID?
    init(announcer: TerminalAccessibilityAnnouncer? = nil) { self.announcer = announcer ?? TerminalAccessibilityAnnouncer() }
    func cancel() { announcer.cancel(); recordID = nil; operation = nil; token = nil }
    func observe(_ event: ListeningTerminalEvent?, visible: Bool, baseline: Bool = false) {
        guard visible, let event else { cancel(); return }
        if baseline { cancel() }
        let knownRecord = recordID == event.recordID
        let newOperation = operation != event.operation
        if !knownRecord || newOperation {
            announcer.cancel(); token = nil
            recordID = event.recordID; operation = event.operation
            // A terminal for an unseen record is history. A changed generation of a
            // visible existing record is a current operation, even if its active
            // frame coalesced with a synchronous persistence/validation failure.
            if let message = event.message {
                if knownRecord && newOperation {
                    announcer.finish(announcer.begin(), message: message, visible: true)
                }
                return
            }
        }
        guard event.active else { announcer.cancel(); token = nil; return }
        if event.message == nil && token == nil { token = announcer.begin() }
        if let message = event.message, let token {
            announcer.finish(token, message: message, visible: true)
            self.token = nil
        }
    }
}
private struct ListeningTerminalAnnouncement: ViewModifier {
    let event: ListeningTerminalEvent?
    var enabled: Bool
    @Environment(\.scenePhase) private var scenePhase
    @State private var visible = false
    @State private var observer = ListeningTerminalObserver()
    private var isVisible: Bool { visible && enabled && scenePhase == .active }
    func body(content: Content) -> some View {
        content.onAppear { visible = true; observer.observe(event, visible: isVisible, baseline: true) }
            .onDisappear { visible = false; observer.cancel() }
            .onChange(of: event) { _, value in observer.observe(value, visible: isVisible) }
            .onChange(of: enabled) { _, _ in observer.observe(event, visible: isVisible, baseline: true) }
            .onChange(of: scenePhase) { _, _ in observer.observe(event, visible: isVisible, baseline: true) }
    }
}
extension View {
    func listeningTerminalAnnouncement(_ event: ListeningTerminalEvent?, enabled: Bool = true) -> some View {
        modifier(ListeningTerminalAnnouncement(event: event, enabled: enabled))
    }
}

extension DownloadJob {
    var listeningTerminalEvent: ListeningTerminalEvent? {
        return ListeningTerminalEvent(operation: id + ":" + generation,
            message: state == .ready ? "\(title). Download ready to play." : state == .failed ? "\(title). Download couldn’t finish. Open the transfer to review the error and try again." : nil, recordID: id, active: state.isActive || state == .queued || state == .ready || state == .failed)
    }
}
extension NativeTorrentJob {
    var listeningTerminalEvent: ListeningTerminalEvent? {
        return ListeningTerminalEvent(operation: id + ":" + generation.uuidString,
            message: state == .ready ? "\(title). Download ready to play." : state == .failed ? "\(title). Torrent couldn’t finish. Open the transfer to review the error and try again." : nil, recordID: id, active: state.isActive || state == .queued || state == .choosing || state == .ready || state == .failed)
    }
}

extension TorBoxDraft {
    var listeningTerminalEvent: ListeningTerminalEvent? {
        return ListeningTerminalEvent(operation: id + ":" + generation.uuidString,
            message: state == .queued ? "\(title). Added to Downloads." : state == .failed ? "\(title). Cloud transfer needs attention. Open the transfer to review the error and try again." : nil, recordID: id, active: state != .cancelled)
    }
}
