import Foundation

struct SourceInstallLinkRoute: Identifiable {
    let url: URL
    let id = UUID()
}

enum SourceInstallLinkRouter {
    static func parse(_ url: URL) throws -> SourceInstallLinkRoute {
        guard url.absoluteString.utf8.count <= 8192, url.scheme?.lowercased() == "myaudiobooks",
              url.host?.lowercased() == "install", url.path.isEmpty || url.path == "/",
              url.user == nil, url.password == nil, url.port == nil, url.fragment == nil,
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let items = components.queryItems, items.count == 1, items[0].name == "url",
              let value = items[0].value, let target = URL(string: value), let host = target.host else {
            throw SourceError.invalid("This source installation link is invalid.")
        }
        _ = try SourceURLPolicy.validate(target, hosts: [host])
        return SourceInstallLinkRoute(url: target)
    }
}
