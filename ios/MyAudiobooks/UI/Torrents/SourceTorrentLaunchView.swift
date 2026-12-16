import SwiftUI

struct SourceTorrentLaunchView: View {
    let request: SourceTorrentRequest
    @Environment(LibraryStore.self) private var library
    @Environment(PlaybackService.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @Environment(NativeTorrentStore.self) private var torrents
    @Environment(TorBoxTransferStore.self) private var cloud
    @Environment(TorBoxAccountService.self) private var account
    @State private var route: SourceTorrentRoute?
    @State private var connecting = false
    @State private var submission = UUID()
    @State private var message: String?

    var body: some View {
        Group {
            switch route {
            case .native(let id): NativeTorrentDetailView(id: id)
            case .torBox(let id): TorBoxTransferDetailView(id: id)
            case .downloads: DownloadsView(store: library, player: player).navigationTitle("Downloads")
            case .chooseProvider:
                ListenerFlow {
                    Section {
                        Button("Download on This Phone", systemImage: "iphone") { choose(.native) }
                            .accessibilityIdentifier("torrent-provider-native")
                        Button(account.isSignedIn ? "Use TorBox" : "Connect TorBox", systemImage: "cloud") {
                            if account.isSignedIn { choose(.torBox) } else { connecting = true }
                        }.accessibilityIdentifier("torrent-provider-cloud")
                    } header: { Text(request.book.title) } footer: {
                        Text("This phone connects directly to torrent peers. TorBox sends the magnet link to your cloud account. Change your choice in Profile under Downloads.")
                    }
                }.navigationTitle("How to download").navigationBarTitleDisplayMode(.inline)
            case nil:
                if let message {
                    ContentUnavailableView("Couldn’t start download", systemImage: "exclamationmark.triangle", description: Text(message))
                } else { ProgressView("Preparing transfer…") }
            }
        }
        .sheet(isPresented: $connecting) {
            NavigationStack {
                TorBoxAccountView(service: account, onConnected: { connecting = false; choose(.torBox) })
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { connecting = false } } }
            }
        }
        .task(id: submission) {
            guard route == nil, message == nil else { return }
            do {
                let result = try await SourceTorrentRouter.start(request, library: library, downloads: downloads,
                                                                  torrents: torrents, cloud: cloud, account: account)
                try Task.checkCancellation()
                route = result
            } catch is CancellationError { }
            catch { message = error.localizedDescription }
        }
    }

    private func choose(_ provider: TorrentProviderChoice) {
        account.chooseProvider(provider)
        route = nil
        submission = UUID()
    }
}
