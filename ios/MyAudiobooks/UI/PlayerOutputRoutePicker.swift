import SwiftUI
import AVKit

/// Uses Apple's system route UI. This is AirPlay/output selection, not Chromecast support.
struct PlayerOutputRoutePicker: UIViewRepresentable {
    @Environment(\.playerOutputControls) private var controls
    func makeUIView(context: Context) -> AVRoutePickerView {
        if let controls { return controls.audio.acquire() }
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = false
        view.accessibilityLabel = "Audio Output"
        return view
    }
    func updateUIView(_ view: AVRoutePickerView, context: Context) {
        view.tintColor = .label
        view.activeTintColor = .tintColor
    }
}
