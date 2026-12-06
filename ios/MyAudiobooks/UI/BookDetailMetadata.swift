import SwiftUI

/// Equal-width contributor and fact cells keep labels aligned without inventing missing facts.
struct BookDetailMetadata: View {
    let book: SourceBook
    var catalog: SourceCatalog?
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @Binding var showPlayer: Bool
    @Environment(\.listenerPalette) private var palette
    var body: some View {
        VStack(spacing: 24) {
            Text(book.title).font(ListenerTypography.serif(28)).multilineTextAlignment(.center).frame(maxWidth: .infinity).textSelection(.enabled)
            HStack(alignment: .top, spacing: 16) {
                if book.author != "Unknown author", !book.author.isEmpty { contributor("By", text: book.author, kind: "author") }
                if let narrator = book.narrator, !narrator.isEmpty { contributor("Narrated by", text: narrator, kind: "narrator") }
            }
            if let catalog, let series = book.series, !series.isEmpty {
                CreditBrowseLinks(text: series, kind: "series", seed: book, catalog: catalog, store: store, player: player, showPlayer: $showPlayer)
            }
            HStack(alignment: .top, spacing: 12) {
                if book.durationSeconds > 0 { fact("Length", value: durationLabel(book.durationSeconds)) }
                if let release = ReleaseDatePresentation.text(book.releaseDate) { fact("Released", value: release) }
                if let rating = book.audibleRating, rating.isFinite, rating > 0, rating <= 5,
                   let count = book.audibleRatingCount, count > 0 {
                    fact("Audible rating", value: rating.formatted(.number.precision(.fractionLength(1))) + "/5")
                }
            }
        }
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
    private var isSaved: Bool { saved != nil || store.books.contains { $0.id == addedID } }
    var body: some View {
        Group {
            if isSaved {
                Label("Added to library", systemImage: "bookmark.fill").frame(maxWidth: .infinity, minHeight: 48)
                    .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
            } else {
                Button {
                    do { addedID = try store.acquisitionTarget(for: book).id }
                    catch { self.error = error.localizedDescription }
                } label: { Label("Add to library", systemImage: "bookmark").frame(maxWidth: .infinity, minHeight: 48) }.buttonStyle(.bordered)
            }
        }.alert("Book", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) { Button("OK") { error = nil } } message: { Text(error ?? "") }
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
