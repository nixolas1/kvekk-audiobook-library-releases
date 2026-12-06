import SwiftUI

struct ReleaseAgendaView: View {
    @Environment(ReleaseAgendaStore.self) private var releases
    @Bindable var catalog: SourceCatalog
    @Bindable var library: LibraryStore
    var initialKey: String? = nil
    @State private var tab = "upcoming"
    @State private var month = "all"
    @State private var selected: SourceBook?
    private var today: ReleaseDay { ReleaseDay.today() }
    private var entries: [ReleaseObservation] {
        releases.state.entries.filter { !releases.state.hidden.contains($0.key) && (tab == "upcoming" ? ($0.day.map { $0 > today } ?? true) : ($0.day.map { $0 <= today } ?? false)) && (month == "all" || $0.date?.hasPrefix(month) == true) }.sorted {
            if $0.date != $1.date { return tab == "upcoming" ? ($0.date ?? "9999") < ($1.date ?? "9999") : ($0.date ?? "") > ($1.date ?? "") }
            return $0.book.title < $1.book.title
        }
    }
    private var sections: [String] {
        let values = Array(Set(entries.dropFirst().map { $0.date ?? "Date Unknown" })).sorted()
        return tab == "upcoming" ? values : values.reversed()
    }
    var body: some View {
        List {
            Section {
                Picker("Releases", selection: $tab) { Text("Upcoming").tag("upcoming"); Text("Released").tag("released") }.pickerStyle(.segmented)
                Picker("Month", selection: $month) {
                    Text("All Dates").tag("all")
                    ForEach(Array(Set(releases.state.entries.compactMap { entry in [.day, .month].contains(entry.precision) ? entry.date.map { String($0.prefix(7)) } : nil })).sorted(), id: \.self) { Text($0).tag($0) }
                }.pickerStyle(.menu)
                Button("Today", systemImage: "calendar") { tab = "released"; month = String(today.text.prefix(7)) }
                Text("Recording dates from your selected Audible marketplace. Dates do not guarantee availability.").font(.footnote).foregroundStyle(.secondary)
                if let initialKey, !releases.state.entries.contains(where: { $0.key == initialKey }) { Text("This recording is outside your current sources or marketplace. Your saved release choices are kept.").font(.footnote).foregroundStyle(.secondary) }
                if releases.state.reminders.count > 60 { Text("The nearest 60 reminders can be scheduled at once. All your choices remain saved in the agenda.").font(.footnote).foregroundStyle(.secondary) }
                if releases.permissionDenied { Text("Notifications are off in system settings. Your reminder choices are kept here.").font(.footnote).foregroundStyle(.secondary) }
            }
            if let first = entries.first {
                Section("Featured") { releaseRow(first, featured: true) }
            }
            ForEach(sections, id: \.self) { date in
                Section(date) { ForEach(entries.dropFirst().filter { ($0.date ?? "Date Unknown") == date }) { releaseRow($0) } }
            }
            if entries.isEmpty { ContentUnavailableView("No Observed Releases", systemImage: "calendar", description: Text("Follow authors or series and refresh discovery. Unread saved books alone don’t create release interests.")) }
            if !releases.state.suspended.isEmpty { Section { Text("\(releases.state.suspended.count) saved observations are suspended outside your current sources or marketplace.").font(.footnote).foregroundStyle(.secondary) } }
        }.navigationTitle("Releases").navigationBarTitleDisplayMode(.inline)
        .task { if let initialKey, let entry = releases.state.entries.first(where: { $0.key == initialKey }) { selected = entry.book } }
        .navigationDestination(item: $selected) { book in SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library) }
        .alert("Release Reminder", isPresented: Binding(get: { releases.error != nil }, set: { if !$0 { releases.clearError() } })) { Button("OK") { releases.clearError() } } message: { Text(releases.error ?? "") }
    }
    private func releaseRow(_ entry: ReleaseObservation, featured: Bool = false) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Button { selected = entry.book } label: {
                HStack(alignment: .top, spacing: 12) {
                    BookArtwork(title: entry.book.title, coverURL: entry.book.coverURL).frame(width: featured ? 88 : 48, height: featured ? 120 : 68)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(entry.book.title).font(featured ? .headline : .body).foregroundStyle(.primary)
                        Text(entry.book.author).font(.caption).foregroundStyle(.secondary)
                        Text(entry.precision == .removed ? "Date No Longer Announced" : entry.date ?? "Date Unknown").font(.caption).foregroundStyle(.secondary)
                        Text(entry.reason).font(.caption).foregroundStyle(.secondary)
                        if entry.day.map({ $0 <= today }) == true && !entry.available { Text("Scheduled date passed · availability not confirmed").font(.caption).foregroundStyle(.secondary) }
                    }
                }.frame(maxWidth: .infinity, minHeight: 68, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
            Button {
                Task { await releases.setReminder(key: entry.key, enabled: !releases.state.reminders.contains(entry.key)) }
            } label: { Image(systemName: releases.state.reminders.contains(entry.key) ? "bell.fill" : "bell").frame(width: 44, height: 44).contentShape(Rectangle()) }
                .buttonStyle(.borderless).disabled(entry.day.map { $0 >= today } != true)
                .accessibilityLabel((releases.state.reminders.contains(entry.key) ? "Remove Reminder for " : "Remind Me about ") + entry.book.title)
        }
    }
}
struct ReleaseDaySheet: View {
    let entries: [ReleaseObservation]
    let open: (ReleaseObservation) -> Void
    let done: () -> Void
    var body: some View {
        NavigationStack {
            List(entries) { entry in
                Button { open(entry) } label: { VStack(alignment: .leading, spacing: 6) { Text(entry.book.title).foregroundStyle(.primary); Text(entry.book.author).font(.subheadline).foregroundStyle(.secondary); Text("Scheduled recording date · check listening sources").font(.caption).foregroundStyle(.secondary) }.frame(minHeight: 44).contentShape(Rectangle()) }.buttonStyle(.plain)
            }.navigationTitle("New Recording Dates").navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: done) } }
        }
    }
}
