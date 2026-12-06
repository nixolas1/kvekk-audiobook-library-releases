import Foundation
import WebKit

struct LibbyResolvedPlayer: Sendable {
    let plan: LibbyAudioPlan
    let cookies: [HTTPCookie]
}
/// A fresh, nonpersistent official player session. It never receives the account
/// bearer token; only the provider-issued player passport is loaded here.
@MainActor final class LibbyPlayerResolver: NSObject, WKNavigationDelegate {
    private var webView: WKWebView?
    private var rejectedNavigation = false
    func resolve(_ authorization: LibbyPlaybackAuthorization) async throws -> LibbyResolvedPlayer {
        guard LibbyProtocol.trustedPlayer(authorization.web) else { throw LibbyError.unsafeURL }
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        configuration.mediaTypesRequiringUserActionForPlayback = .all
        let capture = """
        window.__kvekkMedia=[];
        const keep=u=>{try{const x=new URL(u,location.href);if(x.protocol==='https:'&&x.host===location.host&&x.search)window.__kvekkMedia.push(x.href)}catch(e){}};
        new PerformanceObserver(l=>l.getEntries().forEach(e=>keep(e.name))).observe({entryTypes:['resource']});
        const mute=()=>document.querySelectorAll('audio,video').forEach(a=>{a.muted=true;a.pause()});
        new MutationObserver(mute).observe(document,{childList:true,subtree:true});
        """
        configuration.userContentController.addUserScript(WKUserScript(source: capture, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        let rules = """
        [{"trigger":{"url-filter":".*"},"action":{"type":"block"}},
         {"trigger":{"url-filter":"^https://","if-domain":["libbyapp.com","*.libbyapp.com","overdrive.com","*.overdrive.com"]},"action":{"type":"ignore-previous-rules"}}]
        """
        let ruleList: WKContentRuleList = try await withCheckedThrowingContinuation { continuation in
            WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "kvekk.libby.publisher-only.v1", encodedContentRuleList: rules) { rules, error in
                if let rules { continuation.resume(returning: rules) } else { continuation.resume(throwing: error ?? LibbyError.unsafeURL) }
            }
        }
        configuration.userContentController.add(ruleList)
        let view = WKWebView(frame: .zero, configuration: configuration); view.navigationDelegate = self; webView = view; rejectedNavigation = false
        defer { view.stopLoading(); view.navigationDelegate = nil; view.loadHTMLString("", baseURL: nil); webView = nil }
        var entry = URLComponents(url: authorization.web, resolvingAgainstBaseURL: false)!
        entry.percentEncodedQuery = authorization.message
        guard let entryURL = entry.url else { throw LibbyError.unsafeURL }
        view.load(URLRequest(url: entryURL))
        let deadline = ContinuousClock.now.advanced(by: .seconds(90))
        var book: [String: Any]?
        while ContinuousClock.now < deadline {
            try Task.checkCancellation(); guard !rejectedNavigation else { throw LibbyError.unsafeURL }
            if let html = try? await view.evaluateJavaScript("document.documentElement.outerHTML") as? String,
               let decoded = try? LibbyProtocol.decodePlayer(html, web: authorization.web) { book = decoded; break }
            try await Task.sleep(for: .milliseconds(200))
        }
        guard let book else { throw LibbyError.unavailable }
        let original = try LibbyProtocol.audio(book, web: authorization.web)
        // The official player obtains its own authorized signed part URLs. No
        // signature, cookie or media URL is synthesized by the application.
        for index in original.parts.indices {
            try Task.checkCancellation()
            guard ContinuousClock.now < deadline else { throw LibbyError.unavailable }
            _ = try? await view.evaluateJavaScript("if(window.BIF&&BIF.objects&&BIF.objects.compass){BIF.objects.compass.at({floc:\(Double(index)+0.1)}).seek();} document.querySelectorAll('audio,video').forEach(a=>{a.muted=true;a.pause()});")
            try await Task.sleep(for: .milliseconds(250))
        }
        let observed = (try? await view.evaluateJavaScript("window.__kvekkMedia||[]")) as? [String] ?? []
        let urls = observed.compactMap(URL.init(string:)).filter { LibbyProtocol.trustedPlayer($0) && $0.host == authorization.web.host }
        let parts = original.parts.map { part -> LibbyAudioPart in
            let signed = urls.last { $0.path == part.url.path }
            return LibbyAudioPart(url: signed ?? part.url, expectedBytes: part.expectedBytes, durationSeconds: part.durationSeconds)
        }
        let cookies = await configuration.websiteDataStore.httpCookieStore.allCookies()
        return LibbyResolvedPlayer(plan: LibbyAudioPlan(parts: parts, chapters: original.chapters), cookies: cookies)
    }
    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction, decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url,
              url.absoluteString == "about:blank" || LibbyProtocol.trustedPlayer(url) || url.host == "libbyapp.com" && url.scheme == "https" else {
            rejectedNavigation = true; decisionHandler(.cancel); return
        }
        decisionHandler(.allow)
    }
}
