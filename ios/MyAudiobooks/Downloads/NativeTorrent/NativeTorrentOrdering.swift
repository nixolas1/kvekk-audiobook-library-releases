import Foundation

/// Android sourcePathOrder + naturalOrder, retaining original metadata indices for priorities.
enum NativeTorrentOrdering {
    static func sorted(_ files: [NativeTorrentFile]) -> [NativeTorrentFile] {
        files.sorted { a, b in let order = compare(a.path, b.path); return order == 0 ? a.index < b.index : order < 0 }
    }
    private static func compare(_ lhs: String, _ rhs: String) -> Int {
        let a = tokens(lhs.replacingOccurrences(of: "\\", with: "/").lowercased()), b = tokens(rhs.replacingOccurrences(of: "\\", with: "/").lowercased())
        for (left, right) in zip(a, b) {
            let order: Int
            if left.unicodeScalars.first.map(CharacterSet.decimalDigits.contains) == true && right.unicodeScalars.first.map(CharacterSet.decimalDigits.contains) == true {
                let x = String(left.drop(while: { $0 == "0" })), y = String(right.drop(while: { $0 == "0" }))
                let l = x.isEmpty ? "0" : x, r = y.isEmpty ? "0" : y
                order = l.count == r.count ? lexical(l, r) : (l.count < r.count ? -1 : 1)
            } else { order = lexical(left, right) }
            if order != 0 { return order }
        }
        return a.count == b.count ? 0 : (a.count < b.count ? -1 : 1)
    }
    private static func tokens(_ text: String) -> [String] {
        var result: [String] = [], token = "", wasDigit: Bool?
        for scalar in text.unicodeScalars {
            let digit = (48...57).contains(scalar.value)
            if let wasDigit, wasDigit != digit { result.append(token); token = "" }
            token.unicodeScalars.append(scalar); wasDigit = digit
        }
        if !token.isEmpty { result.append(token) }
        return result
    }
    private static func lexical(_ lhs: String, _ rhs: String) -> Int {
        if lhs.utf16.elementsEqual(rhs.utf16) { return 0 }
        return lhs.utf16.lexicographicallyPrecedes(rhs.utf16) ? -1 : 1
    }
}
