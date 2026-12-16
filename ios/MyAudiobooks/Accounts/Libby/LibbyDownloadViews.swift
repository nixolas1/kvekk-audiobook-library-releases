import SwiftUI

struct LibbyDownloadPreferencesView: View {
    @AppStorage(LibbyDownloadPreferences.methodKey) private var method = LibbyDownloadMethod.native.rawValue
    @AppStorage(LibbyDownloadPreferences.singleFileKey) private var singleFile = false

    var body: some View {
        Section {
            Picker("Download method", selection: $method) {
                Text("Native").tag(LibbyDownloadMethod.native.rawValue)
                Text("Web").tag(LibbyDownloadMethod.web.rawValue)
            }.pickerStyle(.segmented)
            Toggle("Save as a single M4B", isOn: $singleFile)
        } header: {
            Text("New Libby downloads")
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text(method == LibbyDownloadMethod.web.rawValue
                     ? "Web opens Libby to prepare the loan. You may need to sign in."
                     : "Native requests audio directly from Libby.")
                Text(singleFile ? "Combines the parts into one chaptered file. This uses extra time and storage."
                                : "Keeps the original files in listening order.")
            }
        }
    }
}

struct LibbyDownloadsSection: View {
    @Environment(\.libbyDownloads) private var downloads

    var body: some View {
        if let downloads {
            if let error = downloads.recoveryError { Section("Libby transfer recovery") { Text(error).foregroundStyle(.red) } }
            if !downloads.jobs.isEmpty {
                Section("Libby downloads") {
                    ForEach(downloads.jobs) { job in
                        LibbyDownloadRow(downloads: downloads, job: job)
                    }
                }
            }
        }
    }
}

private struct LibbyDownloadRow: View {
    @Environment(\.listenerPalette) private var palette
    let downloads: LibbyDownloadCoordinator
    let job: LibbyDownloadJob
    @Environment(LibbyAccountService.self) private var account
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(\.listenerOpenPlayer) private var openPlayer
    @State private var message: String?
    @State private var refreshing = false

