import SwiftUI

private struct ListenerOpenPlayerKey: EnvironmentKey {
    static let defaultValue: @MainActor @Sendable () -> Void = {}
}
extension EnvironmentValues {
    var listenerOpenPlayer: @MainActor @Sendable () -> Void {
        get { self[ListenerOpenPlayerKey.self] }
        set { self[ListenerOpenPlayerKey.self] = newValue }
    }
}

/// Native grouped form for source configuration and scoped file-selection tasks.
struct ListenerFlow<Content: View>: View {
    @ViewBuilder let content: () -> Content
    var body: some View {
        Form { content() }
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
