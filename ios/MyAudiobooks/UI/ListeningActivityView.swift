import SwiftUI

struct ProfileListeningSection: View {
    @Environment(\.listenerPalette) private var palette
    let player: PlaybackService
    let store: LibraryStore
    @State private var period: ListeningPeriod = .week
    @State private var showHistory = false
    @State private var showAbout = false
    @State private var clear = false
    private var activity: ListeningActivityStore { player.listeningActivity }

    var body: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                ListeningReportReader(activity: activity, period: period, suspended: showHistory) { report in
                    if !activity.unreadableLedger {
                        ListeningHeadline(report: report, period: $period)
                        if report.seconds > 0 {
                            ListeningBars(report: report)
                        } else {
                            Text("No listening recorded in this period.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        }
                    }
                }
                if !activity.enabled { Text("Activity tracking is paused.").font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
                if let error = activity.errorMessage {
                    Text(error).font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    if !activity.unreadableLedger { Button("Retry Saving") { activity.flush() } }
                }
                HStack {
                    Button { showHistory = true } label: {
                        Label("History", systemImage: "clock.arrow.circlepath").frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("listening-history")
                    .disabled(activity.unreadableLedger)
                    Spacer(minLength: 8)
                    Button { showAbout.toggle() } label: {
                        HStack(spacing: 4) {
                            Text("About activity")
                            Image(systemName: showAbout ? "chevron.up" : "chevron.down").font(.caption)
                        }.frame(minHeight: 44)
                    }
                    .accessibilityValue(showAbout ? "Expanded" : "Collapsed")
                }.font(.subheadline.weight(.medium)).padding(.top, 8)
            }
            .buttonStyle(.borderless)
            .accessibilityHidden(showHistory)
            if showAbout {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Time counts confirmed playback at any speed. Pauses, buffering and seeks add no time.")
                    Text("Finished counts each book once when playback reaches the end in this period. Marking a book read doesn’t count.")
                    Text("Activity stays on this device for up to 12 months and isn’t included in portable backups. Player events are saved separately.")
                }.font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                Toggle("Record Listening Activity", isOn: Binding(get: { activity.enabled }, set: { activity.setEnabled($0) }))
                    .disabled(activity.unreadableLedger)
                Button("Clear Listening Activity", role: .destructive) { clear = true }
                    .foregroundStyle(.red)
            }
        }
        .sheet(isPresented: $showHistory) {
            NavigationStack {
                ListeningActivityView(player: player, store: store, period: $period)
            }.presentationDragIndicator(.visible)
        }
        .confirmationDialog("Clear Listening Activity?", isPresented: $clear, titleVisibility: .visible) {
            Button("Clear Activity", role: .destructive) { activity.clear() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Removes measured time, sessions and finishes on this device. Books, progress, read status and player events stay saved.")
        }
    }
}

private struct ListeningPeriodMenu: View {
    @Binding var period: ListeningPeriod
    @Environment(\.displayScale) private var scale
    @Environment(\.listenerPalette) private var palette

    var body: some View {
        Menu {
            ForEach(ListeningPeriod.allCases, id: \.self) { choice in
                Button { period = choice } label: {
                    if choice == period { Label(choice.rawValue, systemImage: "checkmark") }
                    else { Text(choice.rawValue) }
                }
            }
        } label: {
            HStack(alignment: .firstTextBaseline, spacing: 0) {
                if period == .year { Text("this ").foregroundStyle(palette.onSurface) }
                Text(period == .year ? "year" : period.rawValue.lowercased())
                    .overlay(alignment: .bottom) { Rectangle().frame(height: 2 / scale) }
                Image(systemName: "chevron.down").font(.caption.weight(.semibold)).padding(.leading, 4)
            }
            .font(.body.weight(.medium)).foregroundStyle(palette.primary)
            .fixedSize(horizontal: true, vertical: false)
            .frame(minHeight: 48).contentShape(Rectangle())
        }
        .accessibilityIdentifier("listening-period")
        .accessibilityLabel("Listening period")
        .accessibilityValue(period.rawValue)
    }
}

private struct ListeningHeadline: View {
    let report: ListeningInsights
    @Binding var period: ListeningPeriod
    private var duration: String {
        let minutes = displaySeconds(report.seconds) / 60
        if minutes == 0 { return report.seconds > 0 ? PlaybackHistoryPresentation.exactDuration(report.seconds) : "0 min" }
        if minutes < 60 { return "\(minutes) min" }
        return "\(minutes / 60)h \(minutes % 60)m"
    }
    private var listened: some View {
        HStack(alignment: .firstTextBaseline, spacing: 6) {
            Text(duration).font(.title2.bold()).monospacedDigit()
            Text("listened").font(.body.weight(.medium))
        }
        .fixedSize(horizontal: true, vertical: false)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(PlaybackHistoryPresentation.exactDuration(report.seconds)) listened")
    }
    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline, spacing: 6) { listened; ListeningPeriodMenu(period: $period) }
                VStack(alignment: .leading, spacing: 0) { listened; ListeningPeriodMenu(period: $period) }
            }
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("\(report.finished.count)").font(.title2.bold()).monospacedDigit()
                Text(report.finished.count == 1 ? "book finished" : "books finished").font(.body.weight(.medium))
            }.accessibilityElement(children: .combine)
        }.padding(.bottom, 4)
    }
}

