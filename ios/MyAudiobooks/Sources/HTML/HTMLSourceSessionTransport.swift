import Foundation

private final class HTMLNoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
}
struct URLSessionHTMLSourceTransport: HTMLSourceSessionTransport {
    static let maximumBytes = 3 * 1024 * 1024
    func get(_ input: URL, hosts: Set<String>, cookieHosts: Set<String>, cookies: [HTMLSourceCookie]) async throws -> HTMLSourcePage {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false; configuration.httpCookieStorage = nil
        configuration.urlCache = nil; configuration.urlCredentialStorage = nil
        let session = URLSession(configuration: configuration, delegate: HTMLNoRedirect(), delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var url = try SourceURLPolicy.validate(input, hosts: hosts)
        var jar = cookies.filter { $0.isValid(hosts: cookieHosts, now: Date()) }
        do {
            for hop in 0...5 {
                try Task.checkCancellation()
                var request = URLRequest(url: url); request.timeoutInterval = 25
                request.setValue("text/html,application/xhtml+xml", forHTTPHeaderField: "Accept")
                request.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 26_0 like Mac OS X) AppleWebKit/605.1.15 Version/26.0 Mobile/15E148 Safari/604.1", forHTTPHeaderField: "User-Agent")
                if let host = url.host?.lowercased(), cookieHosts.contains(host) {
                    let header = jar.filter { $0.matches(url) && $0.isValid(hosts: cookieHosts, now: Date()) }.map { $0.name + "=" + $0.value }.joined(separator: "; ")
                    if !header.isEmpty { request.setValue(header, forHTTPHeaderField: "Cookie") }
                }
                let (bytes, response) = try await session.bytes(for: request)
                guard let http = response as? HTTPURLResponse, let final = http.url else { throw SourceError.invalid("The source did not return a supported response.") }
                _ = try SourceURLPolicy.validate(final, hosts: hosts)
                guard final == url else { throw SourceError.invalid("An unexpected source redirect was refused.") }
                if let responseHost = url.host?.lowercased(), cookieHosts.contains(responseHost) {
                    let headers = http.allHeaderFields.reduce(into: [String: String]()) { $0[String(describing: $1.key)] = String(describing: $1.value) }
                    for cookie in HTTPCookie.cookies(withResponseHeaderFields: headers, for: url) {
                        let host = cookie.domain.lowercased().hasPrefix(".") ? String(cookie.domain.lowercased().dropFirst()) : cookie.domain.lowercased()
                        guard host == responseHost else { continue }
                        jar.removeAll { $0.host == host && $0.name == cookie.name && $0.path == cookie.path }
                        if let accepted = HTMLSourceCookie(cookie, allowedHosts: cookieHosts) { jar.append(accepted) }
                    }
                    guard jar.count <= 64 else { throw HTMLSourceSessionError.invalid }
                }
                if [301, 302, 303, 307, 308].contains(http.statusCode) {
                    guard hop < 5, let location = http.value(forHTTPHeaderField: "Location"), let next = URL(string: location, relativeTo: url)?.absoluteURL else {
                        throw SourceError.invalid("The source redirected too many times or omitted its destination.")
                    }
                    // GET only. Rebuild every header for the next approved HTTPS host; never forward credentials blindly.
                    url = try SourceURLPolicy.validate(next, hosts: hosts)
                    continue
                }
                guard response.expectedContentLength <= Self.maximumBytes else { throw SourceError.tooLarge }
                if let type = http.mimeType?.lowercased(), !["text/html", "application/xhtml+xml", "text/plain"].contains(type) {
                    throw SourceError.invalid("The source returned a page format this integration does not support.")
                }
                var data = Data(); data.reserveCapacity(32 * 1024)
                for try await byte in bytes {
                    try Task.checkCancellation()
                    guard data.count < Self.maximumBytes else { throw SourceError.tooLarge }; data.append(byte)
                }
                return HTMLSourcePage(finalURL: final, status: http.statusCode, body: data, cookies: jar)
            }
            throw SourceError.invalid("The source redirected too many times.")
        } catch is CancellationError { throw CancellationError() }
        catch let error as SourceError { throw error }
        catch let error as HTMLSourceSessionError { throw error }
        catch { throw SourceError.invalid("The source could not be reached. Try again later.") }
    }
}
struct URLSessionHTMLSourcePageProvider: HTMLSourcePageProvider {
    let transport: any HTMLSourceSessionTransport
    init(transport: any HTMLSourceSessionTransport = URLSessionHTMLSourceTransport()) { self.transport = transport }
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        try await transport.get(url, hosts: package.hosts, cookieHosts: [], cookies: [])
    }
}
