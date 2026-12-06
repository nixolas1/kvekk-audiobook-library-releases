import Foundation

struct DiscoveryQuery: Hashable, Sendable {
    enum Kind: String, Sendable { case series, author, topic }
    let kind: Kind
    let value: String
}
enum DiscoveryQueryPlanner {
    static func queries(authors: [String], series: [String], topics: [String]) -> [DiscoveryQuery] {
        let pools: [[DiscoveryQuery]] = [series.sorted().map { DiscoveryQuery(kind: .series, value: $0) },
            Array(Set(authors.flatMap(LibraryPresentation.authors))).sorted().map { DiscoveryQuery(kind: .author, value: $0) },
            topics.map { DiscoveryQuery(kind: .topic, value: $0) }]
        var result: [DiscoveryQuery] = [], seen = Set<String>()
        for index in 0..<(pools.map(\.count).max() ?? 0) {
            for pool in pools where pool.indices.contains(index) {
                let target = pool[index]
                if !target.value.isEmpty && seen.insert(target.value.lowercased()).inserted { result.append(target) }
            }
        }
        return result
    }
}
