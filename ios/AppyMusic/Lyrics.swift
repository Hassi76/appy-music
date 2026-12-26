import Foundation

struct LyricWord: Hashable { let start: Double; let end: Double; let text: String }
struct LyricLine: Identifiable, Hashable {
    let id: Int
    let start: Double
    let text: String
    var words: [LyricWord] = []
}
struct Lyrics { let lines: [LyricLine]; let timed: Bool; let source: String }

/// LyricsPlus for word by word, as in the Android app, and LRCLIB when it has nothing.
actor LyricsFinder {
    private var known: [String: Lyrics] = [:]
    private var good: String?
    private static let mirrors = ["https://lyricsplus.binimum.org", "https://lyricsplus.prjktla.my.id", "https://lyricsplus.atomix.one", "https://lyricsplus-seven.vercel.app"]

    func lyrics(_ song: Song) async -> Lyrics? {
        if let found = known[song.id] { return found }
        let title = song.title.replacingOccurrences(of: #"(?i)\s*[(\[](feat|ft|with|official|audio|video|lyric|remaster|live)[^)\]]*[)\]]"#, with: "", options: .regularExpression)
        let artist = song.artist.components(separatedBy: CharacterSet(charactersIn: ",&")).first?.trimmingCharacters(in: .whitespaces) ?? song.artist
        var found = await plus(title, artist, song.duration)
        if found == nil { found = await lrclib(title, artist, song.duration) }
        if let found { known[song.id] = found }
        return found
    }

    private func get(_ base: String, _ query: KeyValuePairs<String, String>, seconds: Double) async -> Any? {
        guard let url = try? Web.url(base, query) else { return nil }
        guard let (data, answer) = try? await Web.session.data(for: URLRequest(url: url, timeoutInterval: seconds)), (answer as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return try? JSONSerialization.jsonObject(with: data)
    }

    private func plus(_ title: String, _ artist: String, _ duration: Double) async -> Lyrics? {
        for host in ([good].compactMap { $0 } + LyricsFinder.mirrors.filter { $0 != good }).prefix(3) {
            guard let json = await get(host + "/v2/lyrics/get", ["title": title, "artist": artist, "duration": String(Int(duration))], seconds: 7) as? JSON else { continue }
            good = host
            let lines = LyricsFinder.parse(json)
            return lines.isEmpty ? nil : Lyrics(lines: lines, timed: true, source: "LyricsPlus")
        }
        return nil
    }

    static func parse(_ json: JSON) -> [LyricLine] {
        func ms(_ v: Any?) -> Double? { (v as? NSNumber).map { $0.doubleValue / 1000 } }
        return (json["lyrics"] as? [JSON] ?? []).compactMap { line -> (Double, String, [LyricWord])? in
            guard let start = ms(line["time"]) else { return nil }
            let words = (line["syllabus"] as? [JSON] ?? []).compactMap { s -> LyricWord? in
                guard let text = s["text"] as? String, let at = ms(s["time"]) else { return nil }
                return LyricWord(start: at, end: at + (ms(s["duration"]) ?? 0.2), text: text)
            }
            let text = words.isEmpty ? line["text"] as? String ?? "" : words.map(\.text).joined()
            let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
            return clean.isEmpty ? nil : (start, clean, words)
        }.sorted { $0.0 < $1.0 }.enumerated().map { LyricLine(id: $0, start: $1.0, text: $1.1, words: $1.2) }
    }

    private func lrclib(_ title: String, _ artist: String, _ duration: Double) async -> Lyrics? {
        var hit = await get("https://lrclib.net/api/get", ["track_name": title, "artist_name": artist, "duration": String(Int(duration.rounded()))], seconds: 12) as? JSON
        if hit?["syncedLyrics"] as? String == nil {
            let all = await get("https://lrclib.net/api/search", ["track_name": title, "artist_name": artist], seconds: 12) as? [JSON] ?? []
            // A live cut or a remix has other timings, so only a recording of the same length will do.
            hit = all.first { $0["syncedLyrics"] is String && abs((($0["duration"] as? NSNumber)?.doubleValue ?? 0) - duration) < 4 } ?? hit
        }
        if let text = hit?["syncedLyrics"] as? String { let lines = LyricsFinder.lrc(text); if !lines.isEmpty { return Lyrics(lines: lines, timed: true, source: "LRCLIB") } }
        if let text = hit?["plainLyrics"] as? String, !text.isEmpty {
            return Lyrics(lines: text.components(separatedBy: "\n").enumerated().map { LyricLine(id: $0, start: 0, text: $1) }, timed: false, source: "LRCLIB")
        }
        return nil
    }

    static func lrc(_ text: String) -> [LyricLine] {
        text.components(separatedBy: "\n").compactMap { line -> (Double, String)? in
            guard let m = line.firstMatch(of: /^\[(\d+):(\d+(?:\.\d+)?)\](.*)$/) else { return nil }
            let words = m.3.trimmingCharacters(in: .whitespaces)
            return words.isEmpty ? nil : ((Double(m.1) ?? 0) * 60 + (Double(m.2) ?? 0), words)
        }.enumerated().map { LyricLine(id: $0, start: $1.0, text: $1.1) }
    }
}