/// Both destinations take a snapshot on appearance, on a calendar change and at playback
/// checkpoints. Hidden views have no dependency on the ledger revision or the player clock.
private struct ListeningReportReader<Content: View>: View {
    let activity: ListeningActivityStore
    let period: ListeningPeriod
    var suspended = false
    @ViewBuilder let content: (ListeningInsights) -> Content
    @Environment(\.scenePhase) private var scenePhase
    @State private var visible = false
    @State private var calendarChange = 0
    @State private var report: ListeningInsights?

    private struct Key: Equatable {
        let revision: UInt64
        let period: ListeningPeriod
        let calendarChange: Int
    }

    private var key: Key? {
        guard visible, scenePhase == .active, !suspended else { return nil }
        return Key(revision: activity.revision, period: period, calendarChange: calendarChange)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let report { content(report) }
            else { ProgressView("Loading listening activity…") }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .onAppear { visible = true }
        .onDisappear { visible = false }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
            if visible && scenePhase == .active { calendarChange += 1 }
        }
        .task(id: key) {
            guard let key else { return }
            let now = Date(), zone = TimeZone.current
            activity.prune(now: now, timeZone: zone)
            if activity.errorMessage == nil { activity.flush() }
            let rows = activity.sessions, finishes = activity.completions, since = activity.trackingSince
            let result = await Task.detached(priority: .userInitiated) {
                ListeningInsights(sessions: rows, completions: finishes, period: key.period,
                                  today: ListeningDay(now, in: zone), trackingSince: since, timeZone: zone)
            }.value
            if !Task.isCancelled { report = result }
        }
    }
}

struct ListeningActivityView: View {
    @Environment(\.listenerPalette) private var palette
    let player: PlaybackService
    let store: LibraryStore
    @Binding var period: ListeningPeriod
    @Environment(\.dismiss) private var dismiss
    @State private var expandedSessions = false
    private var activity: ListeningActivityStore { player.listeningActivity }

    var body: some View {
        ListeningReportReader(activity: activity, period: period) { report in
            List {
                Section {
                    ListeningHeadline(report: report, period: $period)
                    if let error = activity.errorMessage { Text(error).foregroundStyle(palette.onSurfaceVariant) }
                    if !activity.enabled { Text("Activity tracking is paused.").foregroundStyle(palette.onSurfaceVariant) }
                    if report.seconds > 0 {
                        ListeningBars(report: report)
                    } else if !activity.unreadableLedger {
                        Text(activity.enabled ? "No listening recorded in this period. Try another period or play a book." : "No listening recorded in this period.")
                            .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                    }
                }.listRowBackground(palette.surface)
                if !activity.unreadableLedger {
                    ListeningHeatmaps(report: report).listRowBackground(palette.surface)
                    if !report.activity.isEmpty || !report.finished.isEmpty {
                        ListeningBookSections(report: report, books: store.books, expanded: $expandedSessions)
                            .listRowBackground(palette.surface)
                    }
                }
            }
            .listStyle(.plain)
            .listenerPage()
            .navigationDestination(for: ListeningBookRoute.self) { route in
                ListeningHistoryView(player: player, store: store, bookID: route.bookID)
            }
        }
        .navigationTitle("Listening History")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        .onChange(of: period) { _, _ in expandedSessions = false }
    }
}

