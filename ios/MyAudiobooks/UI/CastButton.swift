import SwiftUI
import GoogleCast

struct CastButton: UIViewRepresentable {
    @Environment(\.playerOutputControls) private var controls
    func makeUIView(context:Context)->GCKUICastButton {
        if let controls { return controls.cast.acquire() }
        CastSessionController.configure()
        let button=GCKUICastButton(frame:.zero)
        button.accessibilityLabel="Google Cast"
        return button
    }
    func updateUIView(_ button:GCKUICastButton,context:Context){button.tintColor = .label}
}

private struct CastControllerKey: EnvironmentKey { static let defaultValue: CastSessionController? = nil }
extension EnvironmentValues {
    var castController: CastSessionController? { get { self[CastControllerKey.self] } set { self[CastControllerKey.self] = newValue } }
}
