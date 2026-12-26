/* Reading shared playlists, after PlaylistLink.kt and JioSaavn.kt in the Android app; Spotify's part after BitChord's SpotifyImporter (GPL-3.0-or-later). */
import AppyEngine
import SwiftUI

/// One row of somebody's playlist. `song` is there already when the list came from YouTube.
struct LinkedTrack: Hashable { var title: String; var artist: String; var seconds: Double; var song: Song? }
/// A playlist read from its link. `cutShort` when the service only showed its beginning.
struct LinkedList { var service: String; var name: String; var tracks: [LinkedTrack]; var cutShort = false }

/// Reads a public playlist or album from the link anyone can share, without an account.
enum PlaylistLink {
    enum Service: String { case spotify = "Spotify", apple = "Apple Music", deezer = "Deezer", jiosaavn = "JioSaavn", amazon = "Amazon Music", youtube = "YouTube" }
    struct Place: Equatable { let service: Service, id: String, album: Bool, url: String }

    private static let agent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private static let short = ["spotify.link", "spoti.fi", "link.deezer.com", "deezer.page.link"]

    static func groups(_ pattern: String, _ text: String) -> [String]? { all(pattern, text).first }
    static func all(_ pattern: String, _ text: String) -> [[String]] {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.dotMatchesLineSeparators]) else { return [] }
        return regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).map { m in
            (0..<m.numberOfRanges).map { Range(m.range(at: $0), in: text).map { String(text[$0]) } ?? "" }
        }
    }

    /// The first link in `text`: apps share theirs with words around it.
    static func link(in text: String) -> String? {
        if let hit = groups("spotify:(?:playlist|album):[A-Za-z0-9]{22}", text) { return hit[0] }
        if let hit = groups("(?i)https?://[^\\s\"<>]+", text) { return hit[0].trimmingCharacters(in: CharacterSet(charactersIn: ".,)")) }
        if let hit = groups("(?i)(?:[a-z0-9-]+\\.)+(?:com|link|fi|be)/[^\\s\"<>]+", text) { return "https://" + hit[0] }
        return nil
    }

    private static func at(_ host: String, _ domain: String) -> Bool { host == domain || host.hasSuffix("." + domain) }

    /// What `link` points at, or nil when it is no playlist or album this can read.
    static func place(_ link: String) -> Place? {
        if let m = groups("^spotify:(playlist|album):([A-Za-z0-9]{22})$", link) { return Place(service: .spotify, id: m[2], album: m[1] == "album", url: link) }
        guard let url = URLComponents(string: link), let host = url.host?.lowercased(), ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { return nil }
        let path = url.path
        if at(host, "spotify.com") { return groups("/(playlist|album)/([A-Za-z0-9]{22})(?:/|$)", path).map { Place(service: .spotify, id: $0[2], album: $0[1] == "album", url: link) } }
        if at(host, "music.apple.com") { return groups("/(playlist|album)/(?:[^/]+/)?([A-Za-z0-9._-]+)/?$", path).map { Place(service: .apple, id: $0[2], album: $0[1] == "album", url: "https://music.apple.com" + url.percentEncodedPath) } }
        if at(host, "deezer.com") { return groups("/(playlist|album)/(\\d+)", path).map { Place(service: .deezer, id: $0[2], album: $0[1] == "album", url: link) } }
        // Every country's shop has its own address, and a list opens at the one it was shared from.
        if groups("^music\\.amazon\\.(?:com|in|ca|de|fr|it|es|co\\.uk|co\\.jp|com\\.br|com\\.mx|com\\.au)$", host) != nil {
            return groups("/(user-playlists|playlists|albums)/([A-Za-z0-9]{8,60})(?:/|$)", path).map { Place(service: .amazon, id: $0[2], album: $0[1] == "albums", url: "https://\(host)/embed/\($0[2])") }
        }
        if at(host, "jiosaavn.com") {
            let steps = path.split(separator: "/").map(String.init)
            guard let id = steps.last, steps.dropLast().contains(where: { ["album", "featured", "playlist"].contains($0) }) else { return nil }
            return Place(service: .jiosaavn, id: id, album: steps.dropLast().contains("album"), url: link)
        }
        if at(host, "youtube.com") || at(host, "youtu.be") {
            return groups("(?:^|&)list=([A-Za-z0-9_-]+)", url.percentEncodedQuery ?? "").map { Place(service: .youtube, id: $0[1], album: false, url: link) }
        }
        return nil
    }

    static func read(_ text: String) async throws -> LinkedList {
        guard let link = link(in: text) else { throw Failure("Paste a playlist link first") }
        let host = URLComponents(string: link)?.host?.lowercased() ?? ""
        let whole = short.contains { at(host, $0) } ? try await unfold(link) : link
        guard let place = place(whole) else { throw Failure("That is not a playlist this can read. Use a Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer playlist link.") }
        let list: LinkedList
        switch place.service {
        case .spotify: list = try await spotify(place)
        case .apple: list = try apple(await get(place.url))
        case .deezer: list = try await deezer(place)
        case .jiosaavn: list = try await jiosaavn(place)
        case .amazon: list = try amazon(await get(place.url))
        case .youtube: list = try await YouTubeMusic.linked(place.id)
        }
        if list.tracks.isEmpty { throw Failure("There are no songs in that playlist, or it is private") }
        return list
    }

    // MARK: Asking

    /// Hands a redirect back instead of following it, so nobody is led off to another site.
    private final class Stay: NSObject, URLSessionTaskDelegate, Sendable {
        func urlSession(_: URLSession, task: URLSessionTask, willPerformHTTPRedirection _: HTTPURLResponse, newRequest _: URLRequest) async -> URLRequest? { nil }
    }

    private static func ask(_ url: URL, _ headers: [String: String] = [:]) async throws -> (Data, HTTPURLResponse) {
        guard url.scheme == "https" else { throw Failure("That is not a safe address") }
        var request = URLRequest(url: try Web.url(url.absoluteString), timeoutInterval: 20)
        request.httpShouldHandleCookies = false
        request.setValue(agent, forHTTPHeaderField: "User-Agent")
        request.setValue("en", forHTTPHeaderField: "Accept-Language")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        let (data, answer) = try await Web.session.data(for: request, delegate: Stay())
        guard let http = answer as? HTTPURLResponse, data.count < 12 << 20 else { throw Failure("That page is too big to read") }
        return (data, http)
    }

    static func get(_ address: String, _ headers: [String: String] = [:]) async throws -> String {
        guard let url = URL(string: address) else { throw Failure("That address is not right") }
        var (data, http) = try await ask(url, headers)
        // Only a step within the same service, as from one country's address to another's.
        if (300..<400).contains(http.statusCode), let to = http.value(forHTTPHeaderField: "Location").flatMap({ URL(string: $0, relativeTo: url)?.absoluteURL }), to.host() == url.host() { (data, http) = try await ask(to, headers) }
        switch http.statusCode {
        case 200: return String(decoding: data, as: UTF8.self)
        case 403, 404: throw Failure("That playlist is private, or the link is wrong")
        case 429: throw Failure("Too many requests. Try again in a minute.")
        default: throw Failure("\(url.host() ?? "The service") answered \(http.statusCode)")
        }
    }

    private static func json(_ address: String, _ headers: [String: String] = [:]) async throws -> Any? {
        let body = try await get(address, headers)
        return try? JSONSerialization.jsonObject(with: Data(body.utf8))
    }

    private static func unfold(_ link: String) async throws -> String {
        var now = link.replacingOccurrences(of: "(?i)^http:", with: "https:", options: .regularExpression)
        for _ in 0..<6 {
            if place(now) != nil { return now }
            guard let url = URL(string: now) else { return link }
            let (data, http) = try await ask(url)
            guard (300..<400).contains(http.statusCode), let next = http.value(forHTTPHeaderField: "Location").flatMap({ URL(string: $0, relativeTo: url)?.absoluteURL }) else {
                return groups("https://(?:open\\.spotify\\.com|www\\.deezer\\.com)/[^\\s\"'<>\\\\]*(?:playlist|album)/[A-Za-z0-9]+", String(decoding: data, as: UTF8.self))?[0] ?? now
            }
            guard next.scheme == "https", let host = next.host()?.lowercased(), (short + ["spotify.com", "deezer.com", "app.link"]).contains(where: { at(host, $0) }) else { return link }
            now = next.absoluteString
        }
        return now
    }

    // MARK: Reading JSON

    private static func dig(_ value: Any?, _ path: String...) -> Any? { path.reduce(value) { ($0 as? JSON)?[$1] } }
    private static func text(_ value: Any?, _ name: String) -> String? {
        switch (value as? JSON)?[name] { case let s as String: s; case let n as NSNumber: n.stringValue; default: nil }
    }
    private static func number(_ value: Any?, _ name: String) -> Double { text(value, name).flatMap(Double.init) ?? 0 }
    private static func script(_ html: String, _ id: String) -> Any? {
        groups("<script[^>]*id=\"\(id)\"[^>]*>(.*?)</script>", html).flatMap { try? JSONSerialization.jsonObject(with: Data($0[1].utf8)) }
    }
    static func plain(_ html: String) -> String {
        var out = html
        for m in all("&#(x?)([0-9a-fA-F]{1,6});", html) {
            if let code = UInt32(m[2], radix: m[1].isEmpty ? 10 : 16), let c = Unicode.Scalar(code) { out = out.replacingOccurrences(of: m[0], with: String(Character(c))) }
        }
        for (from, to) in [("&quot;", "\""), ("&nbsp;", " "), ("&lt;", "<"), ("&gt;", ">"), ("&amp;", "&"), ("\u{200e}", "")] { out = out.replacingOccurrences(of: from, with: to) }
        return out.trimmingCharacters(in: .whitespacesAndNewlines)
    }
    private static func once(_ tracks: [LinkedTrack]) -> [LinkedTrack] { var seen = Set<LinkedTrack>(); return tracks.filter { seen.insert($0).inserted } }

    // MARK: Spotify

    private static let page = 100
    private static let query = "19ff1327c29e99c208c86d7a9d8f1929cfdf3d3202a0ff4253c821f1901aa94d"

    private static func spotify(_ place: Place) async throws -> LinkedList {
        var (list, token) = try embed(await get("https://open.spotify.com/embed/\(place.album ? "album" : "playlist")/\(place.id)"))
        if list.tracks.count < page || place.album { return list }
        // The page stops at 100 songs. The same page's own visitor pass opens the rest.
        list.cutShort = true
        if let token, let more = try? await rest(place.id, token, from: list.tracks.count) { list.tracks += more; list.cutShort = false }
        return list
    }

    static func embed(_ html: String) throws -> (LinkedList, String?) {
        guard let data = script(html, "__NEXT_DATA__") else { throw Failure("Spotify's page has changed, so this link cannot be read") }
        let props = dig(data, "props", "pageProps")
        guard let entity = dig(props, "state", "data", "entity") as? JSON else { throw Failure("That playlist is private, or the link is wrong") }
        var tracks: [LinkedTrack] = []
        for row in entity["trackList"] as? [JSON] ?? [] {
            guard let title = text(row, "title")?.trimmingCharacters(in: .whitespaces), !title.isEmpty else { continue }
            let artist = (text(row, "subtitle") ?? "").replacingOccurrences(of: "\u{a0}", with: " ").trimmingCharacters(in: .whitespaces)
            tracks.append(LinkedTrack(title: title, artist: artist, seconds: number(row, "duration") / 1000))
        }
        let name = text(entity, "name") ?? text(entity, "title") ?? "Spotify Playlist"
        return (LinkedList(service: Service.spotify.rawValue, name: name, tracks: tracks), text(dig(props, "state", "settings", "session"), "accessToken"))
    }

    private static func rest(_ id: String, _ token: String, from: Int) async throws -> [LinkedTrack] {
        var out: [LinkedTrack] = [], offset = from
        while offset < 10_000 {
            let variables = "{\"uri\":\"spotify:playlist:\(id)\",\"offset\":\(offset),\"limit\":\(page),\"enableWatchFeedEntrypoint\":false}"
            let extensions = "{\"persistedQuery\":{\"version\":1,\"sha256Hash\":\"\(query)\"}}"
            let url = try Web.url("https://api-partner.spotify.com/pathfinder/v1/query", ["operationName": "fetchPlaylist", "variables": variables, "extensions": extensions])
            let answer = try await json(url.absoluteString, ["Authorization": "Bearer " + token, "App-platform": "WebPlayer", "Accept": "application/json"])
            guard let content = dig(answer, "data", "playlistV2", "content") as? JSON else { throw Failure("Spotify sent something unexpected") }
            let rows = content["items"] as? [JSON] ?? []
            for row in rows {
                let data = dig(row, "itemV2", "data")
                let artists = (dig(data, "artists", "items") as? [JSON] ?? []).compactMap { text($0["profile"], "name") }
                // Podcasts and local files are skipped.
                guard let title = text(data, "name")?.trimmingCharacters(in: .whitespaces), !title.isEmpty, !artists.isEmpty else { continue }
                let length = dig(data, "trackDuration") ?? dig(data, "duration")
                out.append(LinkedTrack(title: title, artist: artists.joined(separator: ", "), seconds: number(length, "totalMilliseconds") / 1000))
            }
            offset += rows.count
            if rows.isEmpty || Double(offset) >= number(content, "totalCount") { break }
        }
        return out
    }

    // MARK: The others

    static func apple(_ html: String) throws -> LinkedList {
        guard let data = script(html, "serialized-server-data") else { throw Failure("Apple Music's page has changed, so this link cannot be read") }
        var tracks: [LinkedTrack] = []
        func walk(_ value: Any) {
            if let list = value as? [Any] { list.forEach(walk) }
            guard let row = value as? JSON else { return }
            if let title = row["title"] as? String, let ms = row["duration"] as? NSNumber, let artist = row["artistName"] as? String { tracks.append(LinkedTrack(title: title, artist: artist, seconds: ms.doubleValue / 1000)) }
            else { row.values.forEach(walk) }
        }
        walk(data)
        var name = plain(groups("<meta[^>]*property=\"og:title\"[^>]*content=\"([^\"]*)\"", html)?[1] ?? "")
        if name.hasSuffix(" on Apple Music") { name.removeLast(" on Apple Music".count) }
        return LinkedList(service: Service.apple.rawValue, name: name.isEmpty ? "Apple Music Playlist" : name, tracks: once(tracks))
    }

    /// Amazon's page for showing a list on other sites. It has every song, though not how long they are.
    static func amazon(_ html: String) throws -> LinkedList {
        func inside(_ row: String, _ name: String) -> String {
            plain(groups("class=\"\(name)[^\"]*\"[^>]*>\\s*(?:<a[^>]*>)?\\s*([^<]*)", row)?[1] ?? "").replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
        }
        var tracks: [LinkedTrack] = []
        for row in html.components(separatedBy: "class=\"trackItem").dropFirst() {
            // Amazon marks its editions in the title itself, which no other service does.
            let title = inside(row, "trackListTitle").replacingOccurrences(of: "(?i)\\s*\\[(?:Explicit|Clean)\\]", with: "", options: .regularExpression)
            if !title.isEmpty { tracks.append(LinkedTrack(title: title, artist: inside(row, "trackListArtist"), seconds: 0)) }
        }
        let name = plain(groups("id=\"contentTitle\"[^>]*>([^<]*)", html)?[1] ?? "")
        let said = Int(groups("(\\d+) songs?\\b", html.components(separatedBy: "tracksContainer")[0])?[1] ?? "") ?? 0
        return LinkedList(service: Service.amazon.rawValue, name: name.isEmpty ? "Amazon Music Playlist" : name, tracks: tracks, cutShort: said > tracks.count)
    }

    private static func deezer(_ place: Place) async throws -> LinkedList {
        let base = "https://api.deezer.com/\(place.album ? "album" : "playlist")/\(place.id)"
        let about = try await json(base)
        if dig(about, "error") != nil { throw Failure("That playlist is private, or the link is wrong") }
        var tracks: [LinkedTrack] = [], index = 0
        while index < 10_000 {
            let answer = try await json("\(base)/tracks?limit=\(page)&index=\(index)")
            let rows = dig(answer, "data") as? [JSON] ?? []
            for row in rows { if let title = text(row, "title") { tracks.append(LinkedTrack(title: title, artist: text(row["artist"], "name") ?? "", seconds: number(row, "duration"))) } }
            index += rows.count
            if rows.isEmpty || text(answer, "next") == nil { break }
        }
        return LinkedList(service: Service.deezer.rawValue, name: text(about, "title") ?? "Deezer Playlist", tracks: tracks)
    }

    /// Names only: JioSaavn's own sound is locked, and is left alone.
    private static func jiosaavn(_ place: Place) async throws -> LinkedList {
        var tracks: [LinkedTrack] = [], name = "JioSaavn Playlist"
        for number in 1...40 {
            let url = try Web.url("https://www.jiosaavn.com/api.php", ["_format": "json", "_marker": "0", "api_version": "4", "ctx": "web6dot0", "__call": "webapi.get", "token": place.id, "type": place.album ? "album" : "playlist", "n": "50", "p": "\(number)"])
            let root = try await json(url.absoluteString)
            guard number > 1 || text(root, "title") != nil else { throw Failure("That playlist is private, or the link is wrong") }
            if number == 1 { name = plain(text(root, "title") ?? name) }
            var some = 0
            for row in dig(root, "list") as? [JSON] ?? [] where (text(row, "type") ?? "song") == "song" {
                some += 1
                let more = row["more_info"], artists = (dig(more, "artistMap", "primary_artists") as? [JSON] ?? []).compactMap { text($0, "name") }
                let artist = artists.isEmpty ? (text(row, "subtitle") ?? "").components(separatedBy: " - ")[0] : artists.joined(separator: ", ")
                if let title = text(row, "title") { tracks.append(LinkedTrack(title: plain(title), artist: plain(artist), seconds: self.number(more, "duration"))) }
            }
            if some == 0 || place.album || Double(tracks.count) >= self.number(root, "list_count") { break }
        }
        return LinkedList(service: Service.jiosaavn.rawValue, name: name, tracks: once(tracks))
    }
}

