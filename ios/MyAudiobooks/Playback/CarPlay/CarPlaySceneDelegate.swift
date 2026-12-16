import CarPlay
import MediaPlayer
import Observation
import UIKit

/// The app installs its existing services during initialization, before either scene opens.
/// The system instantiates this delegate only for an authorized CarPlay Audio scene.
@MainActor final class CarPlaySceneDelegate: NSObject, CPTemplateApplicationSceneDelegate, CPNowPlayingTemplateObserver {
    private(set) static var library: CarPlayLibrary?
    private static weak var connected: CarPlaySceneDelegate?

    static func configure(store: LibraryStore, player: PlaybackService, covers: UserCoverStore?) {
        library = CarPlayLibrary(store: store, player: player, covers: covers)
    }

    private var controller: CPInterfaceController?
    private let listen = CPListTemplate(title: "Listen", sections: [])
    private let downloaded = CPListTemplate(title: "Downloaded", sections: [])
    private var catalog = CarPlayCatalog(readable: [])
    private var libraryIndex = 0
    private var rows: [(CarPlayBook, CPListItem)] = []
    private var scan: Task<Void, Never>?
    private var artwork: Task<Void, Never>?
    private var boundary: Task<Void, Never>?
    private var presentedChapter: CarPlayChapterTarget?

    func templateApplicationScene(_ scene: CPTemplateApplicationScene, didConnect interfaceController: CPInterfaceController) {
        controller = interfaceController
        Self.connected = self
        let now = CPNowPlayingTemplate.shared
        now.upNextTitle = "Chapters"
        now.isUpNextButtonEnabled = false
        now.add(self)

        listen.tabTitle = "Listen"
        listen.tabImage = UIImage(systemName: "headphones")
        downloaded.tabTitle = "Downloaded"
        downloaded.tabImage = UIImage(systemName: "books.vertical")
        for list in [listen, downloaded] {
            list.showsSpinnerWhileEmpty = Self.library != nil
            list.emptyViewTitleVariants = Self.library == nil ? ["Library unavailable"] : ["Checking downloads"]
        }
        let root: CPTemplate = CPTabBarTemplate.maximumTabCount >= 2
            ? CPTabBarTemplate(templates: [listen, downloaded]) : downloaded
        interfaceController.setRootTemplate(root, animated: false) { [weak self] success, _ in
            if !success, let self, root !== self.downloaded {
                self.controller?.setRootTemplate(self.downloaded, animated: false) { _, _ in }
            }
        }
        observeLibrary()
        refresh()
    }

    func templateApplicationScene(_ scene: CPTemplateApplicationScene,
                                  didDisconnectInterfaceController interfaceController: CPInterfaceController) {
        guard controller === interfaceController else { return }
        scan?.cancel()
        artwork?.cancel()
        boundary?.cancel()
        controller = nil
        CPNowPlayingTemplate.shared.remove(self)
        guard Self.connected === self else { return }
        Self.connected = nil
        CPNowPlayingTemplate.shared.isUpNextButtonEnabled = false
        // Restore the normal system timeline. Disconnecting never pauses or replaces the player.
        Self.library?.player.checkpointProgress()
    }

    func sceneWillEnterForeground(_ scene: UIScene) {
        if Self.connected === self, scan == nil { refresh() }
    }

