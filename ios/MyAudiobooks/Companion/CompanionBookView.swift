import SwiftUI
import UniformTypeIdentifiers

/// Presented by Now Playing with the existing LibraryStore and PlaybackService environment.
struct CompanionBookView: View {
    let book: LibraryBook
    @Environment(LibraryStore.self) private var store
    @Environment(\.listenerPalette) private var palette
    @Environment(\.dismiss) private var dismiss
    @State private var session: CompanionSession?
    @State private var choosing = false
    @State private var confirmingSearch = false

    var body: some View {
        NavigationStack {
            Group {
                if let session {
                    if let volume = session.volume {
                        CompanionReaderView(bookID: book.id, volume: volume, session: session,
                                            choose: { choosing = true }, search: { confirmingSearch = true })
                            .id(volume.edition.generation)
                    } else if session.busy {
                        CompanionProgressView(session: session)
                    } else {
                        selection(session)
                    }
                } else { ProgressView("Opening book…") }
            }
            .listenerPage()
            .navigationTitle(session?.volume == nil ? "Companion book" : book.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close", systemImage: "xmark") { dismiss() }
                        .labelStyle(.iconOnly)
                        .accessibilityIdentifier("companion-close")
                }
            }
        }
        .tint(palette.primary)
        .onAppear {
            if session == nil { session = CompanionSession.open(book: book, store: store) }
        }
        .fileImporter(isPresented: $choosing, allowedContentTypes: [.epub]) { result in
            switch result {
            case .success(let url): session?.choose(url)
            case .failure(let error):
                if (error as NSError).code != NSUserCancelledError { session?.error = .unavailable }
            }
        }
        .confirmationDialog("Search Library Genesis?", isPresented: $confirmingSearch, titleVisibility: .visible) {
            Button("Search and download") { session?.search() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Kvekk will send the title and, if needed, the series and author to Library Genesis. It will try up to three matching EPUBs. Continue only if you have permission to download this book.")
        }
    }

    private func selection(_ session: CompanionSession) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 24) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title).font(.title2.weight(.semibold))
                    let author = book.author.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !author.isEmpty, author.localizedCaseInsensitiveCompare("Unknown author") != .orderedSame {
                        Text(author).foregroundStyle(palette.onSurfaceVariant)
                    }
                }
                if let error = session.error {
                    Label(error.localizedDescription, systemImage: "exclamationmark.circle")
                        .font(.callout).accessibilityIdentifier("companion-error")
                }
                if let (resume, bytes) = session.pending, let edition = resume.choices.first {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(edition.title).font(.headline)
                        Text("\(CompanionProgressView.bytes(bytes)) downloaded").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
                        Button("Resume download", systemImage: "arrow.down.circle") { session.search(resume: true) }
                            .listenerProminent().controlSize(.large)
                    }
                }
                VStack(alignment: .leading, spacing: 12) {
                    Text("Read along").font(.headline)
                    Text("Choose a DRM-free EPUB from Files. Kvekk keeps a private copy and follows your audio chapters.")
                        .foregroundStyle(palette.onSurfaceVariant)
                    Button("Import EPUB", systemImage: "folder") { choosing = true }
                        .listenerProminent().controlSize(.large)
                        .accessibilityIdentifier("companion-import")
                    #if DEBUG
                    if CompanionSample.available {
                        Button("Open sample EPUB", systemImage: "book") { session.openSample() }
                            .buttonStyle(.bordered).controlSize(.large)
                            .accessibilityIdentifier("companion-sample")
                    }
                    #endif
                }
                if !CompanionAccess.localOnly {
                    Divider()
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Find an edition").font(.headline)
                        Text("Look for an illustrated edition on Library Genesis.").foregroundStyle(palette.onSurfaceVariant)
                        Button(session.error == nil ? "Search Library Genesis" : "Search again", systemImage: "magnifyingglass") {
                            confirmingSearch = true
                        }
                        .buttonStyle(.bordered).controlSize(.large).accessibilityIdentifier("companion-search")
                    }
                }
            }
            .frame(maxWidth: 540, alignment: .leading)
            .padding(24)
            .frame(maxWidth: .infinity)
        }
    }
}

struct CompanionProgressView: View {
    let session: CompanionSession
    @Environment(\.listenerPalette) private var palette

    static func bytes(_ value: Int) -> String {
        ByteCountFormatter.string(fromByteCount: Int64(value), countStyle: .file)
    }

    var body: some View {
        VStack(spacing: 16) {
            switch session.progress {
            case .searching:
                ProgressView("Searching Library Genesis…")
                Text(session.work.title).font(.headline).multilineTextAlignment(.center)
            case .downloading(let edition, let received, let total):
                Text("Downloading EPUB").font(.headline)
                Text(edition.title).multilineTextAlignment(.center).lineLimit(3)
                if let total, total > 0 {
                    ProgressView(value: min(1, Double(received) / Double(total)))
                    Text("\(Self.bytes(received)) of \(Self.bytes(total))").monospacedDigit()
                } else {
                    ProgressView()
                    Text("\(Self.bytes(received)) received").monospacedDigit()
                }
            case .analyzing:
                ProgressView("Preparing chapters and illustrations…")
            case nil:
                ProgressView("Opening book…")
            }
            if session.progress != nil {
                Text("You can close this reader and keep listening.").foregroundStyle(palette.onSurfaceVariant).font(.footnote)
                Button("Cancel", role: .cancel) { session.cancel() }
                    .buttonStyle(.bordered).controlSize(.large)
            }
        }
        .padding(24).frame(maxWidth: 520)
        .accessibilityIdentifier("companion-progress")
    }
}
