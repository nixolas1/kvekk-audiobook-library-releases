import Foundation
import Observation
import WebKit

enum LibbyBrowserProof {
    static func parent(_ result: [String: Any], loan: LibbyLoan) throws -> URL {
        guard let key = result["libraryKey"] as? String, !key.isEmpty,
              key == loan.libraryKey || loan.libraryKeys.contains(key),
              result["state"] as? String == "ready", result["cardID"] as? String == loan.cardID,
              result["titleID"] as? String == loan.titleID,
              loan.websiteID == nil || result["websiteID"] as? String == loan.websiteID,
              let raw = result["origin"] as? String, let origin = URL(string: raw),
              LibbyDownloadOrigin.player(origin), origin.path.isEmpty || origin.path == "/",
              origin.query == nil, origin.fragment == nil else { throw LibbyTransferError.wrongLoan }
        return origin
    }

    static func reader(_ snapshot: [String: Any], loan: LibbyLoan, origin: URL) throws -> (URL, LibbyAudioPlan) {
        guard let page = (snapshot["page"] as? String).flatMap(URL.init(string:)), LibbyDownloadOrigin.player(origin),
              LibbyDownloadOrigin.player(page), origin.host == page.host, let book = snapshot["book"] as? [String: Any],
              let title = snapshot["title"] as? String,
              LibbyDownloadLoan.normalizedTitle(title) == LibbyDownloadLoan.normalizedTitle(loan.title) else {
            throw LibbyTransferError.wrongLoan
        }
        let readerTitle = snapshot["titleID"] as? String ?? ""
        let readerLoan = snapshot["loanKey"] as? String ?? ""
        let expected = loan.cardID + "-" + loan.titleID
        let edition = (snapshot["reserveID"] as? String).flatMap(UUID.init(uuidString:))
        let required = loan.reserveID.flatMap(UUID.init(uuidString:))
        guard (readerTitle.isEmpty || readerTitle == loan.titleID), (readerLoan.isEmpty || readerLoan == expected),
              (loan.reserveID == nil || (required != nil && edition == required)),
              (required != nil && edition == required) || (readerTitle == loan.titleID && readerLoan == expected) else {
            throw LibbyTransferError.wrongLoan
        }
        return (page, try LibbyDownloadManifest.audio(book, web: page))
    }

    static func candidates(_ observed: [String], for part: LibbyAudioPart, web: URL, claimed: Set<String>) -> [URL] {
        var seen = Set<URL>()
        let urls = observed.reversed().compactMap(URL.init(string:)) + [part.url]
        return urls.filter { candidate in
            guard LibbyDownloadOrigin.media(candidate, player: web), !claimed.contains(candidate.path),
                  seen.insert(candidate).inserted else { return false }
            if candidate.host == web.host { return candidate.path == part.url.path }
            return !candidate.lastPathComponent.isEmpty && candidate.lastPathComponent == part.url.lastPathComponent
        }.sorted { rank($0, web: web) < rank($1, web: web) }
    }

    private static func rank(_ url: URL, web: URL) -> Int {
        if url.host != web.host { return 1 }
        return url.query?.isEmpty == false ? 0 : 2
    }
}

@MainActor @Observable final class LibbyBrowserSession: NSObject, WKNavigationDelegate, WKScriptMessageHandler, Identifiable {
    typealias Identity = @MainActor () throws -> LibbyDeviceIdentity
    let id = UUID()
    let jobID: UUID
    let loan: LibbyLoan
    private(set) var webView: WKWebView?
    private(set) var message = "Connecting to Libby…"
    private(set) var needsSignIn = false
    private(set) var signingIn = false
    private(set) var preparedParts = 0
    private(set) var totalParts = 0
    @ObservationIgnored private let onCancel: @MainActor () -> Void
    @ObservationIgnored private let handle = "__kvekkLoan_" + UUID().uuidString.replacingOccurrences(of: "-", with: "")
    @ObservationIgnored private var invalid = false
    @ObservationIgnored private var rejected = false
    @ObservationIgnored private var committed = false
    @ObservationIgnored private var readerOrigin: URL?
    @ObservationIgnored private var readerFrame: WKFrameInfo?
    @ObservationIgnored private var requestedSignIn = false

