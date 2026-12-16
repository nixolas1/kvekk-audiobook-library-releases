import Foundation

enum SearchAvailabilityBucket: Equatable, Sendable { case available, downloadSources, checkAccess, withoutSources }
struct SearchAvailabilityProvider: Sendable {
    let id: String
    let metadataOnly: Bool
    let canDownload: Bool
    init(_ package: SourcePackage) { id = package.id; metadataOnly = package.metadataOnly; canDownload = package.canDownload }
}
struct SearchAvailabilityGroup: Identifiable, Sendable {
    let group: SourceGroup
    let bucket: SearchAvailabilityBucket
    let message: String
    var id: String { group.id }
}
enum SearchAvailabilityProjection {
    /// Capability indicates a place to check files, never proof that this recording is playable.
    static func make(groups: [SourceGroup], providers: [SearchAvailabilityProvider], ownedAudibleIDs: Set<String>, marketplace: String?, order: SourceOrder? = nil) throws -> [SearchAvailabilityGroup] {
        let packages = Dictionary(providers.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        func priority(_ book: SourceBook) -> Int {
            let source = book.sourceID == "audible.catalog" || book.sourceID == "audible.owned" ? "audible" : book.sourceID
            guard let package = packages[source], !package.metadataOnly else { return 2 }
            if book.isAudibleRecording {
                return marketplace != nil && book.sourceMarketplace == marketplace && ownedAudibleIDs.contains(book.bookID) ? 0 : 2
            }
            return package.canDownload ? 1 : 2
        }
        return try groups.compactMap { group in
            try Task.checkCancellation()
            let activeOffers = group.offers.filter { !NativeSourceProviders.isHidden($0.sourceID) }
            guard !activeOffers.isEmpty else { return nil }
            let byAccess = activeOffers.enumerated().sorted { a, b in
                let ap = priority(a.element), bp = priority(b.element)
                return ap == bp ? a.offset < b.offset : ap < bp
            }.map(\.element)
            let bucket: SearchAvailabilityBucket
            let message: String
            switch byAccess.first.map(priority) ?? 2 {
            case 0: bucket = .available; message = "Owned in Your Audible Library • Download to Listen"
            case 1: bucket = .downloadSources; message = "Download Source • Files Checked on Open"
            default:
                if byAccess.contains(where: { $0.sourceID == "soulseek" && packages[$0.sourceID] != nil }) {
                    bucket = .checkAccess
                    message = "Peer recording • Check available files"
                } else if byAccess.contains(where: { (NativeSourceProviders.ids.contains($0.sourceID) || $0.sourceID == "no.deichman.libby") && packages[$0.sourceID] != nil }) {
                    bucket = .checkAccess
                    message = "Check access to this recording"
                } else {
                    bucket = .withoutSources
                    message = "Metadata or External Page • No In-App Audio Source"
                }
            }
            let ordered = order?.sorted(byAccess, id: { $0.sourceID }, metadata: { packages[$0.sourceID]?.metadataOnly == true }) ?? byAccess
            return SearchAvailabilityGroup(group: SourceGroup(id: group.id, offers: ordered), bucket: bucket, message: message)
        }
    }
}
