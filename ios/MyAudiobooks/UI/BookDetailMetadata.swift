import SwiftUI

/// Equal-width contributor and fact cells keep labels aligned without inventing missing facts.
struct BookDetailMetadata: View {
    let book: SourceBook
    var catalog: SourceCatalog?
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    var offers: [SourceBook] = []
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        VStack(spacing: 24) {
            VStack(spacing: 12) {
                Text(book.title).font(ListenerTypography.serif(28)).multilineTextAlignment(.center)
                    .frame(maxWidth: .infinity).textSelection(.enabled)
                if let catalog {
                    let choices = RecordingComparison.samples(seed: book, offers: offers, enabled: catalog.enabledIDs)
                    if !choices.isEmpty { BookSampleView(choices: choices, catalog: catalog, player: player) }
                }
            }
            VStack(spacing: 8) {
                if hasAuthor || narrator != nil {
                    HStack(alignment: .top, spacing: 12) {
                        if hasAuthor { contributor("By", text: book.author, kind: "author") }
                        if let narrator { contributor("Narrated by", text: narrator, kind: "narrator") }
                    }
                }
                if let series = book.series, !series.isEmpty {
                    if let catalog {
                        CreditBrowseLinks(text: series, kind: "series", seed: book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
                    } else { Text(series).font(.subheadline).multilineTextAlignment(.center) }
                }
            }
            let release = ReleaseDatePresentation.text(book.releaseDate)
            if book.durationSeconds > 0 || release != nil || rating != nil {
                HStack(alignment: .top, spacing: 12) {
                    if book.durationSeconds.isFinite, book.durationSeconds > 0 { fact("Length", value: durationLabel(book.durationSeconds)) }
                    if let release {
                        if ReleaseDatePresentation.upcoming(book.releaseDate) { futureRelease(release) }
                        else { fact("Released", value: release) }
                    }
                    if let rating { fact("Audible rating", value: rating) }
                }
            }
        }
    }
    private var hasAuthor: Bool {
        !book.author.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && book.author.lowercased() != "unknown author"
    }
    private var narrator: String? {
        guard let narrator = book.narrator?.trimmingCharacters(in: .whitespacesAndNewlines), !narrator.isEmpty else { return nil }
        return narrator
    }
    private var rating: String? {
        guard let rating = book.audibleRating, rating.isFinite, rating > 0, rating <= 5,
              let count = book.audibleRatingCount, count > 0 else { return nil }
        return rating.formatted(.number.precision(.fractionLength(1))) + "/5"
    }
    private func futureRelease(_ release: String) -> some View {
        VStack(spacing: 4) {
            Label("Releases", systemImage: "calendar").font(ListenerTypography.sans(12))
            Text(release).font(ListenerTypography.sans(16))
            if let countdown = ReleaseDatePresentation.countdown(book.releaseDate) {
                Text(countdown).font(.caption).padding(.horizontal, 8).padding(.vertical, 4)
                    .background(palette.primaryContainer, in: Capsule()).foregroundStyle(palette.onPrimaryContainer)
            }
        }.foregroundStyle(palette.primary).multilineTextAlignment(.center).frame(maxWidth: .infinity, alignment: .top)
    }
    private func contributor(_ label: String, text: String, kind: String) -> some View {
        VStack(spacing: 4) {
            Text(label).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            if let catalog { CreditBrowseLinks(text: text, kind: kind, seed: book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer) }
            else { Text(text).font(ListenerTypography.sans(16)) }
        }.multilineTextAlignment(.center).frame(maxWidth: .infinity, alignment: .top)
    }
    private func fact(_ label: String, value: String) -> some View {
        VStack(spacing: 4) {
            Text(label).font(ListenerTypography.sans(12)).foregroundStyle(palette.onSurfaceVariant)
            Text(value).font(ListenerTypography.sans(16))
        }.multilineTextAlignment(.center).frame(maxWidth: .infinity, alignment: .top)
    }
}