    /// Track library edits and completed downloads, not the player's frequent position writes.
    private func observeLibrary() {
        guard let library = Self.library else { return }
        withObservationTracking {
            _ = library.covers?.revision
            for book in library.store.books {
                _ = book.tracksData
                _ = book.audioDirectory
                _ = book.finished
                _ = book.lastPlayedAt
                _ = book.title
                _ = book.author
                _ = book.portableData
            }
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in
                guard let self, Self.connected === self else { return }
                self.observeLibrary()
                self.refresh()
            }
        }
    }

    private func refresh() {
        guard let library = Self.library, Self.connected === self else { return }
        scan?.cancel()
        scan = Task { [weak self] in
            let result = await library.catalog()
            guard !Task.isCancelled, let self, Self.connected === self else { return }
            self.scan = nil
            self.catalog = result
            self.displayBooks()
            library.player.checkpointProgress()
        }
    }

    private func displayBooks() {
        guard let library = Self.library else { return }
        artwork?.cancel()
        rows.removeAll()
        for list in [listen, downloaded] {
            list.showsSpinnerWhileEmpty = false
            list.emptyViewTitleVariants = ["No downloaded books"]
            list.emptyViewSubtitleVariants = ["Downloads from your iPhone will appear here."]
        }
        var sections: [CPListSection] = []
        var remaining = Int(CPListTemplate.maximumItemCount)
        for (title, books) in [(catalog.featuredTitle, catalog.featured), ("Recent", catalog.recent)] {
            guard remaining > 0, !books.isEmpty, sections.count < Int(CPListTemplate.maximumSectionCount) else { continue }
            let items = books.prefix(remaining).map(bookItem)
            sections.append(CPListSection(items: items, header: title, sectionIndexTitle: nil))
            remaining -= items.count
        }
        listen.updateSections(sections)
        let range = page(on: downloaded, count: catalog.downloaded.count, index: libraryIndex) { [weak self] index in
            self?.libraryIndex = index
            self?.displayBooks()
        }
        let items = catalog.downloaded[range].map(bookItem)
        downloaded.updateSections(items.isEmpty ? [] : [CPListSection(items: items)])

        // Decode at most one saved jacket at a time. Never fetch during a library browse.
        let size = CPListItem.maximumImageSize
        let scale = controller?.carTraitCollection.displayScale ?? 1
        let pixels = CGSize(width: size.width * scale, height: size.height * scale)
        artwork = Task { [rows] in
            var thumbnails: [String: UIImage] = [:]
            for (book, item) in rows {
                guard !Task.isCancelled else { return }
                if let image = thumbnails[book.id] { item.setImage(image); continue }
                guard let image = await library.savedCover(for: book),
                      let thumb = await image.byPreparingThumbnail(ofSize: pixels), !Task.isCancelled else { continue }
                thumbnails[book.id] = thumb
                item.setImage(thumb)
            }
        }
    }

    private func bookItem(_ book: CarPlayBook) -> CPListItem {
        let item = CPListItem(text: book.title, detailText: book.subtitle, image: UIImage(systemName: "book.closed"))
        if let progress = book.progress { item.playbackProgress = CGFloat(progress) }
        item.handler = { [weak self] _, done in
            defer { done() }
            guard let self, Self.connected === self, let library = Self.library, let controller = self.controller else { return }
            do {
                try library.prepare(book)
                if !library.player.isPlaying { library.player.play() }
                if controller.topTemplate !== CPNowPlayingTemplate.shared {
                    controller.pushTemplate(CPNowPlayingTemplate.shared, animated: true) { _, _ in }
                }
            } catch { self.unavailable() }
        }
        rows.append((book, item))
        return item
    }

    private func unavailable() {
        refresh()
        guard let controller, controller.presentedTemplate == nil else { return }
        let action = CPAlertAction(title: "OK", style: .cancel) { _ in }
        let title = Self.library?.player.isCasting == true ? "Kvekk is casting to another device." : "This recording is unavailable."
        controller.presentTemplate(CPAlertTemplate(titleVariants: [title], actions: [action]), animated: true) { _, _ in }
    }

    /// Keep long books and libraries reachable even when a vehicle limits the item count.
    /// In-place paging also keeps Chapters the only template pushed above Now Playing.
    private func page(on list: CPListTemplate, count: Int, index: Int, origin: Int = 0,
                      change: @escaping (Int) -> Void) -> Range<Int> {
        let limit = max(1, min(64, Int(CPListTemplate.maximumItemCount)))
        let range = CarPlayPage.range(count: count, index: index, origin: origin, limit: limit)
        var buttons: [CPBarButton] = []
        if range.lowerBound > 0 { buttons.append(CPBarButton(title: "Previous") { _ in change(range.lowerBound - 1) }) }
        if range.upperBound < count { buttons.append(CPBarButton(title: "Next") { _ in change(range.upperBound) }) }
        list.trailingNavigationBarButtons = buttons
        return range
    }
}

// MARK: - System Now Playing and chapter queue

