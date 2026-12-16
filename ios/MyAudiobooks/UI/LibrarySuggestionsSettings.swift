import SwiftUI

enum LibrarySuggestionsPreference {
    // Inherit the app's defaultAppStorage, including the isolated suite for each QA library.
    static let key = "library.suggestions"
    static let defaultValue = false
}

struct LibrarySuggestionsSettings: View {
    @AppStorage(LibrarySuggestionsPreference.key) private var enabled = LibrarySuggestionsPreference.defaultValue
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        Form {
            Section {
                Toggle("Library suggestions", isOn: $enabled)
                    .accessibilityIdentifier("librarySuggestions.enabled")
            } footer: {
                Text("Tap the sparkle in Library to find your next listen or build a list from books you’ve saved. Turning suggestions off keeps your saved lists.")
                    .foregroundStyle(palette.onSurfaceVariant)
            }
            .listRowBackground(palette.surface)
            Section {
                Text("Picks use your library, listening progress and follows. Your searches and suggestions stay on this device.")
                if enabled && scenePhase == .active {
                    Text(modelStatus).foregroundStyle(palette.onSurfaceVariant)
                }
            } header: {
                Text("On this device").foregroundStyle(palette.onSurfaceVariant)
            }
            .listRowBackground(palette.surface)
        }
        .listenerPage()
        .navigationTitle("Library suggestions")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var modelStatus: String {
        switch LibrarySuggestionModel.status {
        case .ready:
            return "Apple Intelligence can match your mood to short book descriptions or summarize a description you choose. If it can’t respond, you’ll see keyword matches or the original description."
        case .disabled:
            return "Turn on Apple Intelligence in iPhone Settings for mood matches and summaries. Picks and keyword lists work without it."
        case .preparing:
            return "Apple Intelligence is getting ready. Picks and keyword lists are available now."
        case .unsupportedLanguage:
            return "Apple Intelligence doesn’t support this language here. Picks and keyword lists still work."
        case .unavailable:
            return "Picks and keyword lists work offline. Mood matches and summaries need Apple Intelligence on this device."
        }
    }
}
