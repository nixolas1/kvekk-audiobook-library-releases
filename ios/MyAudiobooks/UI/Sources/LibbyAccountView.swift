import SwiftUI

struct LibbyAccountView: View {
    @Environment(LibbyAccountService.self) private var account
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @Environment(\.libbyDownloads) private var downloads
    @Environment(\.scenePhase) private var scenePhase
    @State private var code = ""
    @State private var lookup: Task<Void, Never>?
    @State private var disconnecting = false
    @State private var localError: String?
    var body: some View {
        Form {
            if account.isConnected {
                Section("Connection") {
                    Label("Libby connected", systemImage: "checkmark.circle")
                    Button("Refresh Loans") { refresh() }.disabled(account.isBusy)
                    Button("Disconnect Libby", role: .destructive) { disconnecting = true }
                }
                Section("Audiobook Loans") {
                    if account.loans.isEmpty && !account.isBusy { Text("No audiobook loans were returned. Borrow a title in Libby, then refresh.") }
                    ForEach(account.loans) { loan in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(loan.title).font(.headline)
                            Text(loan.author).foregroundStyle(.secondary)
                            if let library = loan.libraryName { Text(library).font(.subheadline) }
                            if let due = loan.dueAt { Text("Due \(due.formatted(date: .abbreviated, time: .omitted))").font(.subheadline) }
                            Button("Download and Listen") {
                                do {
                                    let book = try library.saveCatalogBook(sourceID: "libby", sourceBookID: loan.id, title: loan.title, author: loan.author,
                                        summary: "", coverURL: loan.coverURL?.absoluteString, series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0)
                                    _ = try downloads?.start(loan: loan, bookID: book.id)
                                } catch { localError = error.localizedDescription }
                            }.disabled(downloads == nil || loan.dueAt.map { $0 <= Date() } == true)
                            if let key = loan.libraryKey {
                                Link("Open This Title in Libby", destination: URL(string: "https://libbyapp.com/library/\(key)/everything/page-1/\(loan.titleID)")!)
                            }
                        }.padding(.vertical, 4)
                    }
                }
            } else {
                Section("Connect Your Library Cards") {
                    Text("Use an eight-digit setup code to connect your Libby cards and loans. Pairing codes are not saved.")
                    SecureField("Eight-digit setup code", text: $code).keyboardType(.numberPad).textContentType(.oneTimeCode)
                        .autocorrectionDisabled().textInputAutocapitalization(.never)
                    Button("Connect Libby") {
                        let submitted = code; code = ""; lookup?.cancel()
                        lookup = Task { await account.pair(code: submitted) }
                    }.disabled(account.isBusy || code.filter(\.isNumber).count != 8)
                    Link("Libby Setup Instructions", destination: URL(string: "https://help.libbyapp.com/en-us/6070.htm")!)
                    Link("Open Libby", destination: URL(string: "https://libbyapp.com/")!)
                }
            }
            if let message = downloads?.recoveryError { Section("Transfer Recovery") { Text(message).foregroundStyle(.red) } }
            if let downloads, !downloads.jobs.isEmpty {
                Section("Libby Downloads") {
                    ForEach(downloads.jobs) { job in
                        VStack(alignment: .leading, spacing: 6) {
                            Text(job.title).font(.headline)
                            Text(job.state.rawValue.capitalized)
                            if job.totalParts > 0 { Text("Parts \(job.completedParts) of \(job.totalParts) · \(ByteCountFormatter.string(fromByteCount: job.receivedBytes, countStyle: .file)) received").font(.subheadline) }
                            if let error = job.error { Text(error).foregroundStyle(.red) }
                            if job.state == .ready, let book = library.books.first(where: { $0.id == job.bookID }), library.hasAudio(book) {
                                Button("Play") {
                                    do {
                                        try player.load(bookID: book.id, title: book.title, urls: library.urls(for: book), trackIndex: book.trackIndex,
                                            positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                                        player.play(); openPlayer()
                                    } catch { localError = error.localizedDescription }
                                }
                            } else if [.paused, .failed].contains(job.state), let loan = account.loans.first(where: { $0.id == job.loanID }) {
                                Button("Resume") { downloads.resume(id: job.id, loan: loan) }
                            } else if ![.ready, .cancelled].contains(job.state) {
                                Button("Pause") { downloads.pause(id: job.id) }
                                Button("Cancel Transfer", role: .destructive) { downloads.pause(id: job.id, cancel: true) }
                            }
                        }
                    }
                }
            }
            if account.isBusy { Section { ProgressView("Contacting Libby…"); Button("Cancel", role: .cancel) { lookup?.cancel(); account.cancelLookup() } } }
            if let message = account.errorMessage ?? localError { Section { Text(message).foregroundStyle(.red) } }
        }
        .navigationTitle("Libby")
        .task { if account.isConnected { await account.refresh() } }
        .onChange(of: scenePhase) { _, phase in if phase == .active, account.isConnected { refresh() } }
        .onDisappear { lookup?.cancel(); account.cancelLookup() }
        .confirmationDialog("Disconnect Libby?", isPresented: $disconnecting, titleVisibility: .visible) {
            Button("Disconnect", role: .destructive) { lookup?.cancel(); do { try account.disconnect() } catch { localError = error.localizedDescription } }
            Button("Cancel", role: .cancel) {}
        } message: { Text("This removes the connection from this installation. Saved library audio is kept.") }
    }
    private func refresh() { lookup?.cancel(); lookup = Task { await account.refresh() } }
}

private struct LibbyDownloadsKey: EnvironmentKey { static let defaultValue: LibbyDownloadCoordinator? = nil }
extension EnvironmentValues {
    var libbyDownloads: LibbyDownloadCoordinator? {
        get { self[LibbyDownloadsKey.self] }
        set { self[LibbyDownloadsKey.self] = newValue }
    }
}