struct BookSaveAction: View {
    let book: SourceBook
    @Bindable var store: LibraryStore
    var saved: LibraryBook?
    @State private var addedID: String?
    @State private var error: String?
    var showsLists = true
    @Environment(\.listenerPalette) private var palette
    @State private var choosingLists = false
    private var recording: LibraryBook? { saved ?? store.books.first { $0.id == addedID } }
    private var isSaved: Bool { recording?.isReadStatusOnly == false }
    var body: some View {
        VStack(spacing: 8) {
            if let language = SourceRecordingFacts.language(book.language) {
                Text(language).font(.caption).foregroundStyle(palette.onSurfaceVariant)
                    .padding(.horizontal, 10).padding(.vertical, 4).background(palette.surfaceContainer, in: Capsule())
            }
            if isSaved {
                HStack(spacing: 8) {
                    Label("Added to library", systemImage: "bookmark.fill").frame(maxWidth: .infinity, minHeight: 48)
                        .foregroundStyle(palette.onSurface).background(palette.secondaryContainer, in: RoundedRectangle(cornerRadius: 12))
                    if showsLists {
                        Button { choosingLists = true } label: {
                            Label("Edit lists", systemImage: "text.badge.checkmark").labelStyle(.iconOnly)
                                .frame(width: 48, height: 48).contentShape(Rectangle())
                        }
                    }
                }
            } else {
                Button {
                    do {
                        if let saved { try store.saveExistingRecording(saved); addedID = saved.id }
                        else { addedID = try store.acquisitionTarget(for: book).id }
                    }
                    catch { self.error = error.localizedDescription }
                } label: { Label("Add to library", systemImage: "bookmark").frame(maxWidth: .infinity, minHeight: 48) }.listenerProminent()
            }
        }
        .sheet(isPresented: $choosingLists) {
            if let recording { LibraryBookListPicker(store: store, bookID: recording.id) }
        }
        .alert("Book", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
    }
}

struct PortableAudioFormatHelp: View {
    @State private var presented = false
    var body: some View {
        Button("About file types and DRM", systemImage: "questionmark.circle") { presented = true }
            .font(ListenerTypography.sans(14)).frame(minHeight: 44)
            .sheet(isPresented: $presented) {
                NavigationStack {
                    ScrollView { Text("Supported Audible downloads are prepared as portable M4B audio before playback. Availability depends on the recording and your account. An estimated Audible download size describes the encoded source recording; the final prepared M4B size may differ. Size may be unavailable until preparation finishes. Enhanced protected-HQ downloads are not available in this iPhone app.").padding(24) }
                        .navigationTitle("File types and DRM").navigationBarTitleDisplayMode(.inline)
                        .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { presented = false } } }
                }.presentationDetents([.medium]).presentationDragIndicator(.visible)
            }
    }
}

/// Presentation only: retain a year-only source's precision and the timestamp's written date.
/// Invalid values remain unknown; no date is written back to the recording.
enum ReleaseDatePresentation {
    static func upcoming(_ raw: String?, now: Date = Date(), calendar: Calendar = .current) -> Bool {
        if let raw, raw.count == 4, let year = Int(raw) { return year > calendar.component(.year, from: now) }
        return countdown(raw, now: now, calendar: calendar) != nil
    }
    static func countdown(_ raw: String?, now: Date = Date(), calendar: Calendar = .current) -> String? {
        guard let raw, text(raw) != nil else { return nil }
        let parts = raw.prefix(10).split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        guard let release = gregorian.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])),
              let days = gregorian.dateComponents([.day], from: gregorian.startOfDay(for: now), to: release).day, days > 0 else { return nil }
        if days == 1 { return "tomorrow" }
        if days < 14 { return "in \(days) days" }
        if days <= 60 { return "in \(days / 7) weeks" }
        return "in \(Int((Double(days) / 30).rounded())) months"
    }
    static func text(_ raw: String?, locale: Locale = .current) -> String? {
        guard let value = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        if value.range(of: #"^[0-9]{4}$"#, options: .regularExpression) != nil {
            guard let year = Int(value), year > 0 else { return nil }
            return value
        }
        let day = String(value.prefix(10))
        guard PreparedLibraryProjection.validRelease(day) != nil else { return nil }
        if value != day {
            guard value.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]+)?(?:Z|[+-][0-9]{2}:[0-9]{2})$"#, options: .regularExpression) != nil else { return nil }
            let parser = ISO8601DateFormatter()
            parser.formatOptions = value.contains(".") ? [.withInternetDateTime, .withFractionalSeconds] : [.withInternetDateTime]
            guard parser.date(from: value) != nil else { return nil }
        }
        let parts = day.split(separator: "-").compactMap { Int($0) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        guard let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2])) else { return nil }
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = locale
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        return formatter.string(from: date)
    }
}