private struct ListeningBookRoute: Hashable { let bookID: String }

private struct ListeningBookSections: View {
    @Environment(\.listenerPalette) private var palette
    let report: ListeningInsights
    let books: [LibraryBook]
    @Binding var expanded: Bool

    var body: some View {
        let titles = Dictionary(books.map { ($0.id, $0.title) }, uniquingKeysWith: { first, _ in first })
        let visibleCount = expanded ? report.recent.count : 3
        Section {
            if report.recent.isEmpty { Text("No sessions recorded in this period.").foregroundStyle(palette.onSurfaceVariant) }
            ForEach(report.recent.prefix(visibleCount)) { session in
                let zone = session.recordedOffset.flatMap { TimeZone(secondsFromGMT: $0) } ?? .current
                let date = session.startedAt.formatted(Date.FormatStyle(date: .abbreviated, time: .shortened, timeZone: zone))
                bookRow(id: session.bookID, original: session.title, titles: titles,
                        summary: PlaybackHistoryPresentation.exactDuration(session.seconds),
                        detail: "Started \(date)")
            }
            if report.recent.count > 3 {
                Button(expanded ? "Show fewer" : "Show all \(report.recent.count) sessions") { expanded.toggle() }
            }
        } header: { Text("Recent sessions") } footer: {
            Text("Each session shows its full recorded time, including any listening before this period.")
        }
        Section {
            if report.finished.isEmpty {
                Text("No books finished in this period.").foregroundStyle(palette.onSurfaceVariant)
            } else {
                if let days = report.averageDays, let sessions = report.averageSessions,
                   report.finished.filter({ $0.calendarDays != nil }).count > 1 {
                    Text("On average, \(count(days, "day")) and \(count(sessions, "session")) per book.")
                        .font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                }
                ForEach(report.finished) { book in
                    let pace = book.calendarDays.map { "\(count(Double($0), "day")) to finish" } ?? "Start unknown"
                    let summary = "\(pace) · \(count(Double(book.sessions), "session")) · \(PlaybackHistoryPresentation.exactDuration(book.seconds))"
                    bookRow(id: book.bookID, original: book.title, titles: titles, summary: summary,
                            detail: "Finished \(book.finishedDay.label)")
                }
            }
        } header: { Text("Finished books") } footer: {
            if !report.finished.isEmpty {
                Text("From the first recorded listen to the most recent finish, including earlier periods.")
            }
        }
        Section("Activity this period") {
            if report.activity.isEmpty { Text("No book activity in this period.").foregroundStyle(palette.onSurfaceVariant) }
            ForEach(report.activity) { book in
                let summary = "\(PlaybackHistoryPresentation.exactDuration(book.seconds)) · \(count(Double(book.sessions), "session")) · \(count(Double(book.activeDays), "active day"))"
                bookRow(id: book.id, original: book.title, titles: titles, summary: summary, detail: "Last listened \(book.lastDay.label)")
            }
        }
    }

    private func count(_ value: Double, _ singular: String) -> String {
        let formatted = value.formatted(.number.precision(.fractionLength(0...1)))
        return "\(formatted) \(singular)\(value == 1 ? "" : "s")"
    }

    @ViewBuilder private func bookRow(id: String, original: String, titles: [String: String],
                                     summary: String, detail: String) -> some View {
        let title = titles[id] ?? original
        let label = VStack(alignment: .leading, spacing: 4) {
            Text(title.isEmpty ? "Untitled book" : title).font(.body.weight(.medium))
            Text(summary).font(.subheadline)
            Text(titles[id] == nil ? "\(detail) · Removed from library" : detail)
                .font(.footnote).foregroundStyle(palette.onSurfaceVariant)
        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).accessibilityElement(children: .combine)
        if titles[id] != nil {
            NavigationLink(value: ListeningBookRoute(bookID: id)) { label }
                .accessibilityLabel("\(title), \(summary), \(detail)")
                .accessibilityHint("Opens player events for this book")
        } else { label }
    }
}
