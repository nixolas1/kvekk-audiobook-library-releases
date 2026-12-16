import Foundation

protocol HooplaTransport: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, Int)
}

private final class HooplaNoRedirects: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private final class HooplaHTTP: HooplaTransport {
    private let session: URLSession

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.urlCache = nil
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.timeoutIntervalForRequest = 20
        configuration.timeoutIntervalForResource = 35
        session = URLSession(configuration: configuration, delegate: HooplaNoRedirects(), delegateQueue: nil)
    }

    deinit { session.invalidateAndCancel() }

    func send(_ request: URLRequest) async throws -> (Data, Int) {
        let (stream, response) = try await session.bytes(for: request)
        let limit = 4 * 1024 * 1024
        guard let http = response as? HTTPURLResponse, http.url == request.url,
              http.expectedContentLength <= limit else { throw HooplaError.response }
        var body = Data()
        for try await byte in stream {
            try Task.checkCancellation()
            guard body.count < limit else { throw HooplaError.response }
            body.append(byte)
        }
        return (body, http.statusCode)
    }
}

struct HooplaClient: Sendable {
    private let transport: any HooplaTransport

    init(transport: (any HooplaTransport)? = nil) { self.transport = transport ?? HooplaHTTP() }

    private func makeRequest(_ path: String, method: String, token: String? = nil, patronID: String? = nil) throws -> URLRequest {
        guard let url = URL(string: "https://" + HooplaID.gateway + path),
              url.host == HooplaID.gateway, url.user == nil, url.password == nil, url.port == nil else {
            throw HooplaError.response
        }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.httpShouldHandleCookies = false
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token {
            guard HooplaID.validToken(token) else { throw HooplaError.signIn }
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        }
        if let patronID {
            guard token != nil, HooplaID.valid(patronID) else { throw HooplaError.changed }
            request.setValue(patronID, forHTTPHeaderField: "patron-id")
        }
        if path == "/graphql" {
            request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            request.setValue(HooplaID.website, forHTTPHeaderField: "Origin")
            request.setValue(HooplaID.website + "/", forHTTPHeaderField: "Referer")
            for field in ["binge-pass-external-enabled", "binge-pass-internal-enabled",
                          "external-promos-enabled", "traditional-manga-enabled"] {
                request.setValue("true", forHTTPHeaderField: field)
            }
        } else {
            request.setValue("WWW", forHTTPHeaderField: "app")
            request.setValue("2.1", forHTTPHeaderField: "ws-api")
            request.setValue("5.13.4", forHTTPHeaderField: "hoopla-version")
        }
        return request
    }

    private func send(_ request: URLRequest) async throws -> Data {
        do {
            try Task.checkCancellation()
            let (data, status) = try await transport.send(request)
            try Task.checkCancellation()
            switch status {
            case 200..<300: return data
            case 401, 403: throw HooplaError.signIn
            case 429: throw HooplaError.limited
            default: throw HooplaError.response
            }
        } catch let error as HooplaError { throw error }
        catch is CancellationError { throw CancellationError() }
        catch {
            try Task.checkCancellation()
            // URL and server error descriptions can contain user or card identifiers.
            throw HooplaError.network
        }
    }

    private func graph(_ query: String, variables: [String: Any] = [:], session: HooplaSession? = nil) async throws -> SourceJSON {
        if let session, !session.isValid { throw HooplaError.changed }
        var request = try makeRequest("/graphql", method: "POST", token: session?.token, patronID: session?.patronID)
        request.httpBody = try JSONSerialization.data(withJSONObject: ["query": query, "variables": variables])
        return try HooplaProtocol.graphData(await send(request))
    }

    private static let recording = """
        id title subtitle artKey seconds abridged releaseDate isbn
        kind { id name } primaryArtist { name } authors { name } readers { name } series { name }
        """
    private static let lending = """
        status licenseType circulation { id dueDate isRenewable patron { id } }
        """

