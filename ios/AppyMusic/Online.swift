import AVFoundation
import CryptoKit
import Foundation
import Network
import os
import YouTubeKit

typealias JSON = [String: Any]

enum Web {
    static let session: URLSession = {
        let c = URLSessionConfiguration.default
        c.timeoutIntervalForRequest = 25
        c.httpAdditionalHeaders = ["User-Agent": "AppyMusic"]
        return URLSession(configuration: c)
    }()

    /// Local Music Only shuts this, and nothing goes out.
    private static let open = OSAllocatedUnfairLock(initialState: true)
    static func allow(_ on: Bool) { open.withLock { $0 = on } }
    static func check() throws { if !open.withLock({ $0 }) { throw Failure("Local Music Only is on. Switch it off under Customise to go online.") } }

    static func json(_ request: URLRequest, _ who: String) async throws -> JSON {
        try check()
        let (data, answer) = try await session.data(for: request)
        let code = (answer as? HTTPURLResponse)?.statusCode ?? 0
        if code == 401 || code == 403 { throw Failure("\(who) refused the sign-in") }
        guard (200..<300).contains(code) else { throw Failure("\(who) answered \(code)") }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? JSON else { throw Failure("\(who) sent something unexpected") }
        return json
    }

    static func url(_ base: String, _ query: KeyValuePairs<String, String> = [:]) throws -> URL {
        try check()
        guard var parts = URLComponents(string: base) else { throw Failure("That address is not right") }
        if !query.isEmpty {
            parts.queryItems = query.map { URLQueryItem(name: $0.key, value: $0.value) }
            // URLComponents leaves "+" alone, and servers read it as a space.
            parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        }
        guard let url = parts.url, let host = url.host() else { throw Failure("That address is not right") }
        guard url.scheme == "https" || url.scheme == "http" && near(host) else { throw Failure("Use an https address: this one would send everything unprotected") }
        return url
    }

    /// Plain http only inside the listener's own network, where a home server has no certificate.
    static func near(_ host: String) -> Bool {
        if host == "localhost" || host.hasSuffix(".local") { return true }
        guard let ip = IPv4Address(host) else { return false }
        let b = [UInt8](ip.rawValue)
        return b[0] == 10 || b[0] == 127 || b[0] == 192 && b[1] == 168 || b[0] == 172 && (16..<32).contains(b[1]) || b[0] == 169 && b[1] == 254
    }
}

private extension Dictionary where Key == String, Value == Any {
    func text(_ key: String) -> String? {
        switch self[key] { case let s as String: s; case let n as NSNumber: n.stringValue; case let a as [Any]: a.first as? String; default: nil }
    }
    func obj(_ key: String) -> JSON { self[key] as? JSON ?? [:] }
    func list(_ key: String) -> [JSON] { self[key] as? [JSON] ?? (self[key] as? JSON).map { [$0] } ?? [] }
}

/// Every object called `key`, however deep, in order.
private func find(_ key: String, in value: Any) -> [JSON] {
    if let list = value as? [Any] { return list.flatMap { find(key, in: $0) } }
    guard let object = value as? JSON else { return [] }
    if let hit = object[key] as? JSON { return [hit] }
    return object.sorted { $0.key < $1.key }.flatMap { find(key, in: $0.value) }
}

/// Concerts and albums the Internet Archive gives away as FLAC, with their artists' leave.
enum Archive {
    static func search(_ query: String) async throws -> [Song] {
        let words = plain(query).split(separator: " ").map(String.init)
        guard !words.isEmpty else { return [] }
        let ask = "(\(words.joined(separator: " AND "))) AND mediatype:(audio OR etree) AND collection:(etree OR netlabels) AND format:Flac"
        let url = try Web.url("https://archive.org/advancedsearch.php", ["q": ask, "fl[]": "identifier", "sort[]": "downloads desc", "rows": "8", "output": "json"])
        let ids = try await Web.json(URLRequest(url: url), "The Internet Archive").obj("response").list("docs").compactMap { $0.text("identifier") }
        let lists = await withTaskGroup(of: (Int, [(Song, Bool)]).self) { group in
            for (i, id) in ids.enumerated() { group.addTask { (i, (try? await songs(id, words)) ?? []) } }
            return await group.reduce(into: [Int: [(Song, Bool)]]()) { $0[$1.0] = $1.1 }
        }
        let ordered = ids.indices.map { lists[$0] ?? [] }
        // Songs that were asked for by name come first, then a few from each recording.
        return ordered.flatMap { $0.filter(\.1).map(\.0) } + ordered.flatMap { $0.filter { !$0.1 }.prefix(5).map(\.0) }
    }

