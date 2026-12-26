import CryptoKit
import os
import SwiftUI
import WebKit

/// The listener's own YouTube sign-in: what Google's page left in its cookies, and nothing of the password.
struct GoogleSession: Codable, Equatable {
    var cookie: String
    var pageId, dataSyncId, visitorData, clientVersion: String?
    var authUser = "0"

    /// Google's own scheme for its web pages: a dated hash of one cookie, so the cookie proves itself.
    func signature(_ origin: String) -> String? {
        var jar: [String: String] = [:]
        for pair in cookie.components(separatedBy: "; ") {
            if let at = pair.firstIndex(of: "=") { jar[String(pair[..<at])] = String(pair[pair.index(after: at)...]) }
        }
        var sid = ""
        for name in ["SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"] where sid.isEmpty { sid = jar[name] ?? "" }
        if sid.isEmpty { return nil }
        let now = Int(Date.now.timeIntervalSince1970)
        let hash = Insecure.SHA1.hash(data: Data("\(now) \(sid) \(origin)".utf8)).map { String(format: "%02x", $0) }.joined()
        return "SAPISIDHASH \(now)_\(hash)"
    }

    func sign(_ request: inout URLRequest, origin: String) {
        request.httpShouldHandleCookies = false
        request.setValue(cookie, forHTTPHeaderField: "Cookie")
        request.setValue(signature(origin), forHTTPHeaderField: "Authorization")
        request.setValue(origin, forHTTPHeaderField: "Origin")
        request.setValue(origin, forHTTPHeaderField: "X-Origin")
        request.setValue(authUser, forHTTPHeaderField: "X-Goog-AuthUser")
        if let pageId { request.setValue(pageId, forHTTPHeaderField: "X-Goog-PageId") }
        if let visitorData { request.setValue(visitorData, forHTTPHeaderField: "X-Goog-Visitor-Id") }
    }

    /// The session in use, readable from any thread.
    static let current = OSAllocatedUnfairLock<GoogleSession?>(initialState: Secrets.get("google").data(using: .utf8).flatMap { try? JSONDecoder().decode(GoogleSession.self, from: $0) })
}

@MainActor @Observable final class Account {
    private(set) var signedIn = GoogleSession.current.withLock { $0 != nil }

    func signIn(_ session: GoogleSession) {
        Secrets.set("google", (try? JSONEncoder().encode(session)).map { String(decoding: $0, as: UTF8.self) })
        GoogleSession.current.withLock { $0 = session }
        signedIn = true
    }
    func signOut() {
        Secrets.set("google", nil)
        GoogleSession.current.withLock { $0 = nil }
        signedIn = false
    }
}

/// YouTubeKit cannot sign in. While `on`, this adds the listener's session to its questions about a song, and to nothing else.
final class SignedPlayer: URLProtocol, @unchecked Sendable {
    static let on = OSAllocatedUnfairLock(initialState: 0)
    private static let line = URLSession(configuration: .ephemeral)
    private var asking: URLSessionDataTask?

    /// Runs `work` with the session attached.
    static func during<T>(_ work: () async throws -> T) async rethrows -> T {
        URLProtocol.registerClass(SignedPlayer.self)
        on.withLock { $0 += 1 }
        defer { on.withLock { $0 -= 1 } }
        return try await work()
    }

    override class func canInit(with request: URLRequest) -> Bool {
        request.url?.scheme == "https" && request.url?.host() == "www.youtube.com" && request.url?.path() == "/youtubei/v1/player"
            && on.withLock { $0 > 0 } && GoogleSession.current.withLock { $0 != nil }
    }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        var request = request
        // A body becomes a stream on its way here.
        if request.httpBody == nil, let stream = request.httpBodyStream {
            var body = Data(), part = [UInt8](repeating: 0, count: 16_384)
            stream.open()
            while true {
                let count = stream.read(&part, maxLength: part.count)
                if count <= 0 { break }
                body.append(contentsOf: part[0..<count])
            }
            stream.close()
            request.httpBody = body
        }
        GoogleSession.current.withLock { $0 }?.sign(&request, origin: "https://www.youtube.com")
        asking = SignedPlayer.line.dataTask(with: request) { [self] data, answer, error in
            if let error { client?.urlProtocol(self, didFailWithError: error); return }
            if let answer { client?.urlProtocol(self, didReceive: answer, cacheStoragePolicy: .notAllowed) }
            if let data { client?.urlProtocol(self, didLoad: data) }
            client?.urlProtocolDidFinishLoading(self)
        }
        asking?.resume()
    }
    override func stopLoading() { asking?.cancel() }
}

/// Google's own sign-in page. The address stays in sight, because a password is about to be typed into it.
struct SignIn: View {
    @Environment(Account.self) private var account
    @Environment(\.dismiss) private var dismiss
    @State private var page = Page()