    func search(_ text: String, genre: Bool = false) async throws -> [SourceBook] {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if genre && !HooplaID.valid(value) { throw HooplaError.response }
        guard !value.isEmpty else { return [] }
        let criteria: [String: Any] = [
            "kindId": 8, (genre ? "genreId" : "q"): value,
            "pagination": ["page": 1, "pageSize": 24]
        ]
        let data = try await graph("""
            query SearchAudiobooks($criteria: SearchCriteria!) {
              search(criteria: $criteria) { found hits { \(Self.recording) } }
            }
            """, variables: ["criteria": criteria])
        return try HooplaProtocol.search(data)
    }

    func genres() async throws -> [SourceTopicReference] {
        let data = try await graph("""
            query GetAudioGenres {
              genres(criteria: { pagination: { page: 1, pageSize: 25 }, kindId: "8", audience: ANY, type: CAROUSEL }) { id name }
            }
            """)
        return try HooplaProtocol.genres(data)
    }

    private func title(_ id: String, session: HooplaSession?) async throws -> SourceJSON {
        guard HooplaID.product(id) != nil else { throw HooplaError.invalidTitle }
        return try await graph("""
            query TitleDetail($id: ID!) {
              title(criteria: { id: $id }) {
                \(Self.recording) synopsis year publisher { name }
                \(session == nil ? "" : Self.lending)
              }
            }
            """, variables: ["id": id], session: session)
    }

    func detail(_ id: String) async throws -> SourceBook {
        try HooplaProtocol.detail(await title(id, session: nil), expectedID: id)
    }

    func offer(_ id: String, session: HooplaSession, scope: UUID) async throws -> HooplaOffer {
        let data = try await title(id, session: session)
        return try HooplaProtocol.offer(data, expectedID: id, patronID: session.patronID, scope: scope)
    }

    func shelf(session: HooplaSession, scope: UUID) async throws -> HooplaShelf {
        var shelf = HooplaShelf()
        var seen = Set<String>()
        for page in 1...10 {
            let data = try await graph("""
                query CurrentlyBorrowed {
                  currentlyBorrowed(criteria: { pagination: { page: \(page), pageSize: 50 }, audience: ANY }) {
                    \(Self.recording) \(Self.lending)
                  }
                  remainingBorrows { borrowsRemaining instantBorrowsRemaining flexBorrowsRemaining }
                }
                """, session: session)
            let batch = try HooplaProtocol.shelf(data, patronID: session.patronID, scope: scope)
            if page == 1 { shelf.allowance = batch.allowance }
            for offer in batch.loans {
                guard seen.insert(offer.id).inserted else { throw HooplaError.response }
                shelf.loans.append(offer)
            }
            if data["currentlyBorrowed"].array.count < 50 { return shelf }
        }
        throw HooplaError.response
    }

    func token(email: String, password: String) async throws -> String {
        let username = email.trimmingCharacters(in: .whitespacesAndNewlines)
        let allowed = CharacterSet(charactersIn: "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~")
        guard !username.isEmpty, !password.isEmpty,
              let name = username.addingPercentEncoding(withAllowedCharacters: allowed),
              let encoded = password.addingPercentEncoding(withAllowedCharacters: allowed) else { throw HooplaError.signIn }
        var request = try makeRequest("/core/tokens", method: "POST")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data("username=\(name)&password=\(encoded)".utf8)
        return try HooplaProtocol.token(await send(request))
    }

    func profile(token: String) async throws -> HooplaSession {
        let request = try makeRequest("/core/users", method: "GET", token: token)
        return try HooplaProtocol.profile(await send(request), token: token)
    }

    /// Never retry a circulation write. The provider verifies the resulting loan separately.
    func submit(_ confirmation: HooplaConfirmation, session: HooplaSession) async throws {
        let titleID = confirmation.titleID
        let action = confirmation.action
        guard session.isValid, HooplaID.product(titleID) != nil else { throw HooplaError.changed }
        let target = "/users/\(session.userID)/patrons/\(session.patronID)/borrowed-titles/\(titleID)"
        let path: String
        switch action {
        case .borrow: path = "/core/v2" + target + "?returnBorrowedTitles=true"
        case .renew: path = "/core/v2" + target + "/renew"
        case .returnLoan: path = "/core" + target
        }
        var request = try makeRequest(path, method: action == .returnLoan ? "DELETE" : "POST",
                                  token: session.token, patronID: session.patronID)
        if action != .returnLoan { request.httpBody = Data() }
        _ = try await send(request)
    }
}
