import SwiftUI

struct ReleaseAgendaView: View {
    @Environment(ReleaseAgendaStore.self) private var releases
    @Environment(LanguagePreferences.self) private var languages
    @Bindable var catalog: SourceCatalog
    @Bindable var library: LibraryStore
    var initialKey: String? = nil
    @State private var released = false
    @State private var month: String?
    @State private var selected: SourceBook?
    @State private var reveal = false
    @State private var openedInitial = false
    @State private var today = ReleaseDay.today()

    var body: some View {
        let agenda = DiscoveryReleaseAgenda(state: releases.state, released: released, today: today,
                                           month: month, language: languages.filter, reveal: reveal)
        ScrollViewReader { reader in
            List {
                VStack(alignment: .leading, spacing: 8) {
                    Picker("Releases", selection: $released) {
                        Text("Upcoming").tag(false)
                        Text("Released").tag(true)
                    }.pickerStyle(.segmented).onChange(of: released) { _, _ in month = nil }
                    HStack {
                        Picker("Month", selection: $month) {
                            Text("All dates").tag(String?.none)
                            ForEach(agenda.months, id: \.self) { value in
                                Text(DiscoveryReleaseDate.month(value) ?? value).tag(Optional(value))
                            }
                        }.pickerStyle(.menu)
                        Spacer()
                        if month != nil {
                            Button("Today", systemImage: "calendar") {
                                month = nil
                                reader.scrollTo("release-filters", anchor: .top)
                            }.buttonStyle(.borderless).frame(minHeight: 44)
                        }
                    }
                    DiscoveryLanguageReveal(count: agenda.hiddenByLanguage, reveal: $reveal)
                    notes
                }.id("release-filters").listRowSeparator(.hidden)
                ForEach(Array(agenda.entries.enumerated()), id: \.element.key) { index, entry in
                    VStack(alignment: .leading, spacing: 8) {
                        if index > 0 {
                            let group = DiscoveryReleaseAgenda.group(entry)
                            if index == 1 || group != DiscoveryReleaseAgenda.group(agenda.entries[index - 1]) {
                                let title = DiscoveryReleaseDate.month(group) ?? group
                                Text(index == 1 && !released ? "Later · " + title : title)
                                    .font(.headline).accessibilityAddTraits(.isHeader)
                            }
                        }
                        if released {
                            releasedRow(entry, featured: index == 0)
                        } else {
                            UpcomingRecordingCard(entry: entry, today: today, featured: index == 0) { selected = entry.book }
                        }
                    }
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 8, leading: 16, bottom: 8, trailing: 16))
                }
                if agenda.entries.isEmpty {
                    ContentUnavailableView(released ? "No known past releases" : "No known upcoming releases",
                                           systemImage: "calendar",
                                           description: Text("Follow an author or series and refresh Discover."))
                }
                if !releases.state.suspended.isEmpty {
                    Text("\(releases.state.suspended.count) saved recordings are outside your current sources or marketplace.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }.listStyle(.plain)
            .onChange(of: agenda.selectedMonth) { _, value in month = value }
        }
        .navigationTitle("Releases").navigationBarTitleDisplayMode(.inline)
        .onChange(of: languages.filter) { _, _ in reveal = false }
        .onAppear {
            today = ReleaseDay.today()
            guard !openedInitial, let initialKey, let entry = releases.state.entries.first(where: { $0.key == initialKey }) else { return }
            openedInitial = true
            released = entry.day.map { $0 < today || ($0 == today && entry.available) } ?? false
            selected = entry.book
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged)) { _ in today = ReleaseDay.today() }
        .navigationDestination(item: $selected) { book in
            SourceDetailView(group: SourceGroup(id: book.id, offers: [book]), catalog: catalog, store: library)
        }
        .alert("Release Reminder", isPresented: Binding(get: { releases.error != nil }, set: { if !$0 { releases.clearError() } })) {
            Button("OK") { releases.clearError() }
        } message: { Text(releases.error ?? "") }
    }

    private var notes: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Dates from your selected Audible marketplace don’t guarantee availability.")
            if let initialKey, !releases.state.entries.contains(where: { $0.key == initialKey }) {
                Text("This recording is outside your current sources or marketplace. Your release choices are saved.")
            }
            if releases.state.reminders.count > 60 {
                Text("The nearest 60 reminders can be scheduled at once. All your choices are saved.")
            }
            if releases.permissionDenied {
                Text("Notifications are off in system settings. Your reminder choices are saved.")
            }
        }.font(.footnote).foregroundStyle(.secondary)
    }

    private func releasedRow(_ entry: ReleaseObservation, featured: Bool) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Button { selected = entry.book } label: {
                HStack(alignment: .top, spacing: 12) {
                    BookArtwork(title: entry.book.title, coverURL: entry.book.coverURL, sourceID: entry.book.sourceID)
                        .frame(width: featured ? 88 : 48, height: featured ? 120 : 68)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(entry.book.title).font(featured ? .headline : .body).foregroundStyle(.primary)
                        Text(entry.book.author)
                        Text(DiscoveryReleaseDate(entry, today: today).date)
                        Text(entry.reason)
                        if !entry.available { Text("Scheduled date passed · availability not confirmed") }
                    }.font(.caption).foregroundStyle(.secondary)
                }.frame(maxWidth: .infinity, minHeight: 68, alignment: .leading).contentShape(Rectangle())
            }.buttonStyle(.plain)
            ReleaseOptionsMenu(entry: entry)
        }
    }
}

