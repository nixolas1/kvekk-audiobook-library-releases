import Foundation
import Observation

/// A view owns the task. The player's request token also protects against a
/// newer command from another tab, Now Playing, CarPlay or a shortcut.
@MainActor @Observable final class BookPlaybackCommand {
    private(set) var openingID: String?
    @ObservationIgnored private var task: Task<Void, Never>?

    func cancel() {
        task?.cancel()
        task = nil
        openingID = nil
    }

    func start(_ book: LibraryBook, library: LibraryStore, player: PlaybackService,
               server: AudiobookshelfService?, open: @escaping @MainActor () -> Void) {
        cancel()
        guard library.books.contains(where: { $0 === book }) else { return }
        let request = player.beginManualPlayRequest()
        let scope = server?.scope
        let streaming = server?.mapping(bookID: book.id) != nil && !library.hasAudio(book)
        openingID = book.id
        task = Task {
            defer {
                if !Task.isCancelled {
                    openingID = nil
                    task = nil
                }
            }
            guard !Task.isCancelled, server?.scope == scope else { return }
            do {
                try await Self.play(book, library: library, player: player, server: server, request: request)
                if !Task.isCancelled { open() }
            } catch is CancellationError { }
            catch {
                guard !Task.isCancelled, server?.scope == scope else { return }
                library.errorMessage = streaming || error is AudiobookshelfError ? server?.safe(error) : error.localizedDescription
            }
        }
    }

    static func play(_ book: LibraryBook, library: LibraryStore, player: PlaybackService,
                     server: AudiobookshelfService?, request: UUID) async throws {
        try Task.checkCancellation()
        guard player.manualIntentGeneration == request, library.books.contains(where: { $0 === book }) else {
            throw CancellationError()
        }
        let id = book.id
        let local = library.hasAudio(book)
        guard let server, let scope = server.scope, let mapping = server.mapping(bookID: id),
              server.liveBook(for: mapping) === book else {
            try BookTransferPresentation.play(book, store: library, player: player)
            return
        }
        if player.currentBookID == id && player.isPlaying { return }
        let recording = book.sourceSeed.recordingID
        let directory = book.audioDirectory, tracks = book.tracksData
        func checkSelection() throws {
            try server.requireCurrent(scope)
            guard request == player.manualIntentGeneration,
                  library.books.contains(where: { $0 === book }),
                  book.id == id, book.sourceSeed.recordingID == recording,
                  book.audioDirectory == directory, !local || book.tracksData == tracks else {
                throw CancellationError()
            }
        }

        // A failed server read must not stop a verified download from playing.
        // Never replace an active player's progress with a late server reply.
        await server.progressOutbox?.refreshBeforePlayback(bookID: id) {
            if Task.isCancelled || request != player.manualIntentGeneration { return id }
            return player.currentBookID
        }
        try checkSelection()
        if local {
            try BookTransferPresentation.play(book, store: library, player: player)
            return
        }
        guard server.mapping(bookID: id)?.id == mapping.id else { throw AudiobookshelfError.staleAccount }
        let finished = library.libraryFinished(book)
        let index = finished ? 0 : max(0, book.trackIndex)
        let position = finished ? 0 : book.positionSeconds
        let first: AuthenticatedRemoteAudioSource
        do { first = try await server.streamSource(bookID: id, trackIndex: index) }
        catch {
            try checkSelection()
            throw error
        }
        do {
            try checkSelection()
            guard let current = server.mapping(bookID: id), current.id == mapping.id,
                  current.tracks.indices.contains(index), first.isValid else { throw AudiobookshelfError.staleAccount }
            try await player.loadRemote(bookID: id, title: book.title,
                tracks: current.tracks.map { RemoteAudioTrack(title: $0.title, duration: $0.duration) },
                trackIndex: index, position: position) { [weak server] track in
                    guard let server else { throw AudiobookshelfError.notConnected }
                    try server.requireCurrent(scope)
                    if track == index && first.isValid { return first }
                    return try await server.streamSource(bookID: id, trackIndex: track)
                }
        } catch {
            first.invalidate()
            throw error
        }
        try server.requireCurrent(scope)
        player.play()
    }
}
