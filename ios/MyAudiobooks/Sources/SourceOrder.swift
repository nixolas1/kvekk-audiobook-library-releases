import Foundation

/// Persist stable source identifiers only. A move reuses the visible slots in
/// the complete order, so removing and reinstalling an add-on keeps its place.
struct SourceOrder: Equatable, Sendable {
    static let key = "sources.order.v1"
    static let standard = [
        "audible", "audiobookbay", "soulseek", "audiobookshelf", "no.deichman.libby",
        "downpour", "kobo", "librofm", "org.archive.librivox", "org.librivox.official"
    ]
    let preferred: [String]
    private let ranks: [String: Int]

    init(_ saved: [String] = []) {
        preferred = Self.unique(saved.filter { id in
            id.range(of: #"^[a-z0-9][a-z0-9._-]{2,63}\z"#, options: .regularExpression) != nil
        })
        let order = Self.unique(preferred + Self.standard)
        ranks = Dictionary(uniqueKeysWithValues: order.enumerated().map { ($0.element, $0.offset) })
    }

    static func canonical(_ id: String) -> String {
        switch id {
        case "audible.owned", "audible.library", "audible.catalog": return "audible"
        case "libby", "libby.loan", "libby.owned": return "no.deichman.libby"
        default: return id
        }
    }

    private static func unique(_ ids: [String]) -> [String] {
        var seen = Set<String>()
        return ids.map(canonical).filter { !NativeSourceProviders.isHidden($0) && seen.insert($0).inserted }
    }

    func sorted<Value>(_ values: [Value], id: (Value) -> String, metadata: (Value) -> Bool) -> [Value] {
        values.filter { !NativeSourceProviders.isHidden(id($0)) }.sorted { lhs, rhs in
            let left = metadata(lhs), right = metadata(rhs)
            if left != right { return !left }
            return (ranks[Self.canonical(id(lhs))] ?? .max) < (ranks[Self.canonical(id(rhs))] ?? .max)
        }
    }

    func moved(visible: [String], from indices: IndexSet, to destination: Int) -> Self {
        let current = Self.unique(visible)
        guard !indices.isEmpty, !indices.contains(where: { !current.indices.contains($0) }),
              (0...current.count).contains(destination), current.count == visible.count else { return self }
        let selection = indices.map { current[$0] }
        var next = current.enumerated().filter { !indices.contains($0.offset) }.map(\.element)
        next.insert(contentsOf: selection, at: destination - indices.prefix { $0 < destination }.count)
        guard next != current else { return self }
        let complete = Self.unique(preferred + Self.standard + current)
        let shown = Set(current)
        var iterator = next.makeIterator()
        return Self(complete.map { shown.contains($0) ? iterator.next() ?? $0 : $0 })
    }
}