/// Finds a linked playlist's songs on YouTube Music and saves it. Carries on when its page is closed.
@MainActor @Observable final class Importer {
    struct Progress: Equatable { var name: String; var about: String; var part: Double; var missed: [String] = []; var made: Playlist.ID? }
    private(set) var progress: Progress?
    var busy: Bool { (progress?.part ?? 1) < 1 }
    @ObservationIgnored private var job: Task<Void, Never>?
    @ObservationIgnored private let store: Store
    init(store: Store) { self.store = store }

    func stop() { job?.cancel(); progress = nil }
    func seen() { if !busy { progress = nil } }

    func bring(_ list: LinkedList, name: String, toApp: Bool, toYouTube: Bool) {
        guard !busy else { return }
        progress = Progress(name: name, about: "Looking for the songs…", part: 0)
        job = Task {
            do {
                let found = try await match(list.tracks) { done, title, slow in
                    self.progress?.part = min(0.98, Double(done) / Double(max(1, list.tracks.count)))
                    self.progress?.about = "\(done) of \(list.tracks.count): \(title)" + (slow ? "\nYouTube is limiting searches, so this is slower for a while." : "")
                }
                var seen = Set<String>()
                let songs = found.compactMap(\.song).filter { seen.insert($0.id).inserted }
                let dropped = found.filter(\.failed).count
                let missed = zip(list.tracks, found).filter { $1.song == nil && !$1.failed }.map { $0.0.artist.isEmpty ? $0.0.title : "\($0.0.title) by \($0.0.artist)" }
                guard !songs.isEmpty else { throw Failure(dropped > 0 ? "The connection dropped. Check the internet and try again." : "None of these songs are on YouTube Music.") }
                var said: [String] = [], made: Playlist.ID?
                if toApp {
                    let playlist = Playlist(name: name, songs: songs)
                    store.data.playlists.insert(playlist, at: 0)
                    made = playlist.id
                    said.append("Saved \(songs.count) of \(list.tracks.count) songs in Appy Music.")
                }
                if toYouTube {
                    progress?.about = "Saving to your YouTube account…"
                    do { try await YouTubeMusic.create(name, songs.map(\.rest)); said.append("Added \(songs.count) of \(list.tracks.count) songs to your YouTube account.") }
                    catch { said.append("Not saved to YouTube. \(error.localizedDescription)") }
                }
                if dropped > 0 { said.append("\(dropped == 1 ? "1 song" : "\(dropped) songs") could not be looked up because the connection dropped.") }
                progress = Progress(name: name, about: said.joined(separator: " "), part: 1, missed: missed, made: made)
            } catch {
                if Task.isCancelled { return }
                progress = Progress(name: name, about: error.localizedDescription, part: 1)
            }
        }
    }

