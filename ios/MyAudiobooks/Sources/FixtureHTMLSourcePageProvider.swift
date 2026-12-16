#if DEBUG
import Foundation

/// Original HTML and original-tone peer data for explicitly isolated QA; never a provider response.
struct FixtureHTMLSourcePageProvider: HTMLSourcePageProvider {
    let bundle: Bundle
    var localTorrent = false
    func page(_ url: URL, package: SourcePackage) async throws -> HTMLSourcePage {
        _ = try SourceURLPolicy.validate(url, hosts: package.hosts)
        guard package.id == "audiobookbay" else { throw SourceError.unknownSource }
        if localTorrent {
            // Original-tone QA deliberately tries a closed tracker before the live peer fixture.
            // UI tests need time to observe advancing playback and pause.
            // Keep the original 3s recording for the retained evidence suite.
            let extended = ProcessInfo.processInfo.arguments.contains("-extended-tone-fixture")
            let hash = extended ? "37cda7bcff76b67e9ed6f2c86303e12cc5150cb9" : "c62fc84615f7c734058bc0b5adf1409ee4c70fa1"
            let html: String
            if url.path.hasPrefix("/abss/") {
                html = "<html><div class='postTitle'><h1>Original tones - QA Author</h1></div><a href='magnet:?xt=urn:btih:\(hash)&amp;tr=http%3A%2F%2F127.0.0.1%3A46190%2Fannounce&amp;tr=http%3A%2F%2F127.0.0.1%3A46191%2Fannounce'>Magnet</a></html>"
            } else {
                html = "<html><h1 class='archiveTitle'>Original controlled source fixture</h1><div class='post'><div class='postTitle'><h2><a href='/abss/original-controlled-tones/'>Original tones - QA Author</a></h2></div><p style='text-align:center'>Original \(extended ? 12 : 3)-second tone fixture</p></div></html>"
            }
            return HTMLSourcePage(finalURL: url, status: 200, body: Data(html.utf8))
        }
        let name = url.path.hasPrefix("/abss/") ? "abb-public-detail" : "abb-public-search"
        guard let resource = bundle.url(forResource: name, withExtension: "html") else { throw SourceError.invalid("Missing original HTML fixture.") }
        return HTMLSourcePage(finalURL: url, status: 200, body: try Data(contentsOf: resource))
    }
}
#endif
