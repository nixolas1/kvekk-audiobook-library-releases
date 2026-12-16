import Foundation

enum SoulseekQuery {
    private static let stopwords: Set<String> = ["the", "a", "an", "of", "and", "in", "to", "by", "for"]

    static func clean(_ raw: String) -> String {
        String(raw.unicodeScalars.prefix(512))
            .replacingOccurrences(of: #"(?<=[\p{L}\p{N}])['’](?=[\p{L}\p{N}])"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #"[^\p{L}\p{N}]+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
    }

    static func terms(_ query: String) -> Set<String> {
        let words = Set(clean(query).lowercased().split(separator: " ").map(String.init))
        let significant = words.subtracting(stopwords)
        return significant.isEmpty ? words : significant
    }

    static func variants(for seed: SourceBook) -> [String] {
        func unnumbered(_ text: String) -> String {
            text.replacingOccurrences(of: #"(?i)(?:,?\s+(?:book|volume|vol\.?)\s+|\s*#)\d+(?:\.\d+)?\s*$"#,
                                       with: "", options: .regularExpression).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let pieces = seed.title.components(separatedBy: ":")
        let head = unnumbered(pieces.first ?? seed.title)
        let subtitle = pieces.dropFirst().first?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let series = clean(unnumbered(seed.series ?? "")).lowercased()
        let marketing = #"(?i)^(?:an?\s+)?(?:(?:military\s+)?science[ -]fiction|(?:[\p{L}-]+\s+){0,3}litrpg|fantasy)(?:\s+(?:adventure|novel|series|story))?$"#
        let isWork = !series.isEmpty && clean(head).lowercased() == series && !subtitle.isEmpty &&
            subtitle.range(of: marketing, options: .regularExpression) == nil
        let work = (isWork ? unnumbered(subtitle) : head)
            .replacingOccurrences(of: #"(?i)\s*[\[(][^()\[\]]*(?:book|vol\.?|volume|#|unabridged|edition)[^()\[\]]*[\])]\s*$"#,
                                  with: "", options: .regularExpression)
        let title = clean(work.isEmpty ? seed.title : work)
        let name = clean(seed.author)
        let author = ["unknown author", "unknown"].contains(name.lowercased()) ? "" : name
        func withAuthor(_ value: String) -> String {
            let titleWords = title.lowercased().split(separator: " ")
            let nameWords = value.lowercased().split(separator: " ")
            guard !nameWords.isEmpty, !titleWords.suffix(nameWords.count).elementsEqual(nameWords) else { return title }
            return clean(title + " " + value)
        }
        let surname = author.split(separator: " ").last.map(String.init) ?? ""
        var result: [String] = []
        for option in [withAuthor(author), withAuthor(surname), title] where !option.isEmpty && !result.contains(option) {
            result.append(option)
        }
        return result
    }

    static func fallback(_ raw: String) -> String? {
        let original = clean(raw)
        var words = original.split(separator: " ").map(String.init)
        guard words.filter({ !stopwords.contains($0.lowercased()) }).count >= 3 else { return nil }
        if let first = words.first, ["the", "a", "an"].contains(first.lowercased()) { words.removeFirst() }
        if words.count >= 3, !stopwords.contains(words[words.count - 2].lowercased()) {
            words.remove(at: words.count - 2)
        }
        let shorter = words.joined(separator: " ")
        return shorter == original ? nil : shorter
    }
}

enum SoulseekGrouping {
    private static let generic: Set<String> = [
        "audio", "audiobooks", "audiobook", "audio books", "books", "downloads", "complete", "shared",
        "mp3", "m4b", "flac", "music", "spoken word", "misc", "unknown", "various", "unabridged"
    ]
    private static let disc = #"(?i)^(?:disc|disk|cd|part|pt|tape)[ ._-]*\d{1,3}(?:\s*(?:of|/)\s*\d{1,3})?$"#
    private static let sample = #"(?i)^(?:\d+[\s._-]*)?(?:sample|preview|trailer|excerpt|teaser)(?:[\s._-]*\d+)?$"#
    private static func meaningful(_ component: String) -> Bool {
        !component.isEmpty && !component.hasPrefix("@@") && !component.hasSuffix(":") &&
            !generic.contains(component.lowercased()) && component.range(of: disc, options: .regularExpression) == nil
    }

    static func folder(_ file: SoulseekFile) -> String {
        var parent = file.normalized.components(separatedBy: "/").dropLast()
        if let leaf = parent.last, leaf.range(of: disc, options: .regularExpression) != nil,
           let previous = parent.dropLast().last, meaningful(previous) { parent = parent.dropLast() }
        // Loose files in the root of a share are not one multi-track book.
        guard let last = parent.last, parent.contains(where: meaningful) || last.range(of: disc, options: .regularExpression) != nil else {
            return file.normalized
        }
        return parent.joined(separator: "/")
    }

    private static func titleAndAuthor(_ path: String, first: SoulseekFile, query: String) -> (String, String) {
        let components = path.components(separatedBy: "/").filter(meaningful)
        let label = path == first.normalized ? first.stem : components.last ?? first.stem
        let clean = label.replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: #"(?i)\s*[\[(](?:\d+\s*k(?:bps)?|mp3|m4b|unabridged|abridged|flac|(?:read|narrated) by [^)\]]+)[\])]"#,
                                  with: "", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        let title = clean.isEmpty ? label : clean
        func looksLikeName(_ value: String) -> Bool {
            let words = value.split(separator: " ")
            return (2...5).contains(words.count) && !value.contains(where: \.isNumber) &&
                value.range(of: #"(?i)\b(?:the|of|and|book|series|narrated|read|part|by|unabridged|collection)\b"#,
                            options: .regularExpression) == nil
        }
        if let separator = title.range(of: " by ", options: [.caseInsensitive, .backwards]) {
            let left = String(title[..<separator.lowerBound]), right = String(title[separator.upperBound...])
            if !left.isEmpty, looksLikeName(right) { return (left, right) }
        }
        if let separator = title.range(of: " - ") {
            let left = String(title[..<separator.lowerBound]), right = String(title[separator.upperBound...])
            let startsWithLeft = SoulseekQuery.clean(query).lowercased().hasPrefix(SoulseekQuery.clean(left).lowercased() + " ")
            if looksLikeName(right), !left.isEmpty, (startsWithLeft || !looksLikeName(left)) { return (left, right) }
            if looksLikeName(left), !right.isEmpty { return (right, left) }
        }
        let queryWords = SoulseekQuery.terms(query)
        let author = components.dropLast().reversed().first {
            looksLikeName($0) && !SoulseekQuery.terms($0).isDisjoint(with: queryWords)
        }
        return (title, author ?? "")
    }

    private struct FolderKey: Hashable { let user: String; let path: String }
    private struct Group {
        var response: SoulseekResponse
        var files: [String: SoulseekFile] = [:]
        var conflicting = false
    }

    static func offers(for query: String, responses: [SoulseekResponse]) -> [SoulseekOffer] {
        let terms = SoulseekQuery.terms(query)
        guard !terms.isEmpty else { return [] }
        var groups: [FolderKey: Group] = [:]
        for response in responses where SoulseekIdentity.validUser(response.username) {
            for file in response.files where file.valid && file.stem.range(of: sample, options: .regularExpression) == nil {
                let key = FolderKey(user: response.username.lowercased(), path: folder(file))
                if let previous = groups[key]?.files[file.normalized], previous.size != file.size {
                    groups[key]?.conflicting = true
                    continue
                }
                groups[key, default: Group(response: response)].files[file.normalized] = file
                if response.hasSlot { groups[key]?.response = response }
            }
        }
        var ranked: [(SoulseekOffer, Int)] = []
        for (key, group) in groups where !group.conflicting && group.files.count <= 1000 {
            let files = group.files.values.sorted {
                let order = $0.normalized.compare($1.normalized, options: [.numeric, .caseInsensitive])
                return order == .orderedSame ? $0.path < $1.path : order == .orderedAscending
            }
            guard let first = files.first else { continue }
            if files.count == 1 && first.ext != "m4b" {
                if let seconds = first.seconds, seconds < 600, first.size < 15 * 1_048_576 { continue }
                if first.size < 3 * 1_048_576 && !key.path.localizedCaseInsensitiveContains("audiobook") { continue }
            }
            let words = SoulseekQuery.terms(first.stem + " " + String(key.path.suffix(255)))
            let matches = terms.filter { word in
                words.contains(word) || (word.count >= 3 && words.contains(where: { $0.hasPrefix(word) }))
            }.count
            guard matches * 2 >= terms.count else { continue }
            let (title, author) = titleAndAuthor(key.path, first: first, query: query)
            let peer = group.response
            let offer = SoulseekOffer(username: peer.username, folder: key.path, title: title, author: author,
                                      hasSlot: peer.hasSlot, speed: peer.speed, queue: peer.queue, files: files)
            guard offer.valid else { continue }
            var score = matches * 100
            if peer.hasSlot { score += 40 }
            if first.ext == "m4b" { score += 25 }
            if key.path.localizedCaseInsensitiveContains("audiobook") { score += 20 }
            if !terms.contains("collection"),
               title.range(of: #"(?i)\b(?:collection|omnibus|complete series|books? \d+\s*[-–]\s*\d+)\b"#,
                           options: .regularExpression) != nil { score -= 80 }
            ranked.append((offer, score))
        }
        ranked.sort {
            if $0.1 != $1.1 { return $0.1 > $1.1 }
            if $0.0.speed != $1.0.speed { return $0.0.speed > $1.0.speed }
            if $0.0.queue != $1.0.queue { return $0.0.queue < $1.0.queue }
            if $0.0.username != $1.0.username { return $0.0.username < $1.0.username }
            return $0.0.folder < $1.0.folder
        }
        return ranked.prefix(25).map(\.0)
    }
}