    struct Looked: Sendable { var song: Song?; var failed = false }

    /// Four at a time, as BitChord does. A search that fails is tried again, and once more at the end by itself.
    func match(_ tracks: [LinkedTrack], told: @escaping @MainActor (Int, String, Bool) -> Void) async throws -> [Looked] {
        var out = [Looked](repeating: Looked(), count: tracks.count), done = 0, refused = 0
        try await withThrowingTaskGroup(of: (Int, Looked).self) { group in
            var next = 0
            func add() { if next < tracks.count { let i = next, track = tracks[i]; next += 1; group.addTask { (i, try await Importer.look(track, waits: [1, 3, 8])) } } }
            for _ in 0..<4 { add() }
            while let (i, looked) = try await group.next() {
                out[i] = looked
                done += 1
                refused = looked.failed ? refused + 1 : 0
                told(done, tracks[i].title, refused >= 2)
                add()
            }
        }
        for i in tracks.indices where out[i].failed { out[i] = try await Importer.look(tracks[i], waits: [1]) }
        return out
    }

    nonisolated static func look(_ track: LinkedTrack, waits: [Double]) async throws -> Looked {
        if let song = track.song { return Looked(song: song) }
        for wait in waits + [0] {
            do {
                let hits = try await YouTubeMusic.search("\(track.title) \(track.artist)".trimmingCharacters(in: .whitespaces))
                let matcher = SongMatcher()
                let id = matcher.pick(title: track.title, artist: track.artist, seconds: Int32(track.seconds), hits: hits.map { Hit(id: $0.id, title: $0.title, artist: $0.artist, seconds: Int32($0.duration)) })
                if let problem = matcher.problem { log.error("Matcher: \(problem, privacy: .public)"); return Looked(failed: true) }
                return Looked(song: hits.first { $0.id == id })
            } catch {
                try Task.checkCancellation()
                if wait > 0 { try await Task.sleep(for: .seconds(wait)) }
            }
        }
        return Looked(failed: true)
    }
}

