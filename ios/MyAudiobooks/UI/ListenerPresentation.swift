import SwiftUI

private struct ListenerOpenPlayerKey: EnvironmentKey {
    static let defaultValue: @MainActor @Sendable () -> Void = {}
}
private struct ListenerPlayerArtworkKey: EnvironmentKey {
    static let defaultValue: PlayerSheetArtwork? = nil
}
extension EnvironmentValues {
    var listenerOpenPlayer: @MainActor @Sendable () -> Void {
        get { self[ListenerOpenPlayerKey.self] }
        set { self[ListenerOpenPlayerKey.self] = newValue }
    }
    /// Pushed browsing flows can present their own sheet over the tabs. Reuse
    /// the active recording's cover and tint there as well.
    var listenerPlayerArtwork: PlayerSheetArtwork? {
        get { self[ListenerPlayerArtworkKey.self] }
        set { self[ListenerPlayerArtworkKey.self] = newValue }
    }
}

/// Native settings and file selection keep the same page and grouped row colors as the library.
struct ListenerFlow<Content: View>: View {
    var nativeControlColors = false
    @ViewBuilder let content: () -> Content
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        Form { content().listRowBackground(palette.surface) }
            .listenerPage(nativeControlColors: nativeControlColors)
    }
}

/// Preserve native section headers, row actions, separators and list styling.
struct ListenerList<Content: View>: View {
    @ViewBuilder let content: () -> Content
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        List { content().listRowBackground(palette.surface) }
            .listenerPage()
    }
}

struct ListenerNavigationTitle: ViewModifier {
    let title: String
    @Environment(\.dismiss) private var dismiss
    func body(content: Content) -> some View {
        content.listenerPage().navigationTitle(title).navigationBarTitleDisplayMode(.inline)
    }
}
extension View {
    func listenerNavigationTitle(_ title: String) -> some View { modifier(ListenerNavigationTitle(title: title)) }
}

private struct ListenerOpenBookKey: EnvironmentKey {
    static let defaultValue: @MainActor @Sendable (LibraryBook) -> Void = { _ in }
}
extension EnvironmentValues {
    var listenerOpenBook: @MainActor @Sendable (LibraryBook) -> Void {
        get { self[ListenerOpenBookKey.self] }
        set { self[ListenerOpenBookKey.self] = newValue }
    }
}

struct ListenerSheetHeader: View {
    let title: String
    let close: () -> Void
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        HStack { Text(title).font(ListenerTypography.sans(16, weight: .semibold)); Spacer(); ListenerIconButton(symbol: "xmark", label: "Close " + title.lowercased(), action: close) }.padding(.leading, 24).padding(.trailing, 8).frame(height: 56).foregroundStyle(palette.onSurface).background(palette.background)
    }
}

private struct ListenerPreferencesKey: EnvironmentKey { static let defaultValue = UserDefaults.standard }
extension EnvironmentValues {
    var listenerPreferences: UserDefaults { get { self[ListenerPreferencesKey.self] } set { self[ListenerPreferencesKey.self] = newValue } }
}
