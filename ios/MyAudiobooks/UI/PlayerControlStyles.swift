import SwiftUI
import UIKit

struct PlayerIconButton: View {
    let symbol: String
    let label: String
    var size: CGFloat = 48
    var iconSize: CGFloat = 24
    let action: () -> Void
    var body: some View {
        Button(action: action) { Label(label, systemImage: symbol).labelStyle(.iconOnly).font(.title3)
            .frame(minWidth: max(44, size), minHeight: max(44, size)).contentShape(Rectangle()) }
            .buttonStyle(.borderless).accessibilityLabel(label)
    }
}
struct PlayerIntervalButton: View {
    let seconds: Int
    let back: Bool
    var size: CGFloat = 56
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 2) {
                Image(systemName: back ? "gobackward" : "goforward").font(.title2)
                Text("\(seconds)").font(.caption)
            }.frame(minWidth: max(44, size), minHeight: max(44, size)).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("\(back ? "Back" : "Forward") \(seconds) seconds")
    }
}
struct PlayerCoverArtwork: View {
    @Environment(\.listenerPalette) private var palette
    let title: String
    let url: String?
    var bookID: String? = nil
    @Environment(\.userCovers) private var covers
    let maximumHeight: CGFloat
    let maximumWidth: CGFloat
    let progress: Double?
    let onReady: () -> Void
    @State private var image: UIImage?
    private var ratio: CGFloat { image.map { min(2, max(0.4, $0.size.width / max(1, $0.size.height))) } ?? 0.75 }
    private var width: CGFloat { min(maximumWidth, maximumHeight * ratio) }
    var body: some View {
        ZStack(alignment: .bottomLeading) {
            ZStack {
                BookCover(title: title, elevated: true)
                if let image { Image(uiImage: image).resizable().scaledToFit() }
            }
            if let progress {
                GeometryReader { geometry in
                    ZStack(alignment: .leading) {
                        Color.black.opacity(0.32)
                        palette.primary.opacity(0.82).frame(width: geometry.size.width * min(1, max(0, progress)))
                    }
                }.frame(height: 8).accessibilityLabel("Full book progress").accessibilityValue("\(Int(min(1, max(0, progress)) * 100)) percent")
            }
        }.frame(width: width, height: width / ratio).clipShape(RoundedRectangle(cornerRadius: 10)).shadow(color: .black.opacity(0.2), radius: 12, y: 4)
            .accessibilityLabel("\(title) cover")
            .task(id: bookID.flatMap { covers?.coverURL(bookID: $0)?.absoluteString } ?? url) {
                image = nil
                defer { onReady() }
                if let bookID, covers?.coverURL(bookID: bookID) != nil {
                    let loaded = await covers?.image(bookID: bookID)
                    guard !Task.isCancelled else { return }
                    image = loaded
                    return
                }
                guard let address = BookArtworkLoader.address(url) else { return }
                do {
                    let loaded = try await BookArtworkLoader.shared.image(for: address)
                    try Task.checkCancellation(); image = loaded.image
                } catch { }
            }
    }
}

/// Native adjustable semantics, keyboard/Switch Control behavior and platform track adaptation.
struct PlayerSlider: View {
    @Binding var value: Double
    let bounds: ClosedRange<Double>
    let step: Double?
    let onEditingChanged: (Bool) -> Void
    init(value: Binding<Double>, in bounds: ClosedRange<Double>, step: Double? = nil, onEditingChanged: @escaping (Bool) -> Void = { _ in }) {
        _value = value; self.bounds = bounds; self.step = step; self.onEditingChanged = onEditingChanged
    }
    var body: some View {
        Group {
            if let step { Slider(value: $value, in: bounds, step: step, onEditingChanged: onEditingChanged) }
            else { Slider(value: $value, in: bounds, onEditingChanged: onEditingChanged) }
        }.frame(minHeight: 44)
    }
}