/// Brings over the playlist behind a link: paste it, look it over, and choose where it goes.
struct LinkPage: View {
    @Environment(Importer.self) private var importer
    @Environment(Account.self) private var account
    @State private var link = ""
    @State private var list: LinkedList?
    @State private var name = ""
    @State private var problem: String?
    @State private var reading = false
    @State private var toApp = true
    @State private var toYouTube = false

    var body: some View {
        Form {
            Section {
                TextField("https://…", text: $link).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled().accessibilityIdentifier("link").onSubmit { read() }
                HStack {
                    PasteButton(payloadType: String.self) { texts in if let text = texts.first { Task { @MainActor in link = String(text.prefix(2000)); read() } } }.buttonBorderShape(.capsule)
                    Spacer()
                    Button(reading ? "Reading…" : "Open") { read() }.buttonStyle(.borderedProminent).buttonBorderShape(.capsule).disabled(reading || link.isEmpty)
                }
                if let problem { Text(problem).foregroundStyle(.secondary) }
            } footer: { Text("In Spotify, Apple Music, Amazon Music, YouTube, JioSaavn or Deezer, open a playlist or album, tap Share and copy its link. The playlist has to be public.") }
            if let progress = importer.progress { ImportStatus(progress: progress) }
            if let list { found(list) }
        }
        .navigationTitle("Import From a Link").navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private func found(_ list: LinkedList) -> some View {
        Section("\(list.service) · \(list.tracks.count) songs") {
            TextField("Playlist name", text: $name)
            if list.cutShort { Text("\(list.service) only showed the first \(list.tracks.count) songs of this playlist.").font(.footnote).foregroundStyle(.secondary) }
            Toggle("Save in Appy Music", isOn: $toApp)
            if account.signedIn { Toggle("Save to My YouTube Account", isOn: $toYouTube) }
            else { Text("Sign in under Customise to also save it to your YouTube account.").font(.footnote).foregroundStyle(.secondary) }
            Button(importer.busy ? "Importing…" : "Import \(list.tracks.count) Songs") {
                importer.bring(list, name: name.isEmpty ? list.name : name, toApp: toApp, toYouTube: toYouTube && account.signedIn)
            }.fontWeight(.semibold).disabled(importer.busy || !(toApp || toYouTube && account.signedIn)).accessibilityIdentifier("import")
        }
        Section("Songs") {
            ForEach(Array(list.tracks.prefix(20).enumerated()), id: \.offset) { _, track in
                VStack(alignment: .leading) { Text(track.title); if !track.artist.isEmpty { Text(track.artist).font(.subheadline).foregroundStyle(.secondary) } }
            }
            if list.tracks.count > 20 { Text("and \(list.tracks.count - 20) more").foregroundStyle(.secondary) }
        }
    }

    private func read() {
        guard !reading else { return }
        reading = true
        list = nil
        problem = nil
        importer.seen()
        Task {
            do { let got = try await PlaylistLink.read(link); list = got; name = got.name } catch { problem = error.localizedDescription }
            reading = false
        }
    }
}

struct ImportStatus: View {
    let progress: Importer.Progress
    @Environment(Importer.self) private var importer
    var body: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text(progress.name).font(.headline)
                Text(progress.about).foregroundStyle(.secondary).accessibilityIdentifier("imported")
                if progress.part < 1 { ProgressView(value: progress.part) }
                if !progress.missed.isEmpty { Text("Not found: " + progress.missed.prefix(8).joined(separator: ", ") + (progress.missed.count > 8 ? " and \(progress.missed.count - 8) more" : "")).font(.footnote).foregroundStyle(.secondary) }
            }
            if progress.part < 1 { Button("Stop", role: .destructive) { importer.stop() } }
            else if let id = progress.made { NavigationLink("Open Playlist") { PlaylistPage(id: id) } }
        }
    }
}
