import SwiftUI

struct LanguagePreferencesView: View {
    @Environment(\.listenerPalette) private var palette
    @Environment(LanguagePreferences.self) private var preferences
    var body: some View {
        ListenerFlow {
            Section {
                Toggle("All Languages", isOn: Binding(get: { !preferences.filter.active }, set: { preferences.setAll($0) }))
                if preferences.filter.active {
                    Toggle("Include unknown languages", isOn: Binding(get: { preferences.filter.includeUnknown }, set: { preferences.includeUnknown($0) }))
                }
            } footer: { Text("Filters search and discovery. Your saved Library is never filtered by this setting.") }
            Section("Preferred Languages") {
                ForEach(Array(DiscoveryLanguageFilter.languages.prefix(10)), id: \.code) { language in languageToggle(language) }
            }
            Section("More Languages") {
                ForEach(Array(DiscoveryLanguageFilter.languages.dropFirst(10)), id: \.code) { language in languageToggle(language) }
            }
            if let error = preferences.error { Text(error).foregroundStyle(palette.onSurfaceVariant) }
        }.navigationTitle("Languages").navigationBarTitleDisplayMode(.inline)
    }
    private func languageToggle(_ language: (code: String, name: String)) -> some View {
        Toggle(language.name, isOn: Binding(get: { preferences.filter.allowed.contains(language.code) },
                                            set: { preferences.set(language.code, enabled: $0) }))
    }
}
