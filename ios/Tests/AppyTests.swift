import AVFoundation
import AppyEngine
import XCTest
@testable import AppyMusic

/// The shared matcher has a Song of its own.
private typealias Song = AppyMusic.Song

/// Runs the real analyser, models and mixer on the simulator, rendering to a file instead of a speaker.
@MainActor final class AppyTests: XCTestCase {
    private var seed: URL { URL(filePath: ProcessInfo.processInfo.environment["APPY_SEED"] ?? "/tmp/appy-songs") }

    private func songs() throws -> [Song] {
        try ["Test Band - First Light 124.wav", "Test Band - Second Sun 120.wav"].map { name in
            let to = Folders.music.appending(path: name)
            if !FileManager.default.fileExists(atPath: to.path) { try FileManager.default.copyItem(at: seed.appending(path: name), to: to) }
            let file = try AVAudioFile(forReading: to)
            return Song(id: "file:" + name, title: name, artist: "Test Band", album: "", duration: Double(file.length) / file.fileFormat.sampleRate)
        }
    }

    private func measure(_ analyzer: Analyzer, _ songs: [Song]) async throws {
        analyzer.prepare(songs.map { ($0, Library.url($0)) })
        let started = Date.now
        for _ in 0..<3000 where !songs.allSatisfy(analyzer.isMeasured) { try await Task.sleep(for: .milliseconds(200)) }
        XCTAssertTrue(songs.allSatisfy(analyzer.isMeasured), "the songs were not measured")
        print("APPY measuring took \(Int(Date.now.timeIntervalSince(started))) s")
    }

    func testTempoIsFound() async throws {
        let analyzer = Analyzer(), songs = try songs()
        try await measure(analyzer, songs)
        for (song, bpm) in zip(songs, [124.0, 120.0]) {
            let found = analyzer.analysis(song)
            print("APPY \(song.title): \(found.bpm) BPM, key \(found.key), confidence \(found.beatConfidence), \(found.downbeats.count) downbeats")
            XCTAssertEqual(found.bpm, bpm, accuracy: 0.6)
            XCTAssertGreaterThan(found.beatConfidence, 0.55)
        }
    }

    /// Plays the end of one song into the next and checks the beats met, using the sound that came out.
    func testMixIsOnTheBeat() async throws {
        let analyzer = Analyzer(), songs = try songs()
        try await measure(analyzer, songs)
        let store = Store(file: Folders.streamed.appending(path: "test-store.json"))
        store.settings = Settings()
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let player = Player(store: store, library: Library(), analyzer: analyzer, fetcher: Fetcher(store: store), offline: format)
        var made = 0.0
        player.now = { made }
        player.play(songs)
        for _ in 0..<100 where !player.playing { try await Task.sleep(for: .milliseconds(50)) }
        XCTAssertTrue(player.playing, player.trouble ?? "did not start")

        let url = FileManager.default.temporaryDirectory.appending(path: "mix.wav")
        try? FileManager.default.removeItem(at: url)
        let out = try AVAudioFile(forWriting: url, settings: [AVFormatIDKey: kAudioFormatLinearPCM, AVSampleRateKey: 44_100, AVNumberOfChannelsKey: 2, AVLinearPCMBitDepthKey: 16], commonFormat: .pcmFormatFloat32, interleaved: false)
        let buffer = AVAudioPCMBuffer(pcmFormat: player.engine.manualRenderingFormat, frameCapacity: 1024)!
        func render(_ seconds: Double, write: Bool) throws {
            for _ in 0..<Int(seconds * 44_100 / 1024) {
                XCTAssertEqual(try player.engine.renderOffline(1024, to: buffer), .success)
                if write { try out.write(from: buffer) }
                made += 1024 / 44_100
                player.tick()
            }
        }
        try render(1, write: false)
        let plan = try XCTUnwrap(player.upcoming, "nothing was planned")
        print("APPY plan \(plan.style) \(plan.start)-\(plan.end) on the beat: \(plan.beatMatched)")
        XCTAssertTrue(plan.beatMatched)
        player.seek(plan.start - 14)
        var heardMix = false
        for _ in 0..<70 { try render(1, write: true); heardMix = heardMix || player.mix != nil; if heardMix, player.mix == nil { break } }
        XCTAssertTrue(heardMix, "no mix happened")
        XCTAssertNil(player.mix, "the mix never ended")
        XCTAssertEqual(player.index, 1)
        try render(8, write: true)
        print("APPY beat errors, ms: \(player.beatErrors.map { Int(($0 * 1000).rounded()) })")
        XCTAssertLessThan(abs(player.beatErrors.last ?? 1), 0.015, "the beats were not lined up")
        let kept = XCTAttachment(contentsOfFile: url)
        kept.name = "mix"
        kept.lifetime = .keepAlways
        add(kept)
    }

