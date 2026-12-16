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
    var onSurfaceVariant: Color
    var outlineVariant: Color
    let secondaryContainer: Color
    let primaryContainer: Color
    let onPrimaryContainer: Color
    let isOLED: Bool
    var compactPlayerFill: Color { isOLED ? Color(hex: 0x1B1511) : surfaceContainer }

    func playerTintOpacity(enabled: Bool, expansion: CGFloat, contrast: ColorSchemeContrast) -> Double {
        guard enabled, !isOLED, contrast != .increased else { return 0 }
        return 0.38 * Double(min(1, max(0, expansion)))
    }

    static let light = Self(
        background: Color(hex: 0xF6EBDD), surface: Color(hex: 0xFFF8EF),
        surfaceContainer: Color(hex: 0xF0E4D3), surfaceContainerHigh: Color(hex: 0xEADBC6),
        primary: Color(hex: 0x9A4C1F), tertiary: Color(hex: 0x786017), onPrimary: Color(hex: 0xFFF8EF),
        onSurface: Color(hex: 0x38281F), onSurfaceVariant: Color(hex: 0x715B4C), outlineVariant: Color(hex: 0xD1BEA8),
        secondaryContainer: Color(hex: 0xECDCC9), primaryContainer: Color(hex: 0xF3D7BD),
        onPrimaryContainer: Color(hex: 0x51270F), isOLED: false
    )
    static let dark = walnut(oled: false)
    static let black = walnut(oled: true)

    private static func walnut(oled: Bool) -> Self {
        Self(background: oled ? .black : Color(hex: 0x241C17), surface: oled ? .black : Color(hex: 0x241C17),
             surfaceContainer: oled ? .black : Color(hex: 0x30261E),
             surfaceContainerHigh: oled ? .black : Color(hex: 0x392D23),
             primary: Color(hex: 0xF1B278), tertiary: Color(hex: 0xDDC183), onPrimary: Color(hex: 0x40220F),
             onSurface: Color(hex: 0xF2E4D2), onSurfaceVariant: Color(hex: 0xC8AF98), outlineVariant: Color(hex: 0x604B3B),
             secondaryContainer: Color(hex: 0x514034), primaryContainer: Color(hex: 0x654124),
             onPrimaryContainer: Color(hex: 0xFFE4C8), isOLED: oled)
    }
}

enum ListenerAppearance: String, CaseIterable {
    case system, light, dark, black
    static let key = "appearance"
    static let gradientKey = "playerArtworkGradient"
    static let defaultGradient = true

    var label: String {
        switch self {
        case .system: "System"
        case .light: "Light"
        case .dark: "Dark"
        case .black: "Pure black (OLED)"
        }
    }

    var scheme: ColorScheme? {
        switch self {
        case .system: nil
        case .light: .light
        case .dark, .black: .dark
        }
    }

    func resolved(nighttimeBlackActive: Bool) -> Self { nighttimeBlackActive ? .black : self }

    func palette(system: ColorScheme, contrast: ColorSchemeContrast) -> ListenerPalette {
        var palette: ListenerPalette
        switch self {
        case .system: palette = system == .dark ? .dark : .light
        case .light: palette = .light
        case .dark: palette = .dark
        case .black: palette = .black
        }
        if contrast == .increased {
            palette.outlineVariant = palette.onSurfaceVariant
            palette.onSurfaceVariant = palette.onSurface
        }
        return palette
    }
}

struct ListenerAppearancePicker: View {
    @AppStorage(ListenerAppearance.key) private var appearance = ListenerAppearance.system
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var choosing = false

    var body: some View {
        Button { choosing = true } label: {
            ListenerAdaptiveRow {
                Text("Appearance").foregroundStyle(palette.onSurface)
                if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: 0) }
                HStack(spacing: 6) {
                    Text(appearance.label)
                    Image(systemName: "chevron.up.chevron.down").font(.caption).accessibilityHidden(true)
                }.foregroundStyle(palette.primary)
            }
            .font(.body)
            .lineLimit(nil)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Appearance")
        .accessibilityValue(appearance.label)
        .confirmationDialog("Appearance", isPresented: $choosing, titleVisibility: .visible) {
            ForEach(ListenerAppearance.allCases, id: \.self) { choice in
                Button(choice.label) { appearance = choice }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("\(appearance.label) selected")
        }
    }
}

struct PlayerAppearanceControls: View {
    @AppStorage(ListenerAppearance.gradientKey) private var gradient = ListenerAppearance.defaultGradient
    @Environment(\.listenerPalette) private var palette
    @Environment(\.colorSchemeContrast) private var contrast

    var body: some View {
        Toggle(isOn: $gradient) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Use cover colors in player")
                if gradient && (palette.isOLED || contrast == .increased) {
                    Text(palette.isOLED ? "Pure black keeps the background solid." : "Increase Contrast keeps the background solid.")
                        .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
                }
            }
        }
        .accessibilityHint("Blends the cover into the player background.")
        .accessibilityIdentifier("player-artwork-gradient")
    }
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
    static func serif(_ size: CGFloat, weight: Font.Weight = .regular) -> Font { .system(style(size), design: .serif).weight(weight) }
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
    let nativeControlColors: Bool
    @Environment(\.listenerPalette) private var palette
    @ViewBuilder
    func body(content: Content) -> some View {
        let page = content.font(.body)
            .scrollContentBackground(.hidden)
            .background { palette.background.ignoresSafeArea() }
        // A native Stepper uses the page's secondary foreground for its entire
        // track. Keep semantic fills on forms that use these controls.
        if nativeControlColors { page }
        else { page.foregroundStyle(palette.onSurface, palette.onSurfaceVariant) }
    }
}
private struct ListenerProminentStyle: ViewModifier {
    @Environment(\.listenerPalette) private var palette

    func body(content: Content) -> some View {
        // A parent page can supply a foreground that overrides the system button label.
        content.buttonStyle(.borderedProminent)
            .tint(palette.primary)
            .foregroundStyle(palette.onPrimary)
    }
}

extension View {
    func listenerPage(nativeControlColors: Bool = false) -> some View {
        modifier(ListenerPageStyle(nativeControlColors: nativeControlColors))
    }
    func listenerProminent() -> some View { modifier(ListenerProminentStyle()) }
}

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
    let importAudio: () -> Void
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
            Button("Browse Books", action: action).listenerProminent().controlSize(.large).frame(minHeight: 44).contentShape(Rectangle())
            Button("Import Audio Files", action: importAudio)
                .buttonStyle(.borderless).foregroundStyle(palette.primary)
                .frame(minHeight: 44).padding(.top, 4)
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
