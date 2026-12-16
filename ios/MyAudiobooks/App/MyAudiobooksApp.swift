import SwiftUI
import SwiftData

@main struct MyAudiobooksApp: App {
    private let container: ModelContainer?
    private let store: LibraryStore?
    private let recoverySource: LibraryRecoverySource?
    private let preferences: UserDefaults
    private let welcome: WelcomeState
    private let covers: UserCoverStore?
    @State private var player: PlaybackService
    private let initialPlaybackIntent: UUID
    @State private var weeklyBackup: WeeklyBackupManager? = nil
    @State private var downloads: DownloadStore?
    @State private var torrents: NativeTorrentStore?
    @State private var torBox: TorBoxAccountService
    @State private var torBoxTransfers: TorBoxTransferStore?
    @State private var accounts: AudibleAccountService
    @State private var languagePreferences: LanguagePreferences
    @State private var libraryThing: LibraryThingService
    @State private var releaseAgenda: ReleaseAgendaStore
    private let releaseNotificationDelegate: ReleaseNotificationDelegate
    @State private var libby: LibbyAccountService
    @State private var libbyDownloads: LibbyDownloadCoordinator?
    @State private var audiobookshelf: AudiobookshelfService?
    @State private var audiobookshelfDownloads: AudiobookshelfDownloads?
    @State private var audiobookshelfProgress: AudiobookshelfProgressOutbox?
    @State private var audiobookshelfUploader: AudiobookshelfUploader?
    @State private var casting: CastSessionController? = nil
    @State private var catalog: SourceCatalog
    @State private var sourceAccounts: HTMLSourceAccountService
    @State private var manualAudio: ManualAudioStore
    @State private var manualCleanupError: String?
    @State private var sourceInstallError: String?
    @State private var showPlayer = false
    @State private var launchDestinationClaimed = false
    @State private var marketplaceRoute: MarketplaceRoute?
    @Environment(\.scenePhase) private var scenePhase