    var body: some View {
        NavigationStack {
            Web(page: page).ignoresSafeArea(edges: .bottom)
                .overlay { if page.host.isEmpty { ProgressView() } }
                .navigationTitle(page.host).navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) { if page.checking { ProgressView() } }
                }
                .onChange(of: page.found) { _, session in if let session { account.signIn(session); dismiss() } }
        }.interactiveDismissDisabled()
    }

    @MainActor @Observable final class Page: NSObject, WKNavigationDelegate {
        var host = ""
        var checking = false
        var found: GoogleSession?
        @ObservationIgnored let view: WKWebView = {
            let c = WKWebViewConfiguration()
            // Nothing of the visit stays behind but the session, which goes to the keychain.
            c.websiteDataStore = .nonPersistent()
            return WKWebView(frame: .zero, configuration: c)
        }()

        func open() {
            view.navigationDelegate = self
            view.load(URLRequest(url: URL(string: "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&prompt=select_account&continue=https%3A%2F%2Fmusic.youtube.com%2F")!))
        }
        func webView(_ view: WKWebView, didCommit _: WKNavigation!) { host = view.url?.host() ?? "" }
        func webView(_ view: WKWebView, didFinish _: WKNavigation!) {
            guard view.url?.host() == "music.youtube.com" else { return }
            Task { await capture() }
        }

        private func capture() async {
            checking = true
            defer { checking = false }
            // The page fills in who is signed in a moment after it loads.
            for _ in 0..<10 {
                let probe = """
                if (!window.ytcfg || !window.ytcfg.get) return null;
                const get = k => { const v = window.ytcfg.get(k); return v === undefined || v === null || v === '' ? null : String(v); };
                return { in: String(!!window.ytcfg.get('LOGGED_IN')), pageId: get('DELEGATED_SESSION_ID'), dataSyncId: get('DATASYNC_ID'),
                    authUser: get('SESSION_INDEX'), visitorData: get('VISITOR_DATA'), version: get('INNERTUBE_CLIENT_VERSION') };
                """
                let seen = try? await view.callAsyncJavaScript(probe, contentWorld: .page) as? [String: Any]
                if let seen, seen["in"] as? String == "true" {
                    let all: [HTTPCookie] = await view.configuration.websiteDataStore.httpCookieStore.allCookies()
                    var pairs: [String] = []
                    for cookie in all {
                        let domain = cookie.domain.hasPrefix(".") ? String(cookie.domain.dropFirst()) : cookie.domain
                        if domain == "youtube.com" || domain == "music.youtube.com" { pairs.append("\(cookie.name)=\(cookie.value)") }
                    }
                    let cookies = pairs.joined(separator: "; ")
                    let session = GoogleSession(cookie: cookies, pageId: seen["pageId"] as? String, dataSyncId: seen["dataSyncId"] as? String,
                                                visitorData: seen["visitorData"] as? String, clientVersion: seen["version"] as? String, authUser: seen["authUser"] as? String ?? "0")
                    if session.signature("") != nil { found = session; return }
                }
                try? await Task.sleep(for: .milliseconds(600))
            }
        }
    }

    private struct Web: UIViewRepresentable {
        let page: Page
        func makeUIView(context: Context) -> WKWebView { page.open(); return page.view }
        func updateUIView(_: WKWebView, context: Context) {}
    }
}

/// The listener's YouTube Music playlists, likes first.
struct YouTubePlaylists: View {
    @State private var lists: [YouTubeMusic.Shelf.Tile] = []
    @State private var problem: String?
    var body: some View {
        List(lists) { list in
            NavigationLink { YouTubePage(tile: list) } label: {
                HStack(spacing: 12) { Cover(song: list.face, corner: 6).frame(width: 48); VStack(alignment: .leading) { Text(list.title).lineLimit(1); Text(list.subtitle).font(.subheadline).foregroundStyle(.secondary).lineLimit(1) } }
            }
        }
        .listStyle(.plain).navigationTitle("YouTube Music")
        .overlay { if let problem { ContentUnavailableView("Nothing came back", systemImage: "wifi.exclamationmark", description: Text(problem)) } else if lists.isEmpty { ProgressView() } }
        .task { do { lists = try await YouTubeMusic.playlists() } catch { problem = error.localizedDescription } }
    }
}

struct YouTubePage: View {
    let tile: YouTubeMusic.Shelf.Tile
    @State private var songs: [Song]?
    @State private var problem: String?
    var body: some View {
        Group {
            if let songs { SongList(title: tile.title, songs: songs) }
            else if let problem { ContentUnavailableView("Nothing came back", systemImage: "wifi.exclamationmark", description: Text(problem)) }
            else { ProgressView().navigationTitle(tile.title) }
        }.task { guard songs == nil, let id = tile.browse else { return }; do { songs = try await YouTubeMusic.songs(id) } catch { problem = error.localizedDescription } }
    }
}