    init(jobID: UUID, loan: LibbyLoan, cancel: @escaping @MainActor () -> Void) {
        self.jobID = jobID
        self.loan = loan
        onCancel = cancel
        super.init()
    }

    func cancel() { if !invalid { onCancel() } }
    func signIn() { if needsSignIn && !invalid { requestedSignIn = true } }

    func invalidate() {
        guard !invalid else { return }
        invalid = true
        readerFrame = nil
        readerOrigin = nil
        if let view = webView {
            view.isUserInteractionEnabled = false
            view.accessibilityElementsHidden = true
            view.configuration.userContentController.removeScriptMessageHandler(forName: "kvekkReader")
            view.configuration.userContentController.removeAllUserScripts()
            view.navigationDelegate = nil
            view.stopLoading()
            if let url = view.url, LibbyDownloadOrigin.official(url) {
                view.callAsyncJavaScript("const s=window[handle]; if(s){s.closed=true;delete s.code;delete window[handle];}",
                                         arguments: ["handle": handle], in: nil, in: .page, completionHandler: nil)
            }
        }
        webView = nil
    }

    private func makeView() async throws -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.mediaTypesRequiringUserActionForPlayback = .all
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        // Filter resource URLs themselves. An if-domain check alone describes
        // the top-level page and could admit unrelated subresource origins.
        let list: WKContentRuleList = try await withCheckedThrowingContinuation { continuation in
            WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "kvekk.libby.official.v3",
                encodedContentRuleList: LibbyBrowserScripts.contentRules) { list, error in
                    if let list { continuation.resume(returning: list) }
                    else { continuation.resume(throwing: error ?? LibbyError.unsafeURL) }
                }
        }
        try Task.checkCancellation()
        guard !invalid else { throw CancellationError() }
        config.userContentController.add(list)
        config.userContentController.addUserScript(WKUserScript(source: LibbyBrowserScripts.listen,
            injectionTime: .atDocumentStart, forMainFrameOnly: false))
        config.userContentController.add(self, name: "kvekkReader")
        let view = WKWebView(frame: .zero, configuration: config)
        view.isUserInteractionEnabled = false
        view.accessibilityElementsHidden = true
        view.navigationDelegate = self
        webView = view
        return view
    }

    func resolve(client: LibbyClient, identity: @escaping Identity) async throws -> LibbyResolvedPlayer {
        guard let title = loan.titleURL, LibbyDownloadOrigin.official(title), loan.libraryKey != nil else {
            throw LibbyTransferError.browserRequired
        }
        _ = try identity()
        let view = try await makeView()
        let presentationDeadline = ContinuousClock.now.advanced(by: .seconds(15))
        while view.window == nil {
            try Task.checkCancellation()
            guard !invalid, ContinuousClock.now < presentationDeadline else { throw LibbyTransferError.browserExpired }
            try await Task.sleep(for: .milliseconds(100))
        }
        _ = try identity()
        view.load(URLRequest(url: title))
        let deadline = ContinuousClock.now.advanced(by: .seconds(180))
        while !committed {
            try Task.checkCancellation()
            guard !invalid, !rejected, ContinuousClock.now < deadline else { throw LibbyTransferError.browserExpired }
            try await Task.sleep(for: .milliseconds(150))
        }
        let origin = try await connect(view, client: client, identity: identity, deadline: deadline)
        readerOrigin = origin
        let proof = try await parent(view, action: "handshake", identity: identity)
        guard try LibbyBrowserProof.parent(proof, loan: loan) == origin else { throw LibbyTransferError.wrongLoan }
        let (web, plan) = try await snapshot(view, origin: origin, identity: identity)
        let player = try await collect(view, web: web, plan: plan, identity: identity)
        try await confirmParent(view, identity: identity)
        // A long preparation may outlive a return or renewal in the official app.
        try LibbyDownloadLoan.confirm(loan, in: await client.loans(identity: identity()))
        try await confirmParent(view, identity: identity)
        return player
    }

    private func check(_ view: WKWebView, identity: Identity) throws {
        try Task.checkCancellation()
        guard !invalid, !rejected, committed, view === webView, let url = view.url, LibbyDownloadOrigin.official(url),
              view.window != nil else { throw LibbyTransferError.browserExpired }
        _ = try identity()
    }

    private func parent(_ view: WKWebView, action: String, identity: Identity) async throws -> [String: Any] {
        try check(view, identity: identity)
        var libraries = loan.libraryKeys
        if let key = loan.libraryKey { libraries.insert(key) }
        let arguments: [String: Any] = ["handle": handle, "action": action, "cardID": loan.cardID, "titleID": loan.titleID,
                                        "libraries": Array(libraries), "website": loan.websiteID ?? ""]
        let result = try await view.callAsyncJavaScript(LibbyBrowserScripts.connect, arguments: arguments, in: nil, contentWorld: .page)
        try check(view, identity: identity)
        guard let proof = result as? [String: Any], let state = proof["state"] as? String, state != "changed" else {
            throw LibbyTransferError.wrongLoan
        }
        return proof
    }

    private func connect(_ view: WKWebView, client: LibbyClient, identity: Identity,
                         deadline: ContinuousClock.Instant) async throws -> URL {
        var action = "start"
        var delegated = false
        while ContinuousClock.now < deadline {
            let result = try await parent(view, action: action, identity: identity)
            action = "poll"
            switch result["state"] as? String {
            case "ready":
                setSignIn(false)
                return try LibbyBrowserProof.parent(result, loan: loan)
            case "opening":
                setSignIn(false)
                message = "Opening this loan in Libby…"
            case "code":
                guard !delegated, let code = result["code"] as? String,
                      code.range(of: #"^[0-9]{8}\z"#, options: .regularExpression) != nil else {
                    throw LibbyTransferError.wrongLoan
                }
                delegated = true
                let owner = try identity()
                try LibbyDownloadLoan.confirm(loan, in: await client.loans(identity: owner))
                try check(view, identity: identity)
                let current = try identity()
                guard current.fingerprint == owner.fingerprint else { throw LibbyError.staleOperation }
                let body = try JSONSerialization.data(withJSONObject: ["code": code, "role": "primary"])
                do {
                    _ = try await client.json(client.api.appending(path: "chip/clone/code"), identity: current.identity,
                                              method: "POST", body: body)
                    action = "approved"
                } catch {
                    try check(view, identity: identity)
                    action = "declined"
                }
            case "login":
                needsSignIn = true
                message = "Sign in with the library card for this loan."
                if requestedSignIn {
                    setSignIn(true)
                    action = "signIn"
                }
            case "syncing": message = "Syncing your Libby cards…"
            default: break
            }
            try await Task.sleep(for: .milliseconds(500))
        }
        throw LibbyTransferError.browserExpired
    }

    private func setSignIn(_ enabled: Bool) {
        needsSignIn = false
        signingIn = enabled
        webView?.isUserInteractionEnabled = enabled
        webView?.accessibilityElementsHidden = !enabled
    }

    private func confirmParent(_ view: WKWebView, identity: Identity) async throws {
        let result = try await parent(view, action: "verify", identity: identity)
        guard try LibbyBrowserProof.parent(result, loan: loan) == readerOrigin, readerFrame != nil else {
            throw LibbyTransferError.wrongLoan
        }
    }

    private func snapshot(_ view: WKWebView, origin: URL, identity: Identity) async throws -> (URL, LibbyAudioPlan) {
        let deadline = ContinuousClock.now.advanced(by: .seconds(20))
        while ContinuousClock.now < deadline {
            try check(view, identity: identity)
            if let readerFrame, let json = try await view.callAsyncJavaScript(LibbyBrowserScripts.snapshot,
                arguments: ["origin": origin.absoluteString], in: readerFrame, contentWorld: .page) as? String {
                guard json.utf8.count <= 4 * 1_024 * 1_024,
                      let result = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any] else {
                    throw LibbyError.invalidResponse
                }
                try await confirmParent(view, identity: identity)
                return try LibbyBrowserProof.reader(result, loan: loan, origin: origin)
            }
            try await Task.sleep(for: .milliseconds(250))
        }
        throw LibbyTransferError.browserExpired
    }

    private func collect(_ view: WKWebView, web: URL, plan: LibbyAudioPlan, identity: Identity) async throws -> LibbyResolvedPlayer {
        guard let readerFrame, let readerOrigin else { throw LibbyTransferError.wrongLoan }
        let deadline = ContinuousClock.now.advanced(by: .seconds(min(900, max(180, plan.parts.count * 20))))
        var claimed = Set<String>()
        var validators: [URL: String] = [:]
        var verified: [LibbyAudioPart] = []
        var direct = false
        totalParts = plan.parts.count
        for (index, part) in plan.parts.enumerated() {
            message = "Preparing part \(index + 1) of \(totalParts)…"
            var selected: LibbyAudioPart?
            for retry in 0...2 {
                try await confirmParent(view, identity: identity)
                guard ContinuousClock.now < deadline else { throw LibbyTransferError.browserExpired }
                var observed: [String] = []
                if !direct || retry > 0 {
                    let result = try await view.callAsyncJavaScript(LibbyBrowserScripts.seek,
                        arguments: ["origin": readerOrigin.absoluteString, "index": index], in: readerFrame, contentWorld: .page)
                    guard let urls = result as? [String] else {
                        try await Task.sleep(for: .milliseconds(400))
                        continue
                    }
                    observed = urls
                }
                let cookies = await view.configuration.websiteDataStore.httpCookieStore.allCookies()
                let candidates = LibbyBrowserProof.candidates(observed, for: part, web: web, claimed: claimed)
                for candidate in candidates.prefix(6) {
                    try check(view, identity: identity)
                    guard ContinuousClock.now < deadline else { throw LibbyTransferError.browserExpired }
                    do {
                        let probe = try await LibbyDownloadTransfer.probe(candidate, web: web, cookies: cookies)
                        try check(view, identity: identity)
                        if let expected = part.expectedBytes, expected != probe.bytes,
                           plan.parts.enumerated().contains(where: { $0.offset != index && $0.element.expectedBytes == probe.bytes }) {
                            continue
                        }
                        selected = LibbyAudioPart(url: candidate, expectedBytes: probe.bytes, durationSeconds: part.durationSeconds)
                        validators[candidate] = probe.validator
                        claimed.insert(candidate.path)
                        direct = candidate == part.url
                        break
                    } catch {
                        try check(view, identity: identity)
                    }
                }
                if selected != nil { break }
                try await Task.sleep(for: .milliseconds(500 * (retry + 1)))
            }
            guard let selected else { throw LibbyTransferError.browserExpired }
            verified.append(selected)
            preparedParts = verified.count
        }
        let cookies = await view.configuration.websiteDataStore.httpCookieStore.allCookies()
        return LibbyResolvedPlayer(plan: LibbyAudioPlan(parts: verified, chapters: plan.chapters), cookies: cookies,
                                   web: web, validators: validators, expiresAt: Date().addingTimeInterval(15 * 60))
    }

    func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard !invalid, webView === self.webView, let target = navigationAction.targetFrame,
              let url = navigationAction.request.url else { decisionHandler(.cancel); return }
        if target.isMainFrame {
            guard LibbyDownloadOrigin.official(url) else {
                rejected = true
                decisionHandler(.cancel)
                return
            }
        } else if !(LibbyDownloadOrigin.player(url) || LibbyDownloadOrigin.official(url) || url.absoluteString == "about:blank") {
            decisionHandler(.cancel)
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        // A new top-level document cannot inherit an earlier setup code or frame proof.
        if committed { rejected = true; readerFrame = nil }
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        guard !invalid, webView === self.webView, let url = webView.url, LibbyDownloadOrigin.official(url) else {
            rejected = true
            return
        }
        committed = true
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { rejected = true }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { rejected = true }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { rejected = true }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard !invalid, !rejected, committed, readerFrame == nil, let expected = readerOrigin,
              let view = webView, message.webView === view, let parent = view.url, LibbyDownloadOrigin.official(parent),
              message.name == "kvekkReader", message.body as? String == handle, !message.frameInfo.isMainFrame else { return }
        let source = message.frameInfo.securityOrigin
        guard source.protocol == "https", source.host == expected.host, source.port == 0 || source.port == 443 else { return }
        readerFrame = message.frameInfo
    }
}