    private static func songs(_ id: String, _ words: [String]) async throws -> [(Song, Bool)] {
        let item = try await Web.json(URLRequest(url: Web.url("https://archive.org/metadata/\(id)")), "The Internet Archive")
        let about = item.obj("metadata")
        if about.text("access-restricted-item") == "true" { return [] }
        let artist = about.text("creator") ?? "Internet Archive"
        let names = Set(plain(artist).split(separator: " ").map(String.init))
        let asked = words.filter { !names.contains($0) }
        return item.list("files").filter { ($0.text("name") ?? "").lowercased().hasSuffix(".flac") && $0.text("private") != "true" }.enumerated().map { i, f in
            let name = f.text("name")!
            let title = f.text("title") ?? Library.named(name).title
            let length = (f.text("length") ?? "").split(separator: ":").compactMap { Double($0) }.reduce(0) { $0 * 60 + $1 }
            let song = Song(id: "ia:\(id)/\(name)", title: title, artist: artist, album: about.text("title") ?? "", duration: length, track: i + 1, art: "https://archive.org/services/img/\(id)")
            return (song, !asked.isEmpty && asked.allSatisfy { plain(title).contains($0) })
        }
    }

    static func address(_ song: Song, light: Bool) throws -> [URL] {
        var allowed = CharacterSet.urlPathAllowed
        allowed.remove(charactersIn: "+;?#")
        let path = song.rest.addingPercentEncoding(withAllowedCharacters: allowed) ?? song.rest
        let flac = try Web.url("https://archive.org/download/" + path)
        // Most recordings have an MP3 beside each FLAC, for when data matters more.
        return light ? [try Web.url("https://archive.org/download/" + path.dropLast(5) + ".mp3"), flac] : [flac]
    }
}

/// Navidrome, Airsonic, Gonic and anything else that speaks Subsonic.
enum Subsonic {
    static func url(_ server: Server, _ method: String, _ extra: KeyValuePairs<String, String> = [:]) throws -> URL {
        // The password itself is never sent: only a hash of it with a fresh salt.
        let salt = UUID().uuidString.prefix(12).lowercased()
        let token = Insecure.MD5.hash(data: Data((Secrets.get("server-" + server.id) + salt).utf8)).map { String(format: "%02x", $0) }.joined()
        let base = server.url.hasSuffix("/") ? String(server.url.dropLast()) : server.url
        let signed = try Web.url("\(base)/rest/\(method).view", ["u": server.user, "t": token, "s": salt, "v": "1.16.1", "c": "AppyMusic", "f": "json"])
        return signed.appending(queryItems: extra.map { URLQueryItem(name: $0.key, value: $0.value) })
    }

    private static func ask(_ server: Server, _ method: String, _ extra: KeyValuePairs<String, String> = [:]) async throws -> JSON {
        let answer = try await Web.json(URLRequest(url: url(server, method, extra)), server.name).obj("subsonic-response")
        guard answer.text("status") == "ok" else { throw Failure(answer.obj("error").text("message") ?? "The server refused") }
        return answer
    }

    static func test(_ server: Server) async throws { _ = try await ask(server, "ping") }

    static func search(_ server: Server, _ query: String) async throws -> [Song] {
        try await ask(server, "search3", ["query": query, "songCount": "50", "artistCount": "0", "albumCount": "0"]).obj("searchResult3").list("song").compactMap { t in
            guard let id = t.text("id") else { return nil }
            return Song(id: "sub:\(server.id):\(id)", title: t.text("title") ?? "", artist: t.text("artist") ?? server.name, album: t.text("album") ?? "",
                        duration: Double(t.text("duration") ?? "") ?? 0, track: Int(t.text("track") ?? "") ?? 0, art: t.text("coverArt").map { "sub:\(server.id):\($0)" })
        }
    }

