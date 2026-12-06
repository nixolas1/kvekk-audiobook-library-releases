import SwiftUI
import UIKit

struct ListenerPalette {
    let background: Color
    let surface: Color
    let surfaceContainer: Color
    let surfaceContainerHigh: Color
    let primary: Color
    let tertiary: Color
    let onPrimary: Color
    let onSurface: Color
    let onSurfaceVariant: Color
    let outlineVariant: Color
    let secondaryContainer: Color
    let primaryContainer: Color
    let onPrimaryContainer: Color
    static let adaptive = Self(background: Color(uiColor: .systemBackground), surface: Color(uiColor: .secondarySystemBackground), surfaceContainer: Color(uiColor: .secondarySystemGroupedBackground), surfaceContainerHigh: Color(uiColor: .tertiarySystemGroupedBackground), primary: Color("AccentColor"), tertiary: Color("AccentColor"), onPrimary: Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .black : .white }), onSurface: .primary, onSurfaceVariant: .secondary, outlineVariant: Color(uiColor: .separator), secondaryContainer: Color(uiColor: .tertiarySystemFill), primaryContainer: Color("AccentColor").opacity(0.12), onPrimaryContainer: .primary)
    // Compatibility aliases while individual screens migrate; system traits own appearance.
    static let light = adaptive
    static let dark = adaptive
    static let black = adaptive
}
private struct ListenerPaletteKey: EnvironmentKey { static let defaultValue = ListenerPalette.light }
extension EnvironmentValues {
    var listenerPalette: ListenerPalette { get { self[ListenerPaletteKey.self] } set { self[ListenerPaletteKey.self] = newValue } }
}
extension Color {
    init(hex: UInt32) { self.init(.sRGB, red: Double((hex >> 16) & 255) / 255, green: Double((hex >> 8) & 255) / 255, blue: Double(hex & 255) / 255, opacity: 1) }
}
enum ListenerTypography {
    private static func style(_ size: CGFloat) -> Font.TextStyle {
        switch size {
        case ...12: return .caption
        case ...13: return .footnote
        case ...15: return .subheadline
        case ...17: return .body
        case ...20: return .title3
        case ...22: return .title2
        case ...28: return .title
        default: return .largeTitle
        }
    }
    static func sans(_ size: CGFloat, weight: Font.Weight = .regular) -> Font { .system(style(size)).weight(weight) }
    static func serif(_ size: CGFloat, weight: Font.Weight = .regular) -> Font { .system(style(size)).weight(weight) }
    static let headlineSmall = sans(24, weight: .semibold)
    static let titleLarge = serif(22)
    static let titleMedium = serif(16, weight: .medium)
    static let titleSmall = serif(14, weight: .medium)
    static let bodyMedium = Font.body
    static let bodySmall = sans(12)
    static let labelLarge = sans(14, weight: .medium)
}
struct ListenerChip: View {
    let title: String
    var selected = false
    let action: () -> Void
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        Button(action: action) {
            HStack { if selected { Image(systemName: "checkmark") }; Text(title) }.font(.subheadline).frame(minHeight: 44).contentShape(Rectangle())
        }.buttonStyle(.bordered).accessibilityAddTraits(selected ? [.isSelected] : [])

    }
}
struct ListenerTopBar<Actions: View>: View {
    let title: String
    var back: (() -> Void)? = nil
    @ViewBuilder let actions: () -> Actions
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        HStack(spacing: 8) {
            if let back { Button(action: back) { Label("Back", systemImage: "chevron.backward").labelStyle(.iconOnly).frame(width: 48, height: 48).contentShape(Rectangle()) }.buttonStyle(.borderless) }
            Text(title).font(ListenerTypography.headlineSmall).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            actions()
        }.padding(.leading, back == nil ? 24 : 4).padding(.trailing, 12).frame(minHeight: 44).foregroundStyle(palette.onSurface)
    }
}
struct ListenerIconButton: View {
    let symbol: String
    let label: String
    let action: () -> Void
    var body: some View { Button(action: action) { Image(systemName: symbol).font(.title3).frame(width: 48, height: 48).contentShape(Rectangle()) }.buttonStyle(.borderless).accessibilityLabel(label) }
}
struct ListenerPageStyle: ViewModifier {
    @Environment(\.listenerPalette) private var palette
    func body(content: Content) -> some View { content.font(.body).scrollContentBackground(.hidden) }
}
extension View { func listenerPage() -> some View { modifier(ListenerPageStyle()) } }

struct ListenerSearchField: View {
    @Binding var text: String
    let placeholder: String
    let submit: () -> Void
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "magnifyingglass").font(.body).accessibilityHidden(true).foregroundStyle(palette.onSurfaceVariant)
            TextField(placeholder, text: $text).font(.body).textFieldStyle(.plain).submitLabel(.search).onSubmit(submit)
            if !text.isEmpty { Button { text = "" } label: { Label("Clear Search", systemImage: "xmark.circle.fill").labelStyle(.iconOnly).frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.borderless) }
        }.padding(.horizontal, 16).frame(minHeight: 44).overlay { RoundedRectangle(cornerRadius: 12).stroke(palette.outlineVariant, lineWidth: 1) }
    }
}
struct ListenerEmptyShelf: View {
    let action: () -> Void
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .bottom, spacing: 6) {
                RoundedRectangle(cornerRadius: 3).fill(palette.primary).frame(width: 22, height: 68)
                RoundedRectangle(cornerRadius: 3).fill(palette.onSurfaceVariant).frame(width: 22, height: 82)
                RoundedRectangle(cornerRadius: 3).fill(Color(hex: 0xD6AB69)).frame(width: 22, height: 58)
                RoundedRectangle(cornerRadius: 3).fill(palette.onSurface).frame(width: 22, height: 74)
            }.frame(height: 80, alignment: .bottom).padding(.bottom, 20)
            Text("Find your first listen").font(ListenerTypography.serif(25))
            Text("Books you download appear here, ready to play.").font(ListenerTypography.sans(14)).foregroundStyle(palette.onSurfaceVariant).padding(.top, 12).padding(.bottom, 24)
            Button("Browse Books", action: action).buttonStyle(.borderedProminent).controlSize(.large).foregroundStyle(palette.onPrimary).frame(minHeight: 44).contentShape(Rectangle())
        }.frame(maxWidth: .infinity).padding(28)
    }
}
struct ListenerFilledButtonStyle: ButtonStyle {
    @Environment(\.listenerPalette) private var palette
    func makeBody(configuration: Configuration) -> some View { configuration.label.font(ListenerTypography.sans(14, weight: .medium)).foregroundStyle(palette.onPrimary).padding(.horizontal, 24).padding(.vertical, 14).background(palette.primary.opacity(configuration.isPressed ? 0.8 : 1), in: Capsule()) }
}

/// Preserve action order while allowing text and controls to grow at accessibility sizes.
struct ListenerAdaptiveRow<Content: View>: View {
    var verticalAlignment: VerticalAlignment = .center
    @ViewBuilder let content: () -> Content
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    var body: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12))
            : AnyLayout(HStackLayout(alignment: verticalAlignment, spacing: 12))
        layout { content() }
    }
}
