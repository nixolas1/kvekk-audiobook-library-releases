import Foundation

/// Only natural completion requests a finished-book route. User selection supersedes it.
struct AppPresentationRoutes {
    private(set) var pendingCompletedBookID: String?
    mutating func clearCompletion() { pendingCompletedBookID = nil }
    mutating func completed(_ bookID: String) { pendingCompletedBookID = bookID }
    mutating func selected(_ bookID: String?) {
        if let bookID, bookID != pendingCompletedBookID { pendingCompletedBookID = nil }
    }
    mutating func takeCompletion(active: Bool, playerPresented: Bool) -> String? {
        guard active, !playerPresented else { return nil }
        defer { pendingCompletedBookID = nil }
        return pendingCompletedBookID
    }
    static func marketplaceURL(_ url: URL) -> URL? {
        try? SourceInstallLinkRouter.parse(url).url
    }
}

struct MarketplaceRoute: Identifiable {
    let id = UUID()
    let url: URL
}

/// Details belong to the Player's own stack. Keep the recording ID that was
/// selected, even if another recording becomes active before Back is tapped.
struct PlayerNavigation {
    enum Destination: Hashable {
        case details(bookID: String)
        case bookmarks
        case history
    }

    var path: [Destination] = []

    mutating func details(for bookID: String) {
        let route = Destination.details(bookID: bookID)
        if path.last != route { path.append(route) }
    }

    mutating func returnToPlayer() { path.removeAll() }
}
