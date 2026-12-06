import Foundation
import SharedCore

/// Bounded native equivalent of Android's Audible taxonomy matching.
enum AudibleCategories {
    struct Node: Equatable, Sendable { let id: String; let name: String; let ancestors: [String] }
    static func parse(_ data: Data) throws -> [Node] {
        guard data.count <= 3_000_000, let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let categories = root["categories"] as? [[String: Any]] else { throw SourceError.invalid("Audible returned unreadable categories.") }
        var nodes: [Node] = []
        func walk(_ rows: [[String: Any]], path: [String]) {
            for row in rows where nodes.count < 3_000 {
                guard let id = row["id"] as? String, !id.isEmpty, id.count <= 200,
                      let name = row["name"] as? String, !name.isEmpty, name.count <= 200 else { continue }
                nodes.append(Node(id: id, name: name, ancestors: path))
                if path.count + 1 < 5, let children = row["children"] as? [[String: Any]] { walk(children, path: path + [name]) }
            }
        }
        walk(categories, path: []); return nodes
    }
    static func match(_ topic: String, nodes: [Node]) -> Node? {
        let aliases = ["sci fi": "science fiction", "scifi": "science fiction", "thriller": "thriller suspense", "thrillers": "thriller suspense", "suspense": "thriller suspense", "biography": "biographies memoirs", "biographies": "biographies memoirs", "memoir": "biographies memoirs", "memoirs": "biographies memoirs", "mysteries": "mystery"]
        let value = CatalogRules().normalize(text: topic), wanted = aliases[value] ?? value
        guard !wanted.isEmpty else { return nil }
        let crossovers = Set(["romance", "teen", "young adult", "children", "kids"])
        func penalty(_ node: Node) -> Int {
            let parents = node.ancestors.map { CatalogRules().normalize(text: $0) }
            let home = ["fantasy", "science fiction"].contains(wanted) && parents.contains("science fiction fantasy")
            return parents.count - (home ? 10 : 0) + (!crossovers.contains(wanted) && !crossovers.isDisjoint(with: parents) ? 10 : 0)
        }
        return nodes.enumerated().filter { CatalogRules().normalize(text: $0.element.name) == wanted }
            .min { let a = penalty($0.element), b = penalty($1.element); return a == b ? $0.offset < $1.offset : a < b }?.element
    }
}

actor AudibleCategoryCache {
    static let shared = AudibleCategoryCache()
    private var cached: [String: [AudibleCategories.Node]] = [:]
    func nodes(market: AudibleMarket, transport: any SourceTransport) async throws -> [AudibleCategories.Node] {
        if let nodes = cached[market.id] { return nodes }
        let url = URL(string: "https://\(market.apiHost)/1.0/catalog/categories")!
        let nodes = try AudibleCategories.parse(await transport.fetch(url, hosts: [market.apiHost]))
        try Task.checkCancellation(); cached[market.id] = nodes; return nodes
    }
}
