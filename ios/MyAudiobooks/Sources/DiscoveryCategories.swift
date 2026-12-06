import Foundation

struct DiscoveryCategory: Identifiable, Hashable, Sendable {
    let id: String
    let name: String
    let ancestors: [String]
    static func parse(_ data: Data) throws -> [Self] {
        guard data.count <= 4 * 1024 * 1024, let root = try JSONSerialization.jsonObject(with: data) as? [String: Any], let roots = root["categories"] as? [[String: Any]] else { throw SourceError.invalid("Audible categories changed.") }
        var result: [Self] = []; var seen = Set<String>()
        func walk(_ rows: [[String: Any]], path: [String]) {
            for row in rows where result.count < 3000 {
                guard let id = row["id"] as? String, let name = row["name"] as? String, !name.isEmpty,
                      id.range(of: "^[A-Za-z0-9-]{1,100}$", options: .regularExpression) != nil, seen.insert(id).inserted else { continue }
                result.append(Self(id: id, name: name, ancestors: path))
                if path.count + 1 < 5 { walk(row["children"] as? [[String: Any]] ?? [], path: path + [name]) }
            }
        }
        walk(roots, path: []); return result
    }
    static func match(_ topic: String, nodes: [Self]) -> Self? {
        let aliases = ["sci fi": "science fiction", "scifi": "science fiction", "thriller": "thriller suspense", "thrillers": "thriller suspense", "suspense": "thriller suspense", "biography": "biographies memoirs", "biographies": "biographies memoirs", "memoir": "biographies memoirs", "memoirs": "biographies memoirs", "mysteries": "mystery"]
        let normalized = LibraryProjection.normalize(topic), name = aliases[normalized] ?? normalized
        let crossovers = ["romance", "teen", "young adult", "children", "kids"]
        func penalty(_ node: Self) -> Int {
            let parents = node.ancestors.map(LibraryProjection.normalize)
            return parents.count - (["fantasy", "science fiction"].contains(name) && parents.contains("science fiction fantasy") ? 10 : 0) + (!crossovers.contains(name) && parents.contains(where: crossovers.contains) ? 10 : 0)
        }
        return nodes.filter { LibraryProjection.normalize($0.name) == name }.min { penalty($0) < penalty($1) }
    }
}
extension AudibleCatalogClient {
    func categories(market: AudibleMarket) async throws -> [DiscoveryCategory] {
        let data = try await transport.fetch(URL(string: "https://\(market.apiHost)/1.0/catalog/categories")!, hosts: [market.apiHost])
        return try DiscoveryCategory.parse(data)
    }
}
