import Accessibility
import Foundation
import Observation
import UIKit

/// Terminal summaries only. Native alerts announce themselves; progress changes do not
/// belong here. A new operation or disappearing view invalidates every older completion.
@MainActor @Observable final class TerminalAccessibilityAnnouncer {
    private var current: UUID?
    private let isForeground: @MainActor () -> Bool
    private let poster: @MainActor (String) -> Void

    init(isForeground: @escaping @MainActor () -> Bool = { UIApplication.shared.applicationState == .active },
         poster: @escaping @MainActor (String) -> Void = { AccessibilityNotification.Announcement($0).post() }) {
        self.isForeground = isForeground
        self.poster = poster
    }
    @discardableResult func begin() -> UUID {
        let id = UUID(); current = id; return id
    }
    func finish(_ id: UUID, message: String, visible: Bool) {
        guard current == id else { return }
        current = nil
        guard visible, isForeground(), !message.isEmpty else { return }
        poster(message)
    }
    func cancel() { current = nil }
}