    /// "sub:<server>:<id>" as its server and id.
    static func parts(_ text: String, _ servers: [Server]) -> (Server, String)? {
        let p = text.split(separator: ":", maxSplits: 2).map(String.init)
        guard p.count == 3, let server = servers.first(where: { $0.id == p[1] }) else { return nil }
        return (server, p[2])
    }
}

/// YouTube Music's own search and radio, and YouTubeKit for the sound.
enum YouTubeMusic {
    /// `mine` asks as the listener, and only then is their session sent.
    private static func ask(_ path: String, _ body: JSON, mine: Bool = false) async throws -> JSON {
        var request = URLRequest(url: URL(string: "https://music.youtube.com/youtubei/v1/\(path)?prettyPrint=false")!)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("https://music.youtube.com", forHTTPHeaderField: "Origin")
        let session = mine ? GoogleSession.current.withLock { $0 } : nil
        if mine, session == nil { throw Failure("Sign in to YouTube Music first") }
        var client: JSON = ["clientName": "WEB_REMIX", "clientVersion": session?.clientVersion ?? "1.20261201.01.00", "hl": "en", "gl": Locale.current.region?.identifier ?? "US"]
        var context: JSON = [:]
        if let session {
            session.sign(&request, origin: "https://music.youtube.com")
            if let visitor = session.visitorData { client["visitorData"] = visitor }
            if let id = session.pageId ?? session.dataSyncId?.components(separatedBy: "||").first, !id.isEmpty { context["user"] = ["onBehalfOfUser": id] }
        }
        context["client"] = client
        request.httpBody = try JSONSerialization.data(withJSONObject: body.merging(["context": context]) { a, _ in a })
        return try await Web.json(request, "YouTube Music")
    }

    private static func runs(_ value: Any?) -> [String] { ((value as? JSON)?["runs"] as? [JSON])?.compactMap { $0["text"] as? String } ?? [] }

