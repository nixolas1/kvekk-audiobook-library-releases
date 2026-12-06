import SwiftUI

struct NearestReleasePreview: View {
    @Environment(ReleaseAgendaStore.self) private var agenda
    @Environment(LanguagePreferences.self) private var languages
    let catalog: SourceCatalog
    let library: LibraryStore
    @State private var active = false
    @State private var selected: SourceBook?
    private var entry: ReleaseObservation? {
        let today = ReleaseDay.today()
        return agenda.state.entries.filter { !agenda.state.hidden.contains($0.key) && languages.filter.accepts($0.book) && $0.day.map { $0 >= today } == true && !$0.available }.min { $0.day! < $1.day! }
    }
    var body: some View {
        if let entry {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .top, spacing: 16) {
                    BookArtwork(title: entry.book.title, coverURL: entry.book.coverURL).frame(width: 96, height: 112)
                    VStack(alignment: .leading, spacing: 8) {
                        Button { selected = entry.book } label: { HStack(alignment: .top) { Text(entry.book.title).font(.headline).foregroundStyle(.primary); Image(systemName: "chevron.right") }.frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.plain)
                        Text(entry.date ?? "Date Unknown").font(.title3.weight(.semibold))
                        Text("Scheduled recording date").font(.caption).foregroundStyle(.secondary)
                    }
                    Menu("Release Options", systemImage: "ellipsis") { Button("Hide Release", systemImage: "eye.slash") { agenda.hide(entry.key) } }
                }
                HStack {
                    if let day = entry.day, let date = day.date(), let today = ReleaseDay.today().date() {
                        let days = ReleaseDay.localCalendar.dateComponents([.day], from: today, to: date).day ?? 0
                        Text(days == 0 ? "Scheduled Today" : days == 1 ? "1 Day to Go" : "\(days) Days to Go").font(.subheadline)
                    }
                    Spacer()
                    Button { Task { await agenda.setReminder(key: entry.key, enabled: !agenda.state.reminders.contains(entry.key)) } } label: {
                        Image(systemName: agenda.state.reminders.contains(entry.key) ? "bell.fill" : "bell").frame(width: 48, height: 48).contentShape(Rectangle())
                    }.buttonStyle(.bordered).accessibilityLabel("Release Reminder for " + entry.book.title)
                    NavigationLink("See Agenda") { ReleaseAgendaView(catalog: catalog, library: library) }.frame(minHeight: 44)
                }
                if agenda.permissionDenied { Text("Notifications are off. Your reminder choice is saved.").font(.caption).foregroundStyle(.secondary) }
            }.padding(16).background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 16)).padding(.horizontal, 20)
            .onAppear { active = true }.onDisappear { active = false }
            .alert("Release Reminder", isPresented: Binding(get: { active && agenda.error != nil }, set: { if !$0 { agenda.clearError() } })) { Button("OK") { agenda.clearError() } } message: { Text(agenda.error ?? "") }
            .navigationDestination(item: $selected) { book in SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library) }
        }
    }
}