extension CarPlaySceneDelegate {
    /// MPNowPlayingInfoCenter is shared by CarPlay and the system lock screen. Only
    /// adjust its presentation while connected, never the SwiftUI player's clock.
    static func decorate(_ info: inout [String: Any], player: PlaybackService) {
        guard let scene = connected, let library, library.player === player else { return }
        scene.boundary?.cancel()
        scene.presentedChapter = nil
        let now = CPNowPlayingTemplate.shared
        for (book, item) in scene.rows {
            let current = book.id == player.currentBookID && library.isCurrent(book)
            let playing = current && player.isPlaying
            if item.isPlaying != playing { item.isPlaying = playing }
            if current, let fraction = CarPlayBook.fraction(track: player.currentTrackIndex, seconds: player.positionSeconds,
                                                           durations: player.trackDurations) {
                item.playbackProgress = CGFloat(fraction)
                let subtitle = book.subtitle(progress: fraction)
                if item.detailText != subtitle { item.setDetailText(subtitle) }
            }
        }
        guard !player.chapterLoading, let id = player.currentBookID,
              let book = scene.catalog.downloaded.first(where: { $0.id == id }), library.isCurrent(book),
              let index = player.currentChapterIndex, player.chapterTitles.indices.contains(index),
              let clock = CarPlayChapterClock(chapter: player.chapters[index], track: player.currentTrackIndex,
                  seconds: player.positionSeconds, trackDuration: player.durationSeconds) else {
            now.isUpNextButtonEnabled = false
            return
        }
        scene.presentedChapter = CarPlayChapterTarget(book: book, index: index, chapter: clock.chapter)
        now.isUpNextButtonEnabled = player.chapters.count > 1
        info[MPMediaItemPropertyPlaybackDuration] = clock.chapter.durationSeconds
        info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = clock.elapsed
        info[MPNowPlayingInfoPropertyChapterNumber] = index
        info[MPNowPlayingInfoPropertyChapterCount] = player.chapters.count
        info[MPMediaItemPropertyArtist] = player.chapterTitles[index]
        if !book.author.isEmpty { info[MPMediaItemPropertyAlbumTitle] = book.author }

        // MediaPlayer extrapolates elapsed time between checkpoints. Wake only for an
        // embedded boundary that will arrive before the next normal service checkpoint.
        let delay = (clock.chapter.durationSeconds - clock.elapsed) / Double(player.effectiveRate)
        guard player.isPlaying, clock.chapter.endSeconds < player.durationSeconds,
              delay.isFinite, delay > 0, delay <= PlaybackMaintenanceSchedule.checkpointInterval else { return }
        scene.boundary = Task { [weak scene] in
            do { try await Task.sleep(for: .seconds(delay + 0.025)) } catch { return }
            guard let scene, scene === connected, !Task.isCancelled, player.isPlaying, library.isCurrent(book) else { return }
            player.checkpointProgress()
        }
    }

    static func seek(to elapsed: Double, player: PlaybackService) -> Bool {
        guard let scene = connected, let library, library.player === player, let target = scene.presentedChapter else { return false }
        // A stale chapter seek must never fall through to the service's whole-book seek.
        if !library.seek(target, elapsed: elapsed) { scene.unavailable() }
        return true
    }

    nonisolated func nowPlayingTemplateUpNextButtonTapped(_ nowPlayingTemplate: CPNowPlayingTemplate) {
        let sender = ObjectIdentifier(nowPlayingTemplate)
        Task { @MainActor [weak self] in self?.showChapters(from: sender) }
    }

    private func showChapters(from sender: ObjectIdentifier) {
        guard Self.connected === self, let controller, let top = controller.topTemplate, ObjectIdentifier(top) == sender,
              let target = presentedChapter else { return }
        let list = CPListTemplate(title: "Chapters", sections: [])
        let origin = CPListTemplate.maximumItemCount > 1 ? max(0, target.index - 1) : target.index
        displayChapters(of: target.book, in: list, index: target.index, origin: origin)
        controller.pushTemplate(list, animated: true) { _, _ in }
    }

    private func displayChapters(of book: CarPlayBook, in list: CPListTemplate, index: Int, origin: Int) {
        guard let library = Self.library, library.isCurrent(book), !library.player.chapterLoading else {
            list.emptyViewTitleVariants = ["Recording changed"]
            list.updateSections([])
            list.trailingNavigationBarButtons = []
            return
        }
        let player = library.player
        let range = page(on: list, count: player.chapters.count, index: index, origin: origin) { [weak self, weak list] index in
            guard let list else { return }
            self?.displayChapters(of: book, in: list, index: index, origin: origin)
        }
        let current = player.currentChapterIndex
        let items = range.map { index in
            let chapter = player.chapters[index]
            let target = CarPlayChapterTarget(book: book, index: index, chapter: chapter)
            let item = CPListItem(text: player.chapterTitles[index], detailText: clockLabel(chapter.durationSeconds))
            item.isPlaying = current == index
            item.handler = { [weak self, weak list] _, done in
                defer { done() }
                guard let self, Self.connected === self, let list, let controller = self.controller,
                      controller.topTemplate === list else { return }
                guard library.seek(target) else { self.unavailable(); return }
                if !player.isPlaying { player.play() }
                controller.popTemplate(animated: true) { _, _ in }
            }
            return item
        }
        list.updateSections([CPListSection(items: items)])
    }
}