    private static func song(_ id: String, _ title: String, _ about: [String], _ time: String?, _ thumbs: Any, strict: Bool = true) -> Song? {
        // "Artist", " & ", "Artist", " • ", "Album", " • ", "3:45"
        let parts = about.joined().components(separatedBy: " • ")
        let length = (time ?? parts.last ?? "").split(separator: ":").compactMap { Double($0) }.reduce(0) { $0 * 60 + $1 }
        guard !strict || length >= 30 && length <= 1200 else { return nil }
        let art = pictures(thumbs).last
        return Song(id: "yt:" + id, title: title, artist: parts.first ?? "YouTube Music", album: parts.count > 2 ? parts[1] : "", duration: length,
                    art: art?.replacingOccurrences(of: #"=w\d+-h\d+"#, with: "=w800-h800", options: .regularExpression))
    }

    /// The addresses in the first list of thumbnails, smallest first, however deeply it is wrapped.
    private static func pictures(_ value: Any) -> [String] {
        guard let object = value as? JSON else { return [] }
        if let list = object["thumbnails"] as? [JSON] { return list.compactMap { $0["url"] as? String } }
        for (_, inner) in object {
            let found = pictures(inner)
            if !found.isEmpty { return found }
        }
        return []
    }

    static func search(_ query: String) async throws -> [Song] {
        let answer = try await ask("search", ["query": query, "params": "EgWKAQIIAWoKEAkQBRAKEAMQBA=="])
        return find("musicResponsiveListItemRenderer", in: answer).compactMap { item in
            guard let id = (item["playlistItemData"] as? JSON)?["videoId"] as? String else { return nil }
            let columns = (item["flexColumns"] as? [JSON] ?? []).map { runs(($0["musicResponsiveListItemFlexColumnRenderer"] as? JSON)?["text"]) }
            guard columns.count > 1 else { return nil }
            return song(id, columns[0].joined(), columns[1], nil, item["thumbnail"] ?? [:])
        }
    }

    struct Shelf: Identifiable, Hashable {
        struct Tile: Identifiable, Hashable { let id: String; let title, subtitle: String; let art: String?; let song: Song?; let browse: String?
            /// Something for Cover to draw.
            var face: Song { Song(id: "", title: title, artist: "", album: title, duration: 0, art: art) }
        }
        var id: String { title }
        let title: String
        let tiles: [Tile]
    }

    private static func tile(_ node: JSON) -> Shelf.Tile? {
        let title = runs(node["title"]).joined(), about = runs(node["subtitle"])
        guard !title.isEmpty else { return nil }
        let go = node["navigationEndpoint"] as? JSON, art = pictures(node["thumbnailRenderer"] ?? [:]).last
        if let id = (go?["watchEndpoint"] as? JSON)?["videoId"] as? String {
            let who = about.joined().components(separatedBy: " • ").first { $0 != "Song" && $0 != "Video" } ?? ""
            let song = Song(id: "yt:" + id, title: title, artist: who, album: "", duration: 0, art: art)
            return Shelf.Tile(id: id, title: title, subtitle: who, art: art, song: song, browse: nil)
        }
        // Artist and podcast pages have no list of songs to open.
        guard let id = (go?["browseEndpoint"] as? JSON)?["browseId"] as? String, id.hasPrefix("VL") || id.hasPrefix("MPRE") else { return nil }
        return Shelf.Tile(id: id, title: title, subtitle: about.joined(), art: art, song: nil, browse: id)
    }

    /// The listener's own home feed.
    static func home() async throws -> [Shelf] {
        let page = try await ask("browse", ["browseId": "FEmusic_home"], mine: true)
        var shelves: [Shelf] = []
        for shelf in find("musicCarouselShelfRenderer", in: page) {
            guard let head = find("title", in: shelf["header"] ?? [:]).first else { continue }
            let title = runs(head).joined()
            var seen = Set<String>(), tiles: [Shelf.Tile] = []
            for entry in shelf["contents"] as? [JSON] ?? [] {
                if let node = entry["musicTwoRowItemRenderer"] as? JSON, let tile = tile(node), seen.insert(tile.id).inserted { tiles.append(tile) }
            }
            if !tiles.isEmpty, !title.isEmpty, !shelves.contains(where: { $0.title == title }) { shelves.append(Shelf(title: title, tiles: tiles)) }
        }
        return shelves
    }

    static func playlists() async throws -> [Shelf.Tile] {
        let own = find("musicTwoRowItemRenderer", in: try await ask("browse", ["browseId": "FEmusic_liked_playlists"], mine: true)).compactMap(tile)
        var lists: [Shelf.Tile] = [Shelf.Tile(id: "VLLM", title: "Liked Music", subtitle: "Songs you liked on YouTube Music", art: nil, song: nil, browse: "VLLM")]
        for list in own where list.id.hasPrefix("VL") && list.id != "VLLM" { lists.append(list) }
        return lists
    }

    /// Every song of a playlist or album, a page at a time.
    static func songs(_ browse: String, mine: Bool = true) async throws -> [Song] {
        try await list(browse, mine: mine).songs
    }

    /// A list behind a link: anyone's if it is public, and the listener's own private ones when they are signed in.
    static func linked(_ id: String) async throws -> LinkedList {
        let browse = id.hasPrefix("VL") ? id : "VL" + id
        var found = (name: "", songs: [Song]())
        do { found = try await list(browse, mine: false) } catch { if GoogleSession.current.withLock({ $0 == nil }) { throw error } }
        if found.songs.isEmpty, GoogleSession.current.withLock({ $0 != nil }) { found = try await list(browse, mine: true) }
        return LinkedList(service: "YouTube", name: found.name.isEmpty ? "YouTube Playlist" : found.name, tracks: found.songs.map { LinkedTrack(title: $0.title, artist: $0.artist, seconds: $0.duration, song: $0) })
    }

    /// Makes a private playlist in the listener's own account.
    static func create(_ title: String, _ videos: [String]) async throws {
        let clean = String(title.filter { $0 != "<" && $0 != ">" }.prefix(150)), batch = 100
        let answer = try await ask("playlist/create", ["title": clean.isEmpty ? "Appy Music" : clean, "description": "", "privacyStatus": "PRIVATE", "videoIds": Array(videos.prefix(batch))], mine: true)
        guard let id = answer["playlistId"] as? String else { throw Failure("YouTube Music did not make the playlist") }
        var rest = Array(videos.dropFirst(batch))
        while !rest.isEmpty {
            let actions = rest.prefix(batch).map { ["action": "ACTION_ADD_VIDEO", "addedVideoId": $0] }
            let edit = try await ask("browse/edit_playlist", ["playlistId": id.hasPrefix("VL") ? String(id.dropFirst(2)) : id, "actions": actions], mine: true)
            // It refuses with a cheerful 200, so the words count as well.
            if let status = edit["status"] as? String, status != "STATUS_SUCCEEDED" { throw Failure("YouTube Music stopped adding songs part of the way") }
            rest.removeFirst(min(batch, rest.count))
        }
    }

    private static func list(_ browse: String, mine: Bool) async throws -> (name: String, songs: [Song]) {
        var page = try await ask("browse", ["browseId": browse], mine: mine)
        let head = find("musicResponsiveHeaderRenderer", in: page).first ?? find("musicDetailHeaderRenderer", in: page).first
        let name = runs(head?["title"]).joined()
        var out: [Song] = [], seen = Set<String>()
        // An album's rows carry no cover of their own; the page's does for all of them.
        let cover = pictures(page).last
        for _ in 0..<40 {
            for row in find("musicResponsiveListItemRenderer", in: page) {
                guard let id = (row["playlistItemData"] as? JSON)?["videoId"] as? String, seen.insert(id).inserted else { continue }
                let columns = (row["flexColumns"] as? [JSON] ?? []).map { runs(($0["musicResponsiveListItemFlexColumnRenderer"] as? JSON)?["text"]) }
                let time = ((row["fixedColumns"] as? [JSON])?.first?["musicResponsiveListItemFixedColumnRenderer"] as? JSON).flatMap { runs($0["text"]).first }
                guard let title = columns.first?.joined(), !title.isEmpty, var song = song(id, title, columns.count > 1 ? columns[1] : [], time, row["thumbnail"] ?? [:], strict: false) else { continue }
                if song.art == nil { song.art = cover }
                out.append(song)
            }
            guard let next = find("continuationItemRenderer", in: page).last, let token = (find("continuationCommand", in: next).first)?["token"] as? String else { break }
            page = try await ask("browse", ["continuation": token], mine: mine)
        }
        return (name, out)
    }

    /// What YouTube Music would play after `song`.
    static func radio(_ song: Song) async throws -> [Song] {
        let answer = try await ask("next", ["videoId": song.rest, "playlistId": "RDAMVM" + song.rest])
        return find("playlistPanelVideoRenderer", in: answer).compactMap { item in
            guard let id = item["videoId"] as? String, id != song.rest else { return nil }
            return self.song(id, runs(item["title"]).joined(), runs(item["longBylineText"]), runs(item["lengthText"]).first, item["thumbnail"] ?? [:])
        }
    }

    /// AAC, the kind an iPhone plays by itself.
    static func address(_ song: Song, light: Bool) async throws -> URL {
        try Web.check()
        func ask() async throws -> [YouTubeKit.Stream] { try await YouTube(videoID: song.rest, methods: [.local]).streams.filterAudioOnly().filter { $0.fileExtension == .m4a } }
        var streams: [YouTubeKit.Stream] = []
        do { streams = try await ask() } catch {
            // YouTube turns some networks away unless somebody is signed in. The session is only used when it has to be.
            guard GoogleSession.current.withLock({ $0 != nil }) else { throw Failure("YouTube would not play this without a sign-in. Sign in with Google under Customise, then try again.") }
            do { streams = try await SignedPlayer.during(ask) } catch { throw Failure("YouTube refused this song, even signed in. Trying again later often helps.") }
        }
        guard let stream = light ? streams.lowestAudioBitrateStream() : streams.highestAudioBitrateStream() else { throw Failure("YouTube has no sound for this song") }
        try await stream.waitUntilAvailable()
        return stream.url
    }
}

/// Brings songs to the phone before they play, so Automix can measure them like any other file.
@MainActor @Observable final class Fetcher {
    @ObservationIgnored private let store: Store
    @ObservationIgnored private var busy: [String: Task<URL, Error>] = [:]
    /// Ticks when a download is kept or dropped, so lists can redraw their marks.
    private(set) var changes = 0

    init(store: Store) { self.store = store }

    private static func inside(_ folder: URL, _ song: Song) -> URL? {
        ["flac", "mp3", "m4a", "wav", "aiff"].lazy.map { folder.appending(path: song.fileName + "." + $0) }.first { FileManager.default.fileExists(atPath: $0.path) }
    }

    func file(_ song: Song) -> URL? {
        if song.isLocal { let url = Library.url(song); return FileManager.default.fileExists(atPath: url.path) ? url : nil }
        return Fetcher.inside(Folders.kept, song) ?? Fetcher.inside(Folders.streamed, song)
    }
    func isReady(_ song: Song) -> Bool { file(song) != nil }
    func isKept(_ song: Song) -> Bool { _ = changes; return !song.isLocal && Fetcher.inside(Folders.kept, song) != nil }

    /// The song's file, fetched once however many callers ask.
    func fetch(_ song: Song) async throws -> URL {
        if let file = file(song) {
            try? FileManager.default.setAttributes([.modificationDate: Date.now], ofItemAtPath: file.path)
            return file
        }
        if song.isLocal { throw Failure("This file is gone") }
        try Web.check()
        if let task = busy[song.id] { return try await task.value }
        let light = !store.settings.highQuality, servers = store.settings.servers
        let task = Task.detached { try await Fetcher.save(song, light: light, servers: servers) }
        busy[song.id] = task
        defer { busy[song.id] = nil }
        let url = try await task.value
        trim()
        return url
    }

    func keep(_ song: Song) async throws {
        let from = try await fetch(song)
        guard from.deletingLastPathComponent().lastPathComponent != "kept" else { return }
        try FileManager.default.moveItem(at: from, to: Folders.kept.appending(path: from.lastPathComponent))
        changes += 1
    }
    func forget(_ song: Song) {
        if let url = Fetcher.inside(Folders.kept, song) { try? FileManager.default.removeItem(at: url); changes += 1 }
    }

    private static func files() -> [(URL, Int, Date)] {
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        return ((try? FileManager.default.contentsOfDirectory(at: Folders.streamed, includingPropertiesForKeys: Array(keys))) ?? []).map {
            let v = try? $0.resourceValues(forKeys: keys)
            return ($0, v?.fileSize ?? 0, v?.contentModificationDate ?? .distantPast)
        }
    }
    static var cachedBytes: Int { files().reduce(0) { $0 + $1.1 } }
    private func trim() {
        var size = 0
        for (url, bytes, date) in Fetcher.files().sorted(by: { $0.2 > $1.2 }) {
            size += bytes
            if size > store.settings.cacheMB << 20, date.timeIntervalSinceNow < -900 { try? FileManager.default.removeItem(at: url) }
        }
    }
    func clear(except queue: [Song]) {
        let wanted = Set(queue.map(\.fileName))
        for (url, _, _) in Fetcher.files() where !wanted.contains(url.deletingPathExtension().lastPathComponent) { try? FileManager.default.removeItem(at: url) }
    }

    nonisolated private static func save(_ song: Song, light: Bool, servers: [Server]) async throws -> URL {
        let part = Folders.streamed.appending(path: song.fileName + ".part")
        if song.isYouTube {
            for attempt in 0..<3 {
                do { try await ranged(YouTubeMusic.address(song, light: light), to: part); break } catch {
                    // YouTube sometimes refuses an address it has just handed out. A fresh one usually works.
                    if attempt == 2 { throw error }
                    try await Task.sleep(for: .milliseconds(700 * (attempt + 1)))
                }
            }
        } else {
            var addresses: [URL]
            if song.id.hasPrefix("ia:") { addresses = try Archive.address(song, light: light) } else {
                guard let (server, id) = Subsonic.parts(song.id, servers) else { throw Failure("Its server has been removed") }
                addresses = [try Subsonic.url(server, "stream", light ? ["id": id, "maxBitRate": "128", "format": "mp3"] : ["id": id, "format": "raw"])]
            }
            while true {
                do { try await whole(addresses.removeFirst(), to: part); break } catch { if addresses.isEmpty { throw error } }
            }
        }
        guard let kind = sniff(part) else { try? FileManager.default.removeItem(at: part); throw Failure("That is not a kind of sound an iPhone can play") }
        let to = Folders.streamed.appending(path: song.fileName + "." + kind)
        try? FileManager.default.removeItem(at: to)
        try FileManager.default.moveItem(at: part, to: to)
        if kind == "m4a" { try await Fetcher.settle(to, expecting: song.duration) }
        return to
    }

    /// YouTube sends its sound in fragments, which the audio engine cannot always seek in. Repacked, not re-encoded.
    nonisolated static func settle(_ file: URL, expecting seconds: Double) async throws {
        if let audio = try? AVAudioFile(forReading: file), Double(audio.length) / audio.fileFormat.sampleRate > max(1, seconds * 0.9) { return }
        let whole = file.deletingPathExtension().appendingPathExtension("whole.m4a")
        try? FileManager.default.removeItem(at: whole)
        guard let export = AVAssetExportSession(asset: AVURLAsset(url: file), presetName: AVAssetExportPresetPassthrough) else { throw Failure("This song could not be unpacked") }
        do { try await export.export(to: whole, as: .m4a) } catch { try? FileManager.default.removeItem(at: file); throw error }
        _ = try FileManager.default.replaceItemAt(file, withItemAt: whole)
    }

    nonisolated private static func whole(_ url: URL, to file: URL) async throws {
        let (temp, answer) = try await Web.session.download(from: url)
        let code = (answer as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(code) else { throw Failure(code == 401 || code == 403 ? "The server refused this song" : "The server answered \(code)") }
        try? FileManager.default.removeItem(at: file)
        try FileManager.default.moveItem(at: temp, to: file)
    }

    /// In ranges: YouTube slows a request for the whole file to about playing speed.
    nonisolated private static func ranged(_ url: URL, to file: URL) async throws {
        FileManager.default.createFile(atPath: file.path, contents: nil)
        let out = try FileHandle(forWritingTo: file)
        defer { try? out.close() }
        var at = 0
        while true {
            var request = URLRequest(url: url)
            request.setValue("bytes=\(at)-\(at + (1 << 20) - 1)", forHTTPHeaderField: "Range")
            let (data, answer) = try await Web.session.data(for: request)
            guard let http = answer as? HTTPURLResponse else { throw Failure("No answer") }
            if http.statusCode == 416 { break }
            guard (200...206).contains(http.statusCode) else { throw Failure("YouTube answered \(http.statusCode)") }
            try out.write(contentsOf: data)
            at += data.count
            let total = http.value(forHTTPHeaderField: "Content-Range").flatMap { $0.split(separator: "/").last }.flatMap { Int($0) }
            if http.statusCode == 200 || data.isEmpty || total.map({ at >= $0 }) == true { break }
        }
        if at == 0 { throw Failure("YouTube sent nothing") }
    }

    /// What a file is by its first bytes, whatever its name says.
    nonisolated static func sniff(_ file: URL) -> String? {
        guard let handle = try? FileHandle(forReadingFrom: file), let head = try? handle.read(upToCount: 12), head.count == 12 else { return nil }
        let text = String(decoding: head, as: Unicode.ASCII.self)
        if text.hasPrefix("fLaC") { return "flac" }
        if text.hasPrefix("RIFF") { return "wav" }
        if text.hasPrefix("FORM") { return "aiff" }
        if text.dropFirst(4).hasPrefix("ftyp") { return "m4a" }
        if text.hasPrefix("ID3") || head[0] == 0xFF && head[1] & 0xE6 == 0xE2 { return "mp3" }
        return nil
    }
}