    var body: some View {
        let playable = downloads.isPlayable(job)
        VStack(alignment: .leading, spacing: 8) {
            Text(job.title).font(.headline)
            Text("\(job.method.label) · \(job.output.label)").font(.subheadline).foregroundStyle(palette.onSurfaceVariant)
            if let loan = downloads.matchingLoan(for: job), let name = loan.libraryName {
                Text([name, loan.cardName].compactMap { $0 }.joined(separator: " · ")).font(.caption).foregroundStyle(palette.onSurfaceVariant)
            }
            status(playable: playable)
            if let error = message ?? job.error { Text(error).font(.subheadline).foregroundStyle(palette.onSurfaceVariant) }
            controls(playable: playable)
        }
        .buttonStyle(.borderless)
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private func status(playable: Bool) -> some View {
        switch job.state {
        case .authorizing: ProgressView(job.needsWeb ? "Preparing in Libby…" : "Checking loan…")
        case .downloading:
            if let total = job.expectedBytes, total > 0 {
                ProgressView(value: Double(min(job.receivedBytes, total)), total: Double(total))
                    .accessibilityLabel("Downloading audio")
            } else { ProgressView("Downloading audio…") }
        case .preparing: ProgressView("Combining \(job.totalParts) parts into M4B…")
        case .checking: ProgressView("Checking audio…")
        case .saving: ProgressView("Saving to Library…")
        case .waitingForWeb: Text("Waiting for Libby")
        case .paused: Text("Paused")
        case .failed: Text("Download stopped")
        case .cancelled: Text("Cancelled")
        case .ready:
            if playable, let book = library.books.first(where: { $0.id == job.bookID }) {
                let files = book.tracks
                let count = files.count == 1 ? "1 saved file" : "\(files.count) saved files"
                let saved = job.savedBytes ?? files.reduce(Int64(0)) { $0 + $1.sizeBytes }
                Text(saved > 0 ? count + " · " + bytes(saved) : count).font(.subheadline).monospacedDigit()
                DisclosureGroup("Saved audio") {
                    ForEach(files.indices, id: \.self) { index in
                        Text(files[index].originalFilename ?? files[index].filename).font(.caption)
                    }
                }
            } else { Text("Saved audio is missing.") }
        }
        if job.totalParts > 0 && (job.state == .downloading || job.canRetry) {
            let parts = "\(job.completedParts) of \(job.totalParts) parts"
            let size = job.expectedBytes.map { bytes(job.receivedBytes) + " of " + bytes($0) } ?? bytes(job.receivedBytes)
            let rate = downloads.rates[job.id].flatMap { $0 > 0 && $0 < Double(Int64.max) ? bytes(Int64($0)) + "/s" : nil }
            Text([parts, size, rate].compactMap { $0 }.joined(separator: " · "))
                .font(.caption).monospacedDigit().foregroundStyle(palette.onSurfaceVariant)
        }
    }

    @ViewBuilder private func controls(playable: Bool) -> some View {
        if playable {
            Button { play() } label: { Label("Play", systemImage: "play.fill") }.buttonStyle(.bordered)
            if job.error != nil {
                if downloads.matchingLoan(for: job) != nil {
                    Button("Retry linking loan") { downloads.retryLoanLink(id: job.id) }
                } else { refreshControl }
            }
        } else if job.canRetry || job.state == .ready {
            if let loan = downloads.matchingLoan(for: job), !job.needsWeb || loan.titleURL != nil {
                Button(retryLabel) {
                    message = nil
                    if job.state == .ready {
                        do { try downloads.start(loan: loan, bookID: job.bookID) }
                        catch { message = error.localizedDescription }
                    } else { downloads.resume(id: job.id, loan: loan) }
                }.buttonStyle(.bordered).disabled(account.isBusy)
            } else { refreshControl }
        } else if job.state.isActive {
            Button("Pause") { downloads.pause(id: job.id) }.frame(minHeight: 44)
        }
        if job.state == .cancelled || (job.state == .ready && job.error == nil) {
            Button("Remove from Downloads") { downloads.removeFinished(id: job.id) }.frame(minHeight: 44)
        } else if job.state != .ready {
            Button("Cancel transfer", role: .destructive) { downloads.pause(id: job.id, cancel: true) }.frame(minHeight: 44)
        }
    }

    private var retryLabel: String {
        if job.state == .ready { return "Download again" }
        if job.phase == .publish { return "Retry saving" }
        if job.phase == .convert { return "Resume conversion" }
        if job.needsWeb { return "Open Libby web player" }
        return job.state == .failed ? "Try again" : "Resume"
    }

    @ViewBuilder private var refreshControl: some View {
        if account.isConnected {
            Button(refreshing ? "Refreshing loans…" : "Refresh loans") {
                refreshing = true
                Task {
                    await account.refresh()
                    refreshing = false
                    if let loan = downloads.matchingLoan(for: job), !job.needsWeb || loan.titleURL != nil {
                        message = nil
                    } else { message = account.errorMessage ?? "This loan is unavailable on the original card." }
                }
            }.disabled(account.isBusy || refreshing).frame(minHeight: 44)
        } else {
            Text("Reconnect the original account in Libby settings to resume.").font(.subheadline)
        }
    }

    private func bytes(_ count: Int64) -> String { ByteCountFormatter.string(fromByteCount: count, countStyle: .file) }

    private func play() {
        guard downloads.isPlayable(job), let book = library.books.first(where: { $0.id == job.bookID }) else { return }
        do {
            let urls = library.urls(for: book)
            if !player.matchesLocalAudio(bookID: book.id, files: urls) {
                try player.load(bookID: book.id, title: book.title, urls: urls, trackIndex: book.trackIndex,
                                positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
            }
            if !player.isPlaying { player.play() }
            openPlayer()
        } catch { message = "This audio could not be opened. Check the saved files in Library." }
    }
}
