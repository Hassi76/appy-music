import AVFoundation
import SwiftUI

/// The songs on this iPhone: whatever audio is in the app's folder in Files.
@MainActor @Observable final class Library {
    private(set) var songs: [Song] = []
    private(set) var scanning = false
    static let kinds: Set<String> = ["mp3", "m4a", "aac", "flac", "wav", "aif", "aiff", "alac", "caf"]

    struct Album: Identifiable, Hashable { let id: String; let title: String; let artist: String; let songs: [Song] }
    var albums: [Album] {
        Dictionary(grouping: songs.filter { !$0.album.isEmpty }, by: \.album).map { name, songs in
            Album(id: name, title: name, artist: Set(songs.map(\.artist)).count == 1 ? songs[0].artist : "Various Artists", songs: songs.sorted { ($0.track, $0.title) < ($1.track, $1.title) })
        }.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
    }

    nonisolated static func url(_ song: Song) -> URL { Folders.music.appending(path: song.rest) }

    private static let index = Folders.support.appending(path: "library.json")

    func scan() async {
        guard !scanning else { return }
        scanning = true
        defer { scanning = false }
        let known: [String: Song]
        if songs.isEmpty, let data = try? Data(contentsOf: Library.index), let saved = try? JSONDecoder().decode([Song].self, from: data) {
            songs = saved.filter { FileManager.default.fileExists(atPath: Library.url($0).path) }
        }
        known = Dictionary(songs.map { ($0.id, $0) }) { a, _ in a }
        let found = await Task.detached { await Library.read(known) }.value
        songs = found.sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        try? JSONEncoder().encode(songs).write(to: Library.index, options: .atomic)
    }

    nonisolated private static func read(_ known: [String: Song]) async -> [Song] {
        let root = Folders.music.resolvingSymlinksInPath().path + "/"
        let files = (FileManager.default.enumerator(at: Folders.music, includingPropertiesForKeys: nil, options: .skipsHiddenFiles)?.allObjects as? [URL] ?? [])
            .filter { kinds.contains($0.pathExtension.lowercased()) }
        var out: [Song] = []
        for file in files {
            let path = file.resolvingSymlinksInPath().path.replacingOccurrences(of: root, with: "")
            if let song = known["file:" + path] { out.append(song) } else if let song = await tagged(file, path) { out.append(song) }
        }
        return out
    }

    nonisolated private static func tagged(_ file: URL, _ path: String) async -> Song? {
        guard let audio = try? AVAudioFile(forReading: file) else { return nil }
        let guess = named(path)
        var song = Song(id: "file:" + path, title: guess.title, artist: guess.artist, album: guess.album, duration: Double(audio.length) / audio.fileFormat.sampleRate)
        let tags = (try? await AVURLAsset(url: file).load(.commonMetadata, .metadata)) ?? ([], [])
        func text(_ key: AVMetadataIdentifier) async -> String? {
            guard let item = AVMetadataItem.metadataItems(from: tags.0, filteredByIdentifier: key).first, let value = try? await item.load(.stringValue) else { return nil }
            return value.trimmingCharacters(in: .whitespaces).isEmpty ? nil : value
        }
        song.title = await text(.commonIdentifierTitle) ?? song.title
        song.artist = await text(.commonIdentifierArtist) ?? song.artist
        song.album = await text(.commonIdentifierAlbumName) ?? song.album
        for item in tags.1 where item.identifier == .iTunesMetadataTrackNumber || item.identifier == .id3MetadataTrackNumber {
            if let text = try? await item.load(.stringValue), let number = Int(text.prefix { $0.isNumber }) { song.track = number }
            else if let data = try? await item.load(.dataValue), data.count >= 4 { song.track = Int(data[data.startIndex + 3]) }
        }
        if let item = AVMetadataItem.metadataItems(from: tags.0, filteredByIdentifier: .commonIdentifierArtwork).first, let data = try? await item.load(.dataValue) {
            let name = song.fileName + ".img"
            if (try? data.write(to: Folders.covers.appending(path: name))) != nil { song.art = name }
        }
        return song
    }

    /// "Artist - Title.flac", or "Artist/Album/03 Title.flac".
    nonisolated static func named(_ path: String) -> (artist: String, title: String, album: String) {
        let steps = path.split(separator: "/").map(String.init)
        let name = (steps.last! as NSString).deletingPathExtension.replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: #"^\d{1,3}\s*[-. ]\s*"#, with: "", options: .regularExpression)
        let album = steps.count > 1 ? steps[steps.count - 2] : ""
        let parts = name.components(separatedBy: " - ")
        if parts.count > 1 { return (parts[0], parts.dropFirst().joined(separator: " - "), album) }
        return (steps.count > 2 ? steps[steps.count - 3] : "Unknown Artist", name, album)
    }

    /// Copies files the listener picked into the app's folder.
    func take(_ urls: [URL]) async {
        await Task.detached {
            for url in urls {
                let open = url.startAccessingSecurityScopedResource()
                defer { if open { url.stopAccessingSecurityScopedResource() } }
                let to = Folders.music.appending(path: url.lastPathComponent)
                if !FileManager.default.fileExists(atPath: to.path) { try? FileManager.default.copyItem(at: url, to: to) }
            }
        }.value
        await scan()
    }

    func delete(_ song: Song) {
        try? FileManager.default.removeItem(at: Library.url(song))
        songs.removeAll { $0.id == song.id }
        try? JSONEncoder().encode(songs).write(to: Library.index, options: .atomic)
    }

    func search(_ query: String) -> [Song] {
        let words = plain(query).split(separator: " ")
        return songs.filter { song in let text = plain("\(song.artist) \(song.title) \(song.album)"); return words.allSatisfy { text.contains($0) } }
    }
}

func plain(_ text: String) -> String {
    text.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }.joined(separator: " ")
}
