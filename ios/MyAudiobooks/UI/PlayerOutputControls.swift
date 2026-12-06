import SwiftUI
import AVKit
import GoogleCast

/// A control is reused only after its old hosting hierarchy releases it.
@MainActor final class RetainedPlayerControl<Control: UIView> {
    private var retained: Control?
    private let make: () -> Control
    init(make: @escaping () -> Control) { self.make = make }
    var isPrepared: Bool { retained != nil }
    func prepare() { if retained == nil { retained = make() } }
    func acquire() -> Control {
        prepare()
        guard let retained else { return make() }
        // Rapid presentation changes must never steal a view from a live toolbar.
        return retained.superview == nil ? retained : make()
    }
}

/// Two native controls, bounded to one RootView lifetime, with no discovery or playback action.
@MainActor final class PlayerOutputControls {
    let cast = RetainedPlayerControl<GCKUICastButton> {
        CastSessionController.configure()
        let button = GCKUICastButton(frame: .zero)
        button.accessibilityLabel = "Google Cast"
        return button
    }
    let audio = RetainedPlayerControl<AVRoutePickerView> {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = false
        view.accessibilityLabel = "Audio Output"
        return view
    }
    var isPrepared: Bool { cast.isPrepared && audio.isPrepared }
    func prepare() { cast.prepare(); audio.prepare() }
}

private struct PlayerOutputControlsKey: EnvironmentKey {
    static let defaultValue: PlayerOutputControls? = nil
}
extension EnvironmentValues {
    var playerOutputControls: PlayerOutputControls? {
        get { self[PlayerOutputControlsKey.self] }
        set { self[PlayerOutputControlsKey.self] = newValue }
    }
}

/// Queue preparation after the mini player is attached, rather than in book-load or tap handlers.
struct PlayerOutputControlPreparation: UIViewRepresentable {
    let controls: PlayerOutputControls
    let isPlayerVisible: () -> Bool
    func makeUIView(context: Context) -> PreparationView { PreparationView() }
    func updateUIView(_ view: PreparationView, context: Context) {
        guard !controls.isPrepared else { view.prepare = nil; return }
        view.prepare = { [weak controls] in
            guard !isPlayerVisible() else { return }
            controls?.prepare()
        }
        view.enqueueIfMounted()
    }
    final class PreparationView: UIView {
        var prepare: (() -> Void)?
        private var queued = false
        override func didMoveToWindow() { super.didMoveToWindow(); enqueueIfMounted() }
        func enqueueIfMounted() {
            guard window != nil, prepare != nil, !queued else { return }
            queued = true
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.queued = false
                guard self.window != nil else { return }
                self.prepare?()
            }
        }
    }
}
