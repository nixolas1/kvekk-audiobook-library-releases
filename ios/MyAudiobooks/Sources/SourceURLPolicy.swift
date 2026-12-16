import Foundation

struct SourceURLPolicy {
    static func validate(_ url: URL, hosts: Set<String>) throws -> URL {
        guard url.scheme?.lowercased() == "https", let host = url.host?.lowercased(), hosts.contains(host), validateHost(host),
              url.user == nil, url.password == nil, url.fragment == nil, url.port == nil || url.port == 443,
              url.absoluteString.count <= 4096, !NativeSourceProviders.isHiddenArtwork(url) else { throw SourceError.invalid("The source requested an undeclared or unsafe URL.") }
        return url
    }
    static func validateHost(_ host: String) -> Bool {
        !NativeSourceProviders.isHiddenHost(host) && host == host.lowercased() && host.count <= 253 && host.range(of: "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$", options: .regularExpression) != nil &&
        !host.contains("..") && host.range(of: "\\.([0-9]+|0x[0-9a-f]+)$", options: .regularExpression) == nil && !["localhost", "local", "internal", "lan", "home", "onion", "arpa"].contains(String(host.split(separator: ".").last ?? ""))
    }
}

struct SourceURLTemplate: Sendable {
    let text: String
    let hosts: Set<String>
    let variables: Set<String>
    init(_ text: String, hosts: Set<String>, variables: Set<String>) throws {
        guard text.hasPrefix("https://"), !text.contains("#"), let slash = text.dropFirst(8).firstIndex(of: "/"),
              !text[..<slash].contains("{"), !text[..<slash].contains("}") else { throw SourceError.invalid("Source URL templates must have a fixed HTTPS host.") }
        self.text = text; self.hosts = hosts; self.variables = variables
        let regex = try NSRegularExpression(pattern: "\\{([A-Za-z][A-Za-z0-9_]{0,31})(:path)?\\}")
        let matches = regex.matches(in: text, range: NSRange(text.startIndex..., in: text))
        let ns = text as NSString
        var probe = text
        for match in matches.reversed() {
            let name = ns.substring(with: match.range(at: 1))
            guard variables.contains(name) else { throw SourceError.invalid("Unsupported template variable: \(name)") }
            let prefix = ns.substring(to: match.range.location)
            if prefix.contains("?") {
                guard match.range(at: 2).location == NSNotFound,
                      prefix.components(separatedBy: "&").last?.contains("=") == true else { throw SourceError.invalid("A template variable must fill a query value.") }
            } else if match.range(at: 2).location != NSNotFound {
                let end = match.range.location + match.range.length
                guard prefix.hasSuffix("/"), end == ns.length || ns.substring(from: end).hasPrefix("?") else { throw SourceError.invalid("A path variable must fill final path segments.") }
            }
            probe = (probe as NSString).replacingCharacters(in: match.range, with: "safe")
        }
        guard !probe.contains("{"), !probe.contains("}"), let url = URL(string: probe) else { throw SourceError.invalid("Malformed source URL template.") }
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
    }
    func expand(_ values: [String: String]) throws -> URL {
        let regex = try NSRegularExpression(pattern: "\\{([A-Za-z][A-Za-z0-9_]{0,31})(:path)?\\}")
        let ns = text as NSString
        var output = text
        let safe = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        for match in regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).reversed() {
            let key = ns.substring(with: match.range(at: 1))
            guard let raw = values[key]?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty, raw.count <= 1000 else { throw SourceError.invalid("The source omitted a required URL value: \(key)") }
            let path = match.range(at: 2).location != NSNotFound
            let pieces = path ? String(raw.drop(while: { $0 == "/" })).components(separatedBy: "/") : [raw]
            guard pieces.allSatisfy({ !$0.isEmpty && $0 != "." && $0 != ".." }) else { throw SourceError.invalid("The source returned an unsafe path.") }
            let encoded = pieces.map { $0.addingPercentEncoding(withAllowedCharacters: safe)! }.joined(separator: path ? "/" : "")
            output = (output as NSString).replacingCharacters(in: match.range, with: encoded)
        }
        guard let url = URL(string: output), !url.pathComponents.contains(".."), !url.pathComponents.contains(".") else { throw SourceError.invalid("The source returned an invalid URL.") }
        return try SourceURLPolicy.validate(url, hosts: hosts)
    }
}

final class SourceRedirectGuard: NSObject, URLSessionTaskDelegate {
    let hosts: Set<String>
    private var count = 0
    init(hosts: Set<String>) { self.hosts = hosts }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        count += 1
        guard count <= 6, let url = request.url, (try? SourceURLPolicy.validate(url, hosts: hosts)) != nil else { completionHandler(nil); return }
        completionHandler(request)
    }
}

protocol SourceTransport: Sendable {
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data
}
struct URLSessionSourceTransport: SourceTransport {
    var accept = "application/json"
    var maximumBytes = 8 * 1024 * 1024
    func fetch(_ url: URL, hosts: Set<String>) async throws -> Data {
        _ = try SourceURLPolicy.validate(url, hosts: hosts)
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false; configuration.urlCache = nil
        let session = URLSession(configuration: configuration, delegate: SourceRedirectGuard(hosts: hosts), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url); request.timeoutInterval = 25
        request.setValue(accept, forHTTPHeaderField: "Accept")
        let (bytes, response) = try await session.bytes(for: request)
        guard let http = response as? HTTPURLResponse, let finalURL = http.url else { throw SourceError.invalid("The source did not return an HTTP response.") }
        _ = try SourceURLPolicy.validate(finalURL, hosts: hosts)
        guard (200..<300).contains(http.statusCode) else { throw SourceError.response(http.statusCode) }
        let maximum = maximumBytes
        guard (1...8 * 1024 * 1024).contains(maximum) else { throw SourceError.tooLarge }
        guard response.expectedContentLength <= maximum else { throw SourceError.tooLarge }
        var data = Data(); data.reserveCapacity(32 * 1024)
        for try await byte in bytes {
            try Task.checkCancellation()
            guard data.count < maximum else { throw SourceError.tooLarge }
            data.append(byte)
        }
        return data
    }
}