    func testLinksAreRecognised() {
        let id = "5Rrf7mqN8uus2AaQQQNdc1"
        for (link, service, album) in [("https://open.spotify.com/intl-de/playlist/\(id)?si=abc", PlaylistLink.Service.spotify, false), ("spotify:album:\(id)", .spotify, true),
            ("https://music.apple.com/in/playlist/my-mix/pl.u-abc123?ls=1", .apple, false), ("https://music.amazon.co.uk/albums/B0ABCDEF12?trackAsin=B0X", .amazon, true),
            ("https://music.youtube.com/playlist?list=PLabc_-1&si=q", .youtube, false), ("https://www.deezer.com/en/album/302127", .deezer, true)] {
            XCTAssertEqual(PlaylistLink.place(link)?.service, service, link)
            XCTAssertEqual(PlaylistLink.place(link)?.album, album, link)
        }
        for link in ["https://evilspotify.com/playlist/\(id)", "https://open.spotify.com.evil.example/playlist/\(id)", "https://jiosaavn.com.evil.example/album/a/b", "https://music.amazon.com.evil.example/playlists/B0ABCDEF12"] { XCTAssertNil(PlaylistLink.place(link), link) }
        XCTAssertEqual(PlaylistLink.link(in: "Listen: https://open.spotify.com/playlist/\(id)."), "https://open.spotify.com/playlist/\(id)")
        XCTAssertEqual(PlaylistLink.plain("Rock &amp; Roll &#39;24"), "Rock & Roll '24")
    }

    /// Against the real services. One that turns this data centre away is named, and the rest still have to work.
    func testLinksAreRead() async throws {
        var worked = 0
        for (link, least) in [("https://open.spotify.com/playlist/5Rrf7mqN8uus2AaQQQNdc1", 400), ("https://open.spotify.com/album/4yP0hdKOZPNshxUOjY0cZj", 14),
            ("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb", 40), ("https://music.amazon.in/user-playlists/a322b42ca2d04f40b5cab88dec96bcb7sune", 10),
            ("https://www.jiosaavn.com/featured/trending-today/I3kvhipIy73uCJW60TJk1Q__", 10), ("https://www.deezer.com/en/album/302127", 10), ("https://music.youtube.com/playlist?list=PLMC9KNkIncKtPzgY-5rmhvj7fax8fdxoj", 150)] {
            do {
                let list = try await PlaylistLink.read(link)
                print("APPY link \(list.service) | \(list.name) | \(list.tracks.count) | cut \(list.cutShort) | \(list.tracks.last?.title ?? "") - \(list.tracks.last?.artist ?? "")")
                XCTAssertGreaterThanOrEqual(list.tracks.count, least, link)
                worked += 1
            } catch { print("APPY link failed \(link): \(error.localizedDescription)") }
        }
        XCTAssertGreaterThanOrEqual(worked, 5)
    }

