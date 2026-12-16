import SwiftUI

/// A still brand companion. One bounded clock exists only while a pressed shot is visible.
struct KvekkCannon: View {
    var avatar: FrogAvatar = .original
    private struct Shot: Identifiable {
        let id = UUID()
        let start: Double
        let speed: Double
        let lift: Double
        let spin: Double
        let font: Font
        let lifetime: Double
    }
    @State private var shots: [Shot] = []
    @State private var clock = 0.0
    @State private var jawStarted = 0.0
    @State private var visible = false
    @State private var pressed = false
    @State private var width: CGFloat = 360
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.listenerPalette) private var palette
    private var running: Bool { visible && scenePhase == .active && !reduceMotion && !shots.isEmpty }
    private let markSide: CGFloat = 92
    var body: some View {
        GeometryReader { geometry in
            ZStack {
                Canvas { context, size in
                    drawWords(&context, size: size)
                }.accessibilityHidden(true)
                if avatar != .original, geometry.size.width >= 260 {
                    FrogPortraitView(look: avatar, onLily: true)
                        .frame(width: 72, height: 60)
                        .position(x: geometry.size.width * 0.82, y: geometry.size.height / 2 + 20)
                        .allowsHitTesting(false)
                }
                ZStack {
                    Image("KvekkMark").resizable().scaledToFit().foregroundStyle(palette.primary)
                        .mask(CannonJawMask(upper: false))
                    Image("KvekkMark").resizable().scaledToFit().foregroundStyle(palette.primary)
                        .mask(CannonJawMask(upper: true))
                        .rotationEffect(.degrees(jawAngle), anchor: UnitPoint(x: 0.75, y: 16.0 / 44))
                }.frame(width: markSide, height: markSide)
                    .scaleEffect(x: pressed ? 1.05 : 1, y: pressed ? 0.9 : 1, anchor: .bottom)
                    .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
                    .accessibilityHidden(true)
                CannonPressTarget(pressed: $pressed, action: fire)
                    .frame(width: markSide, height: markSide)
                    .position(x: geometry.size.width / 2, y: geometry.size.height / 2)
            }.clipped()
                .onAppear { width = geometry.size.width }
                .onChange(of: geometry.size.width) { _, value in width = value }
        }.onAppear { visible = true }
            .onDisappear { visible = false; reset() }
            .onChange(of: scenePhase) { _, phase in if phase != .active { reset() } }
            .onChange(of: reduceMotion) { _, _ in reset() }
            .task(id: running) {
                guard running else { return }
                while !Task.isCancelled && running {
                    clock = Date.timeIntervalSinceReferenceDate
                    shots.removeAll { clock - $0.start >= $0.lifetime }
                    if shots.isEmpty { break }
                    try? await Task.sleep(for: .milliseconds(16))
                }
            }
            .task(id: shots.count) {
                guard visible, scenePhase == .active, reduceMotion, !shots.isEmpty else { return }
                let ids = Set(shots.map(\.id))
                try? await Task.sleep(for: .milliseconds(800))
                guard !Task.isCancelled else { return }
                shots.removeAll { ids.contains($0.id) }
            }
    }
    private func fire() {
        guard visible && scenePhase == .active else { return }
        let now = Date.timeIntervalSinceReferenceDate
        clock = now; jawStarted = now
        let fonts: [Font] = [.system(size: 22, weight: .bold), .system(size: 22, weight: .bold, design: .serif), .system(size: 22, weight: .bold, design: .monospaced), .custom("Fraunces-9ptBlack", size: 22)]
        let speed = Double.random(in: 180...240)
        // 100pt reserve includes the word's rotated bounds as its center exits left.
        let lifetime = (Double(width / 2) + 100) / speed
        shots.append(Shot(start: now, speed: speed, lift: Double.random(in: 100...155), spin: Double.random(in: -90...90), font: fonts.randomElement() ?? .body, lifetime: lifetime))
    }
    private func reset() { shots = []; pressed = false; jawStarted = 0 }
    private var jawAngle: Double {
        guard !reduceMotion, jawStarted > 0 else { return 0 }
        return max(0, 1 - max(0, clock - jawStarted) / 0.22) * 14
    }
    private func drawWords(_ context: inout GraphicsContext, size: CGSize) {
        let origin = CGPoint(x: size.width / 2, y: size.height / 2 + markSide / 2)
        for shot in shots {
            let t = max(0, clock - shot.start)
            var word = context
            word.translateBy(x: origin.x - (reduceMotion ? 82 : markSide * 0.28 + shot.speed * t), y: origin.y - markSide * 0.64 - (reduceMotion ? 0 : shot.lift * t - 180 * t * t))
            word.rotate(by: .degrees(reduceMotion ? 0 : shot.spin * t))
            let grow = reduceMotion ? 1 : min(1, 0.35 + t * 8)
            word.scaleBy(x: grow, y: grow)
            word.draw(Text("Kvekk!").font(shot.font).foregroundStyle(palette.primary), at: .zero)
        }
    }
}
/// Split the original mark along the existing diagonal mouth; no replacement artwork.
private struct CannonJawMask: Shape {
    let upper: Bool
    func path(in rect: CGRect) -> Path {
        // Original 44-unit image rectangle has origin (-22, -44).
        func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: (x + 22) / 44 * rect.width, y: (y + 44) / 44 * rect.height)
        }
        var path = Path()
        if upper {
            path.move(to: point(-30, -60)); path.addLine(to: point(30, -60))
            path.addLine(to: point(30, -21)); path.addLine(to: point(-30, -44))
        } else {
            path.move(to: point(-30, -44)); path.addLine(to: point(30, -21))
            path.addLine(to: point(30, 5)); path.addLine(to: point(-30, 5))
        }
        path.closeSubpath()
        return path
    }
}
private struct CannonPressTarget: View {
    @Binding var pressed: Bool
    let action: () -> Void
    @State private var held = false
    var body: some View {
        Color.clear.contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in
                if !held { held = true; pressed = true; action() }
            }.onEnded { _ in held = false; pressed = false })
            .accessibilityElement().accessibilityLabel("Kvekk!").accessibilityAddTraits(.isButton).accessibilityAction { action() }
            .onChange(of: pressed) { _, value in if !value { held = false } }
            .onDisappear { held = false; pressed = false }
    }
}
