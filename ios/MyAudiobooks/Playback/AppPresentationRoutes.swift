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