    init() {
        let launchArguments = ProcessInfo.processInfo.arguments
        var preferences = UserDefaults.standard
        var accountNamespace = "personal"
        #if DEBUG
        if let index = launchArguments.firstIndex(of: "-qa-library"), launchArguments.indices.contains(index + 1),
           let name = UUID(uuidString: launchArguments[index + 1])?.uuidString {
            preferences = UserDefaults(suiteName: "app.mybooks.qa." + name) ?? .standard
            accountNamespace = "qa." + name
        }
        #endif
        let existingLibraryURL: URL? = accountNamespace.hasPrefix("qa.") ? URL.applicationSupportDirectory.appending(path: "QA/" + String(accountNamespace.dropFirst(3)) + "/library.store") : nil
        self.welcome = WelcomeState(defaults: preferences, existingInstallation: WelcomeState.hasExistingInstallation(defaults: preferences, libraryURL: existingLibraryURL))
        var torBoxAPI: any TorBoxServing = TorBoxAPI()
        #if DEBUG
        if accountNamespace.hasPrefix("qa."), launchArguments.contains("-torbox-fixtures") { torBoxAPI = FixtureTorBoxAPI() }
        #endif
        let torBox = TorBoxAccountService(secrets: KeychainAccountSecretStore(namespace: accountNamespace), defaults: preferences, api: torBoxAPI)
        self._torBox = State(initialValue: torBox)
        let audibleAccounts = AudibleAccountService(defaults: preferences, keychainNamespace: accountNamespace)
        self._accounts = State(initialValue: audibleAccounts)
        let libbyAccount = LibbyAccountService(secrets: KeychainAccountSecretStore(namespace: accountNamespace), preferences: preferences)
        self._libby = State(initialValue: libbyAccount)
        self.preferences = preferences
        self._languagePreferences = State(initialValue: LanguagePreferences(defaults: preferences))
        self._libraryThing = State(initialValue: LibraryThingService(defaults: preferences, secretStore: KeychainAccountSecretStore(namespace: accountNamespace)))
        let agenda = ReleaseAgendaStore(defaults: preferences)
        self._releaseAgenda = State(initialValue: agenda)
        self.releaseNotificationDelegate = ReleaseNotificationDelegate(store: agenda)
        let playback = PlaybackService(defaults: preferences)
        initialPlaybackIntent = playback.manualIntentGeneration
        self._player = State(initialValue: playback)
        let sourceAccounts = HTMLSourceAccountService(secrets: KeychainAccountSecretStore(namespace: accountNamespace))
        self._sourceAccounts = State(initialValue: sourceAccounts)
        self._manualAudio = State(initialValue: ManualAudioStore(secrets: KeychainAccountSecretStore(namespace: accountNamespace), defaults: preferences))
        var client = SourceClient(htmlPages: sourceAccounts, audibleMarket: { await audibleAccounts.market })
        #if DEBUG
        if launchArguments.contains("-source-fixtures") { client = SourceClient(transport: FixtureSourceTransport(bundle: .main), htmlPages: FixtureHTMLSourcePageProvider(bundle: .main, localTorrent: SourceFixturePolicy.localTorrentAllowed), allowLocalTorrentFixture: SourceFixturePolicy.localTorrentAllowed) }
        #endif
        // Isolated source fixtures must never fall through to a real account
        // adapter, even when the test searches every enabled catalog.
        var useNativeAccounts = true
        #if DEBUG
        useNativeAccounts = !launchArguments.contains("-source-fixtures")
        #endif
        let providers = useNativeAccounts ? NativeSourceProviders.make(defaults: preferences,
            secrets: KeychainAccountSecretStore(namespace: accountNamespace)) : []
        let catalog = SourceCatalog(client: client, defaults: preferences, accountService: sourceAccounts, nativeProviders: providers)
        #if DEBUG
        if !useNativeAccounts && SourceFixturePolicy.localTorrentAllowed {
            catalog.acceptTerms("audiobookbay")
            catalog.setEnabled("audiobookbay", true)
        }
        if accountNamespace.hasPrefix("qa."), launchArguments.contains("-seed-series-read-fixture") {
            catalog.enabledIDs = []
        }
        #endif
        self._catalog = State(initialValue: catalog)
        var pendingRecovery: LibraryRecoverySource?
        do {
            let schema = Schema(versionedSchema: LibrarySchema.self)
            var configuration = ModelConfiguration(schema: schema)
            var audioRoot: URL?
            #if DEBUG
            let arguments = ProcessInfo.processInfo.arguments
            if let index = arguments.firstIndex(of: "-qa-library") {
                guard arguments.indices.contains(index + 1),
                      let name = UUID(uuidString: arguments[index + 1])?.uuidString else {
                    throw CocoaError(.fileReadInvalidFileName)
                }
                let root = URL.applicationSupportDirectory.appending(path: "QA", directoryHint: .isDirectory)
                    .appending(path: name, directoryHint: .isDirectory)
                try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
                configuration = ModelConfiguration(schema: schema, url: root.appending(path: "library.store"))
                audioRoot = root.appending(path: "Audio", directoryHint: .isDirectory)
            }
            #endif
            pendingRecovery = LibraryRecoverySource(storeURL: configuration.url, namespace: accountNamespace)
            let container = try ModelContainer(for: schema, migrationPlan: LibraryMigrationPlan.self, configurations: [configuration])
            let store = try LibraryStore(container: container, audioRoot: audioRoot, frogRewards: playback.listeningActivity.frogRewards)
            self.container = container
            self.store = store
            self._weeklyBackup = State(initialValue: WeeklyBackupManager(store: store, player: playback,
                defaults: preferences, backgroundEnabled: accountNamespace == "personal"))
            self._libbyDownloads = State(initialValue: LibbyDownloadCoordinator(account: libbyAccount, library: store,
                root: store.audioRoot.deletingLastPathComponent().appending(path: "LibbyDownloads"), defaults: preferences))
            let abs = AudiobookshelfService(library: store, secrets: KeychainAccountSecretStore(namespace: accountNamespace),
                root: store.audioRoot.deletingLastPathComponent().appending(path: "Audiobookshelf"))
            self._audiobookshelf = State(initialValue: abs)
            let absProgress = AudiobookshelfProgressOutbox(service: abs, defaults: preferences)
            self._audiobookshelfProgress = State(initialValue: absProgress)
            playback.onConfirmedListening = { [weak absProgress, weak playback] bookID, track, position, elapsed in
                absProgress?.record(bookID: bookID, trackIndex: track, positionSeconds: position, confirmedSeconds: elapsed,
                    startPositionSeconds: playback?.lastConfirmedStartPosition, startedAt: playback?.lastConfirmedStartedAt)
            }
            playback.onPlaybackPositionIntent = { [weak absProgress] bookID, track, position, finished in
                absProgress?.record(bookID: bookID, trackIndex: track, positionSeconds: position, confirmedSeconds: 0, finished: finished)
            }
            self._audiobookshelfUploader = State(initialValue: AudiobookshelfUploader(service: abs))
            self._casting = State(initialValue: CastSessionController(player: playback, library: store))
            self._audiobookshelfDownloads = State(initialValue: AudiobookshelfDownloads(service: abs, library: store,
                root: abs.root.appending(path: "Downloads")))
            self.covers = UserCoverStore(root: store.audioRoot.deletingLastPathComponent())
            let downloadNetworkPolicy = DownloadNetworkPolicy(library: store)
            let downloads = DownloadStore(library: store, defaults: preferences, networkPolicy: downloadNetworkPolicy)
            self._downloads = State(initialValue: downloads)
            catalog.connectDownloads(downloads, store: store)
            var allowTorrentFixture = false
            #if DEBUG
            allowTorrentFixture = accountNamespace.hasPrefix("qa.") && launchArguments.contains("-torrent-fixture")
            #endif
            let fixturePermission = allowTorrentFixture
            self._torrents = State(initialValue: NativeTorrentStore(library: store, defaults: preferences, networkPolicy: downloadNetworkPolicy,
                engineFactory: { NativeTorrentEngine(allowLocalFixture: fixturePermission) }))
            self._torBoxTransfers = State(initialValue: TorBoxTransferStore(account: torBox, library: store, defaults: preferences))
            self.recoverySource = nil

            // A car scene can request playback before the phone window mounts.
            playback.onCheckpoint = { [weak store] id, track, position in
                store?.checkpoint(bookID: id, trackIndex: track, position: position)
            }
            playback.onPlaybackStarted = { [weak store] id in
                store?.markPlayed(bookID: id)
            }
            playback.onHistoryEvent = { [weak store] event in
                do { try store?.recordHistory(event: event) } catch { store?.errorMessage = error.localizedDescription }
            }
            playback.onCompleted = { [weak store] id in
                guard let store, let book = store.books.first(where: { $0.id == id }) else { return }
                store.setFinished(book, true)
            }
            CarPlaySceneDelegate.configure(store: store, player: playback, covers: self.covers)
        } catch {
            self._libbyDownloads = State(initialValue: nil)
            self._audiobookshelf = State(initialValue: nil)
            self._audiobookshelfProgress = State(initialValue: nil)
            self._audiobookshelfUploader = State(initialValue: nil)
            self._audiobookshelfDownloads = State(initialValue: nil)
            self._torrents = State(initialValue: nil)
            self._torBoxTransfers = State(initialValue: nil)
            self.container = nil
            self.store = nil
            self.covers = nil
            self.recoverySource = pendingRecovery
        }
    }
    var body: some Scene {
        WindowGroup {
            if let store, let downloads, let torBoxTransfers, let torrents {
                RootView(store: store, player: player, catalog: catalog, preferences: preferences, welcome: welcome,
                         setupSuspended: marketplaceRoute != nil, showPlayer: $showPlayer,
                         onDestinationSelected: { launchDestinationClaimed = true })
                    .background(LibbyBrowserPresentationHost())
                    .environment(\.userCovers, covers)
                    .environment(store)
                    .environment(accounts)
                    .environment(libby)
                    .environment(languagePreferences)
                    .environment(libraryThing)
                    .environment(releaseAgenda)
                    .environment(\.libbyDownloads, libbyDownloads)
                    .environment(\.audiobookshelf, audiobookshelf)
                    .environment(\.audiobookshelfDownloads, audiobookshelfDownloads)
                    .environment(\.audiobookshelfProgress, audiobookshelfProgress)
                    .environment(\.audiobookshelfUploader, audiobookshelfUploader)
                    .environment(\.castController, casting)
                    .environment(sourceAccounts)
                    .environment(manualAudio)
                    .environment(torBox)
                    .environment(torBoxTransfers)
                    .environment(downloads)
                    .environment(catalog)
                    .environment(torrents)
                    .environment(player)
                    .environment(weeklyBackup)
                    .defaultAppStorage(preferences)
                    .alert("Source link", isPresented: Binding(get: { sourceInstallError != nil }, set: { if !$0 { sourceInstallError = nil } })) {
                        Button("OK") { sourceInstallError = nil }
                    } message: { Text(sourceInstallError ?? "") }
                    .onChange(of: store.stateRevision) { _, _ in
                        downloads.networkPolicy.refreshFromPortableSettings()
                        do { try manualAudio.removeLocatorsForMissingBooks(library: store) }
                        catch { manualCleanupError = "A private download link could not be cleaned up. Try again after reopening the app." }
                    }
                    .alert("Download link", isPresented: Binding(get: { manualCleanupError != nil }, set: { if !$0 { manualCleanupError = nil } })) {
                        Button("OK") { manualCleanupError = nil }
                    } message: { Text(manualCleanupError ?? "") }
                    .onChange(of: catalog.enabledIDs, initial: true) { _, enabled in releaseAgenda.reconcileScope(enabled: enabled, market: accounts.market.id) }
                    .onChange(of: accounts.market.id) { _, market in releaseAgenda.reconcileScope(enabled: catalog.enabledIDs, market: market) }
                    .onChange(of: scenePhase) { _, phase in
                        player.setSceneActive(phase == .active)
                        audiobookshelfProgress?.setActive(phase == .active)
                        if phase == .active {
                            catalog.sceneBecameActive()
                            weeklyBackup?.sceneBecameActive()
                            releaseAgenda.reconcileScope(enabled: catalog.enabledIDs, market: accounts.market.id)
                        }
                        if phase != .active { player.checkpointProgress() }
                        if phase == .background { libbyDownloads?.handleBackground(); audiobookshelfDownloads?.handleBackground() }
                    }
                    .onChange(of: audiobookshelf?.generation) { _, _ in audiobookshelfDownloads?.disconnect(); audiobookshelfUploader?.cancel(); player.invalidateRemotePlayback() }
                    .onChange(of: libby.accountGeneration) { _, _ in libbyDownloads?.accountChanged() }
                    .onOpenURL { url in
                        launchDestinationClaimed = true
                        let target: URL
                        do { target = try SourceInstallLinkRouter.parse(url).url }
                        catch { sourceInstallError = error.localizedDescription; return }
                        showPlayer = false
                        Task { @MainActor in
                            try? await Task.sleep(for: .milliseconds(350))
                            marketplaceRoute = MarketplaceRoute(url: target)
                        }
                    }
                    .sheet(item: $marketplaceRoute) { route in
                        NavigationStack {
                            SourceMarketplaceView(catalog: catalog, initialURL: route.url)
                                .toolbar { ToolbarItem(placement: .topBarLeading) { Button("Done") { marketplaceRoute = nil } } }
                        }
                    }
                    .task { [store, downloads, torBoxTransfers] in
                        do { try manualAudio.removeLocatorsForMissingBooks(library: store) }
                        catch { manualCleanupError = "A private download link could not be cleaned up. Try again after reopening the app." }
                        player.setSceneActive(scenePhase == .active)
                        if scenePhase == .active { weeklyBackup?.sceneBecameActive() }
                        accounts.onLibrarySnapshot = { [weak store] snapshot in
                            guard let store else { throw LibraryError.missingBook }
                            _ = try AudibleLibrarySyncCoordinator(store: store).apply(snapshot)
                        }
                        accounts.onAccountChanged = { [weak downloads] in
                            downloads?.discardTransientPlans(sourceIDs: ["audible", "audible.owned"])
                        }
                        torBox.onAccountChanged = { [weak downloads, weak torBoxTransfers] in
                            torBoxTransfers?.accountChanged()
                            downloads?.discardTransientPlans(acquisitionProvider: "torbox")
                        }
                        downloads.resolve = { [weak store, weak downloads, networkPolicy = downloads.networkPolicy,
                                                manualAudio, torBox, catalog, accounts] job in
                            if job.acquisitionProvider == ManualAudioStore.provider {
                                guard let store else { throw LibraryError.missingBook }
                                return try await manualAudio.refreshedPlan(job: job, library: store, networkPolicy: networkPolicy)
                            }
                            if job.acquisitionProvider == "torbox" {
                                return try await TorBoxDownloadResolver.plan(job: job, account: torBox)
                            }
                            guard let store, let book = store.books.first(where: { $0.id == job.bookID }) else { throw SourceError.unknownSource }
                            if job.acquisitionProvider == "direct" {
                                guard let downloads else { throw SourceError.unknownSource }
                                return try downloads.directPlan(for: job)
                            }
                            if let provider = catalog.provider(job.sourceID) {
                                guard let offer = job.acquisitionBook, offer.sourceID == job.sourceID,
                                      offer.bookID == job.sourceBookID, job.libraryRecordID == book.persistentModelID else {
                                    throw DownloadFailure.invalid("This recording no longer matches its saved download.")
                                }
                                if let plan = try await provider.refreshDownload(job) { return plan }
                            }
                            if ["audible", "audible.owned"].contains(job.sourceID) {
                                if let offer = job.acquisitionBook {
                                    return try await AudibleDownloadAdapter.plan(offer: offer, account: accounts, alternate: job.descriptors.first?.protectionKind == "aax")
                                }
                                guard book.sourceBookID == job.sourceBookID, ["audible", "audible.owned"].contains(book.sourceID ?? "") else { throw SourceError.invalid("The Audible recording no longer matches this download.") }
                                return try await AudibleDownloadAdapter.plan(book: book, store: store, account: accounts,
                                    alternate: job.descriptors.first?.protectionKind == "aax")
                            }
                            guard let package = catalog.package(job.sourceID) else {
                                if job.sourceID.isEmpty { throw DownloadFailure.invalid("This older link download has no saved locator. Add the audio link again; existing library audio was kept.") }
                                throw SourceError.unknownSource
                            }
                            // Older jobs stored only identity. Never hydrate an alternate recording
                            // with narrator, size or duration from the destination library book.
                            let seed = job.acquisitionBook ?? SourceBook(sourceID: job.sourceID, bookID: job.sourceBookID,
                                title: job.title, author: book.author, summary: "", coverURL: nil,
                                series: nil, narrator: nil, releaseDate: nil, durationSeconds: 0, sizeBytes: 0,
                                price: nil, availability: nil, tags: [])
                            let detailed = try await catalog.details(seed)
                            let acquisition = try await catalog.resolve(detailed)
                            if case .stream(let stream) = acquisition {
                                return DownloadPlan(allowedHosts: package.hosts, stream: stream)
                            }
                            guard case .files(let files) = acquisition else { throw DownloadFailure.invalid("This source no longer offers downloadable audio.") }
                            let selected = try SourceDownloadSelection.refresh(files, selectedFilenames: job.descriptors.map(\.filename))
                            return DownloadPlan(files: selected.map { DownloadFile(url: $0.url, filename: $0.url.lastPathComponent, title: $0.title, expectedBytes: $0.expectedBytes) }, allowedHosts: package.hosts)
                        }

                        #if DEBUG
                        if preferences !== UserDefaults.standard,
                           ProcessInfo.processInfo.arguments.contains("-seed-series-read-fixture"), store.books.isEmpty {
                            for index in 1...3 {
                                let title = index == 3 ? "The Lantern Road 3: Beyond the Mountains and the Far Northern Sea" : "The Lantern Road \(index)"
                                let book = LibraryBook(id: "series-read-\(index)", title: title, author: "QA Author")
                                book.sourceID = "qa"; book.sourceBookID = "lantern-\(index)"; book.series = "Lantern Saga #\(index)"
                                store.context.insert(book)
                            }
                            let other = LibraryBook(id: "series-read-other", title: "Another Journey", author: "QA Author")
                            other.sourceID = "qa"; other.sourceBookID = "other-1"; other.series = "Other Saga #1"
                            store.context.insert(other)
                            do { try store.context.save(); try store.reload(); store.didPersistState() }
                            catch { store.errorMessage = error.localizedDescription }
                        }
                        if ProcessInfo.processInfo.arguments.contains("-seed-chapter-fixture"), store.books.isEmpty,
                           let fixture = Bundle.main.url(forResource: "chapters", withExtension: "m4b") {
                            await store.importAudio([fixture])
                        }
                        if ProcessInfo.processInfo.arguments.contains("-seed-fixture"), store.books.isEmpty {
                            do {
                                let bookID = await store.importAudio([try AudioFixture.make()])
                                // Only a validated -qa-library UUID selects a nonstandard suite.
                                if let bookID, let covers, preferences !== UserDefaults.standard,
                                   ProcessInfo.processInfo.arguments.contains("-seed-fixture-cover") {
                                    try await covers.replace(data: AudioFixture.cover(), bookID: bookID) {
                                        store.books.contains { $0.id == bookID }
                                    }
                                }
                            }
                            catch { store.errorMessage = error.localizedDescription }
                        }
                        if ProcessInfo.processInfo.arguments.contains("-qa-player-presentation"),
                           let index = ProcessInfo.processInfo.arguments.firstIndex(of: "-qa-library"),
                           ProcessInfo.processInfo.arguments.indices.contains(index + 1),
                           UUID(uuidString: ProcessInfo.processInfo.arguments[index + 1]) != nil,
                           let book = store.books.first, store.hasAudio(book) {
                            let durations = book.tracks.map(\.duration)
                            let chapters = durations.enumerated().flatMap { index, duration in
                                PlaybackTimeline.chapters(track: index, filename: book.title, duration: duration, raw: [])
                            }
                            showPlayer = player.seedPresentation(bookID: book.id, title: book.title, trackDurations: durations, position: 2, chapters: chapters)
                        }
                        #endif
                        guard !Task.isCancelled, !launchDestinationClaimed else { return }
                        launchDestinationClaimed = true
                        let competing = showPlayer || player.currentBookID != nil || player.manualIntentGeneration != initialPlaybackIntent ||
                            marketplaceRoute != nil ||
                            releaseAgenda.pendingRoute != nil || welcome.disposition == .pending || sourceInstallError != nil ||
                            manualCleanupError != nil
                        if let book = store.lastListenToRestore(competingDestination: competing) {
                            do { try player.load(bookID: book.id, title: book.title, urls: store.urls(for: book),
                                                 trackIndex: book.trackIndex, positionSeconds: book.positionSeconds, trackTitles: book.tracks.map(\.title))
                                showPlayer = true
                            }
                            catch { store.errorMessage = error.localizedDescription }
                        }
                    }
            } else {
                LibraryRecoveryView(source: recoverySource)
            }
        }
    }

}

#if DEBUG
enum AudioFixture {
    static func make() throws -> URL {
        // A deterministic quiet tone, never a bundled pretend audiobook or network dependency.
        let url = URL.temporaryDirectory.appending(path: "Listening fixture.wav")
        let rate = 22050
        let samples = rate * 90
        var data = Data()
        func ascii(_ s: String) { data.append(contentsOf: s.utf8) }
        func u32(_ n: UInt32) { var n = n.littleEndian; withUnsafeBytes(of: &n) { data.append(contentsOf: $0) } }
        func u16(_ n: UInt16) { var n = n.littleEndian; withUnsafeBytes(of: &n) { data.append(contentsOf: $0) } }
        ascii("RIFF"); u32(UInt32(36 + samples * 2)); ascii("WAVEfmt "); u32(16); u16(1); u16(1)
        u32(UInt32(rate)); u32(UInt32(rate * 2)); u16(2); u16(16); ascii("data"); u32(UInt32(samples * 2))
        for i in 0..<samples {
            let value = Int16(sin(Double(i) * 2 * .pi * 220 / Double(rate)) * 1000)
            u16(UInt16(bitPattern: value))
        }
        try data.write(to: url, options: .atomic)
        return url
    }
}
#endif