private struct ReleaseOptionsMenu: View {
    @Environment(ReleaseAgendaStore.self) private var releases
    let entry: ReleaseObservation
    var body: some View {
        Menu {
            Button("Hide release", systemImage: "eye.slash") { releases.hide(entry.key) }
        } label: {
            Image(systemName: "ellipsis").frame(width: 48, height: 48).contentShape(Rectangle())
        }.buttonStyle(.borderless).accessibilityLabel("Release options for " + entry.book.title)
    }
}

private struct UpcomingRecordingCard: View {
    @Environment(ReleaseAgendaStore.self) private var releases
    @Environment(\.locale) private var locale
    let entry: ReleaseObservation
    let today: ReleaseDay
    let featured: Bool
    let open: () -> Void
    private var book: SourceBook { entry.book }
    private var reminder: Bool { releases.state.reminders.contains(entry.key) }
    private var canSetReminder: Bool { entry.day.map { $0 >= today } == true }
    private var amber: Color { Color(red: 1, green: 0.80, blue: 0.49) }

    var body: some View {
        let date = DiscoveryReleaseDate(entry, today: today, locale: locale)
        VStack(alignment: .leading, spacing: featured ? 12 : 4) {
            HStack(spacing: 8) {
                if featured {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        if let count = date.countdown {
                            let number = Text("\(count)").font(.system(size: 32, weight: .bold))
                            Text("\(number) days left")
                                .font(.system(size: 18, weight: .semibold))
                                .accessibilityLabel("\(count) days left")
                        } else if let lead = date.lead { Text(lead).font(.headline) }
                        Spacer(minLength: 0)
                        Text(date.date).font(.headline).foregroundStyle(amber).layoutPriority(1)
                    }
                } else {
                    Text(date.compact).font(.subheadline.weight(.semibold)).foregroundStyle(amber)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                reminderButton
            }
            HStack(alignment: .bottom, spacing: 8) {
                Button(action: open) {
                    HStack(alignment: .top, spacing: 12) {
                        BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID)
                            .frame(width: featured ? 96 : 60, height: featured ? 96 : 60)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                        VStack(alignment: .leading, spacing: 4) {
                            Text(book.title).font(.system(size: featured ? 20 : 16, weight: .bold))
                                .lineLimit(featured ? 3 : 2)
                            if let series = book.series, !series.isEmpty { Text(series).lineLimit(1) }
                            if !book.author.isEmpty { Text(book.author).lineLimit(1) }
                        }.font(featured ? .subheadline : .caption)
                    }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.plain)
                if !featured { ReleaseOptionsMenu(entry: entry) }
            }
            if featured {
                HStack(spacing: 8) {
                    Text(entry.reason).font(.footnote).frame(maxWidth: .infinity, alignment: .leading)
                    ReleaseOptionsMenu(entry: entry)
                }
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .foregroundStyle(.white).tint(.white)
        .background { DiscoveryReleaseBackdrop(book: book) }
        .clipShape(RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(featured ? "release-featured" : "release-later")
    }

    private var reminderButton: some View {
        Button {
            Task { await releases.setReminder(key: entry.key, enabled: !reminder) }
        } label: {
            Image(systemName: reminder ? "bell.fill" : "bell")
                .frame(width: 48, height: 48).background(.white.opacity(0.15), in: Circle())
                .contentShape(Rectangle())
        }.buttonStyle(.plain)
            .disabled(!reminder && !canSetReminder)
            .accessibilityLabel(reminder ? "Remove reminder for " + book.title :
                (canSetReminder ? "Remind me about " + book.title : "A reminder for " + book.title + " needs a confirmed date"))
            .accessibilityIdentifier("release-reminder-" + entry.key)
    }
}

struct DiscoveryReleaseBackdrop: View {
    let book: SourceBook
    var body: some View {
        ZStack {
            Color(red: 0.14, green: 0.10, blue: 0.08)
            if book.coverURL?.isEmpty == false {
                BookArtwork(title: book.title, coverURL: book.coverURL, sourceID: book.sourceID, preservesAspect: false)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .scaleEffect(1.2).blur(radius: 24)
                Color.black.opacity(0.68)
            }
        }.clipped().allowsHitTesting(false).accessibilityHidden(true)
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