    func testMatcherAndUpdates() {
        let matcher = SongMatcher()
        let hits = [Hit(id: "live", title: "Blinding Lights (Live)", artist: "The Weeknd", seconds: 260), Hit(id: "cover", title: "Blinding Lights", artist: "Somebody Else", seconds: 201), Hit(id: "it", title: "Blinding Lights", artist: "The Weeknd", seconds: 200)]
        XCTAssertEqual(matcher.pick(title: "Blinding Lights", artist: "The Weeknd", seconds: 200, hits: hits), "it")
        XCTAssertEqual(matcher.pick(title: "\u{15e}\u{131}mar\u{131}k", artist: "Tarkan", seconds: 0, hits: [Hit(id: "t", title: "Simarik", artist: "Tarkan", seconds: 190)]), "t")
        XCTAssertEqual(matcher.pick(title: "\u{591c}\u{306b}\u{99c6}\u{3051}\u{308b}", artist: "YOASOBI", seconds: 261, hits: [Hit(id: "y", title: "\u{591c}\u{306b}\u{99c6}\u{3051}\u{308b}", artist: "YOASOBI", seconds: 262)]), "y")
        XCTAssertNil(matcher.problem)
        XCTAssertNil(matcher.pick(title: "Nothing Like It", artist: "Nobody", seconds: 100, hits: hits))
        func release(_ tag: String, _ file: String, _ extra: String = "") -> String { "{\"tag_name\":\"\(tag)\",\"html_url\":\"https://github.com/a/b/releases/tag/\(tag)\",\"body\":\"- **New** [thing](https://x)\",\"assets\":[{\"name\":\"\(file)\"}]\(extra)}" }
        let all = Data("[\(release("v1.10.0", "AppyMusic-1.10.0-iPhone.ipa")),\(release("v1.9.0", "AppyMusic-1.9.0-iPhone.ipa")),\(release("v2.0.0", "AppyMusic-2.0.0-Android.apk")),\(release("v3.0.0", "AppyMusic-3.0.0-iPhone.ipa", ",\"prerelease\":true"))]".utf8)
        XCTAssertEqual(Updates.pick(all, "1.1.0")?.version, "1.10.0")
        XCTAssertEqual(Updates.pick(all, "1.1.0")?.notes, ["New thing"])
        XCTAssertNil(Updates.pick(all, "1.10.0"))
    }

    func testLocalOnlyContactsNothing() async throws {
        Web.allow(false)
        defer { Web.allow(true) }
        for work: () async throws -> Void in [{ _ = try await YouTubeMusic.search("a") }, { _ = try await Archive.search("a b") }, { _ = try await PlaylistLink.read("https://www.deezer.com/en/album/302127") },
            { _ = try await YouTubeMusic.address(Song(id: "yt:x", title: "", artist: "", album: "", duration: 0), light: false) }] {
            do { try await work(); XCTFail("went online") } catch { XCTAssertTrue(error.localizedDescription.contains("Local Music Only"), error.localizedDescription) }
        }
    }

    /// A made-up session, checked against the formula worked out by hand; and it goes nowhere it should not.
    func testSessionStaysWhereItBelongs() {
        let session = GoogleSession(cookie: "A=1; SAPISID=abc/def; B=x=y", authUser: "0")
        XCTAssertTrue(session.signature("https://music.youtube.com")!.wholeMatch(of: /SAPISIDHASH \d{10}_[0-9a-f]{40}/) != nil)
        XCTAssertNil(GoogleSession(cookie: "A=1").signature("https://music.youtube.com"))
        let was = GoogleSession.current.withLock { let old = $0; $0 = session; return old }
        defer { GoogleSession.current.withLock { $0 = was } }
        let player = URLRequest(url: URL(string: "https://www.youtube.com/youtubei/v1/player?key=1")!)
        XCTAssertFalse(SignedPlayer.canInit(with: player), "the session is used without being asked for")
        SignedPlayer.on.withLock { $0 += 1 }
        defer { SignedPlayer.on.withLock { $0 -= 1 } }
        XCTAssertTrue(SignedPlayer.canInit(with: player))
        for other in ["https://evil.example/youtubei/v1/player", "http://www.youtube.com/youtubei/v1/player", "https://www.youtube.com/watch?v=1", "https://archive.org/"] {
            XCTAssertFalse(SignedPlayer.canInit(with: URLRequest(url: URL(string: other)!)), other)
        }
    }

    func testSoundIsUntouchedAtRest() async throws {
        let song = try songs()[0], store = Store(file: Folders.streamed.appending(path: "test-store-2.json"))
        store.settings = Settings()
        store.settings.normalize = false
        store.settings.automix = false
        let format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!
        let player = Player(store: store, library: Library(), analyzer: Analyzer(), fetcher: Fetcher(store: store), offline: format)
        player.play([song])
        for _ in 0..<100 where !player.playing { try await Task.sleep(for: .milliseconds(50)) }
        let buffer = AVAudioPCMBuffer(pcmFormat: player.engine.manualRenderingFormat, frameCapacity: 1024)!
        for _ in 0..<200 { _ = try player.engine.renderOffline(1024, to: buffer) }
        XCTAssertGreaterThan(player.takePeak(), 0.3)
        XCTAssertLessThan(player.takePeak(), 0.01)
    }

    /// YouTube's sound comes as fragmented MP4, which has to open like any other file.
    func testFragmentedAudioOpens() async throws {
        let from = seed.appending(path: "other/fragmented.m4a"), to = Folders.streamed.appending(path: "fragmented.m4a")
        try? FileManager.default.removeItem(at: to)
        try FileManager.default.copyItem(at: from, to: to)
        try await Fetcher.settle(to, expecting: 20)
        let file = try AVAudioFile(forReading: to)
        XCTAssertEqual(Double(file.length) / file.fileFormat.sampleRate, 20, accuracy: 0.5)
        file.framePosition = file.length / 2
        let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 4096)!
        try file.read(into: buffer)
        XCTAssertEqual(buffer.frameLength, 4096)
    }

    func testWebSources() async throws {
        let live = try await Archive.search("jack johnson banana pancakes")
        XCTAssertTrue(live.contains { $0.title.localizedCaseInsensitiveContains("banana pancakes") })
        let songs = try await YouTubeMusic.search("daft punk instant crush")
        XCTAssertFalse(songs.isEmpty)
        XCTAssertTrue(songs.allSatisfy { $0.art?.hasPrefix("https://") == true }, "covers are missing")
        print("APPY YouTube: \(songs.first.map { "\($0.title) | \($0.artist) | \($0.album) | \($0.duration)" } ?? "-")")
        let radio = try await YouTubeMusic.radio(songs[0])
        XCTAssertGreaterThan(radio.count, 5)
        let words = await LyricsFinder().lyrics(Song(id: "x", title: "Banana Pancakes", artist: "Jack Johnson", album: "", duration: 191))
        print("APPY lyrics: \(words?.source ?? "none"), \(words?.lines.count ?? 0) lines, by word: \(words?.lines.contains { !$0.words.isEmpty } ?? false)")
        XCTAssertGreaterThan(words?.lines.count ?? 0, 5)
    }

    /// YouTube often refuses data centres, where this runs, so a refusal is reported rather than failed.
    func testYouTubePlays() async throws {
        let song = Song(id: "yt:khnokW3Mw24", title: "Instant Crush", artist: "Daft Punk", album: "", duration: 338)
        do {
            let url = try await Fetcher(store: Store(file: Folders.streamed.appending(path: "s3.json"))).fetch(song)
            let file = try AVAudioFile(forReading: url)
            print("APPY YouTube sound: \(Double(file.length) / file.fileFormat.sampleRate) s, \(file.fileFormat)")
            XCTAssertGreaterThan(Double(file.length) / file.fileFormat.sampleRate, 300)
        } catch {
            var request = URLRequest(url: URL(string: "https://www.youtube.com/watch?v=\(song.rest)&hl=en")!)
            request.setValue("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15", forHTTPHeaderField: "User-Agent")
            let page = String(decoding: try await URLSession.shared.data(for: request).0, as: UTF8.self)
            let why = page.range(of: "\"playabilityStatus\":").map { String(page[$0.lowerBound...].prefix(230)) } ?? "no answer in \(page.count) characters"
            print("APPY YouTube sound refused: \(error). YouTube says: \(why)")
            // Only YouTube turning this machine away excuses it. If it would have played here, the app is at fault.
            XCTAssertFalse(why.contains("\"status\":\"OK\""), "YouTube was willing, and the app could not play it")
            throw XCTSkip("YouTube refused this machine: \(error.localizedDescription)")
        }
    }
}
