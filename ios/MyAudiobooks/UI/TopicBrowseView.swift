import SwiftUI

struct TopicBrowseView: View {
    let topic: String
    @State var catalog: SourceCatalog
    @Bindable var store: LibraryStore
    @Bindable var player: PlaybackService
    @State private var query = ""
    @State private var showPlayer = false
    var body: some View {
        CatalogSearchView(catalog: catalog, store: store, player: player, showPlayer: $showPlayer, query: $query, browseTopic: topic)
            .task { if query.isEmpty { query = topic; catalog.browse(topic) } }
            .sheet(isPresented: $showPlayer) { PlayerView(player: player, store: store) }
    }
}
