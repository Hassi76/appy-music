import SwiftUI

/// Cover art: from the songs' own tags, or the web, kept small in memory.
@MainActor enum Covers {
    private static let cache: NSCache<NSString, UIImage> = { let c = NSCache<NSString, UIImage>(); c.countLimit = 160; return c }()
    static func ready(_ song: Song) -> UIImage? { song.art.flatMap { cache.object(forKey: $0 as NSString) } }

    static func load(_ song: Song, _ servers: [Server]) async -> UIImage? {
        guard let art = song.art else { return nil }
        if let hit = cache.object(forKey: art as NSString) { return hit }
        let url: URL?
        if art.hasPrefix("sub:") { url = Subsonic.parts(art, servers).flatMap { try? Subsonic.url($0.0, "getCoverArt", ["id": $0.1, "size": "800"]) } }
        else if art.hasPrefix("http") { url = try? Web.url(art) }
        else { url = Folders.covers.appending(path: art) }
        guard let url else { return nil }
        let image = await Task.detached { () -> UIImage? in
            let data = url.isFileURL ? try? Data(contentsOf: url) : try? await Web.session.data(from: url).0
            guard let data, let full = UIImage(data: data) else { return nil }
            let side = max(full.size.width, full.size.height)
            return await full.byPreparingThumbnail(ofSize: side > 800 ? CGSize(width: full.size.width * 800 / side, height: full.size.height * 800 / side) : full.size)
        }.value
        if let image { cache.setObject(image, forKey: art as NSString) }
        return image
    }
}

struct Cover: View {
    let song: Song?
    var corner = 8.0
    @Environment(Store.self) private var store
    @State private var image: UIImage?

    var body: some View {
        Color.clear.aspectRatio(1, contentMode: .fit).overlay {
            if let image = image ?? song.flatMap(Covers.ready) { Image(uiImage: image).resizable().scaledToFill() } else {
                LinearGradient(colors: Cover.colours(song), startPoint: .topLeading, endPoint: .bottomTrailing)
                    .overlay { GeometryReader { g in Image("Note").resizable().renderingMode(.template).scaledToFit().foregroundStyle(.white.opacity(0.9)).padding(g.size.width * 0.28) } }
            }
        }
        .clipShape(.rect(cornerRadius: corner, style: .continuous))
        .task(id: song?.art) { image = nil; if let song { image = await Covers.load(song, store.settings.servers) } }
        .accessibilityHidden(true)
    }

    /// The same two colours every time for the same album.
    static func colours(_ song: Song?) -> [Color] {
        guard let song else { return [.gray.opacity(0.5), .gray.opacity(0.3)] }
        let seed = (song.album.isEmpty ? song.title : song.album).unicodeScalars.reduce(7) { ($0 &* 31 &+ Int($1.value)) & 0xFFFF }
        let hue = Double(seed % 360) / 360
        return [Color(hue: hue, saturation: 0.55, brightness: 0.85), Color(hue: (hue + 0.12).truncatingRemainder(dividingBy: 1), saturation: 0.75, brightness: 0.45)]
    }
}

extension View {
    /// Apple's own Liquid Glass where the phone has it, and a frosted pane where it does not or where it is switched off.
    @ViewBuilder func pane(_ shape: some Shape = Capsule(), on: Bool = true, interactive: Bool = true) -> some View {
        if #available(iOS 26, *), on { glassEffect(interactive ? .regular.interactive() : .regular, in: shape) }
        else { background(.ultraThinMaterial, in: shape) }
    }
}

struct RoundButton: View {
    let symbol: String, label: String
    var on = false
    var size = 44.0
    let action: () -> Void
    @Environment(Store.self) private var store
    var body: some View {
        Button(action: action) {
            (symbol == "Automix" ? Image(symbol) : Image(systemName: symbol)).font(.system(size: size * 0.4, weight: .semibold)).contentTransition(.symbolEffect(.replace))
                .foregroundStyle(on ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary)).frame(width: size, height: size).contentShape(.circle)
        }
        .buttonStyle(.plain).pane(Circle(), on: store.settings.glass).accessibilityLabel(label).accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// What can be done with a song, wherever it is listed.
struct SongMenu: View {
    let song: Song
    @Environment(Player.self) private var player
    @Environment(Store.self) private var store
    @Environment(Fetcher.self) private var fetcher
    @Environment(Library.self) private var library

    var body: some View {
        Button("Play Next", systemImage: "text.line.first.and.arrowtriangle.forward") { player.playNext(song) }
        Button("Play Last", systemImage: "text.line.last.and.arrowtriangle.forward") { player.playLast(song) }
        if song.isYouTube { Button("Start Radio", systemImage: "dot.radiowaves.left.and.right") { player.radio(song) } }
        Divider()
        Button(store.isLiked(song) ? "Remove from Favourites" : "Favourite", systemImage: store.isLiked(song) ? "star.slash" : "star") { store.toggleLike(song) }
        Menu("Add to Playlist", systemImage: "text.badge.plus") {
            ForEach(store.data.playlists) { list in Button(list.name) { store.add(song, to: list.id) } }
            Button("New Playlist", systemImage: "plus") { store.data.playlists.append(Playlist(name: "Playlist \(store.data.playlists.count + 1)", songs: [song])) }
        }
        if song.isLocal { Button("Delete from iPhone", systemImage: "trash", role: .destructive) { library.delete(song) } }
        else if fetcher.isKept(song) { Button("Remove Download", systemImage: "xmark.circle") { fetcher.forget(song) } }
        else { Button("Download", systemImage: "arrow.down.circle") { Task { do { try await fetcher.keep(song) } catch { player.trouble = error.localizedDescription } } } }
    }
}

struct SongRow: View {
    let song: Song
    var number: Int?
    let play: () -> Void
    @Environment(Player.self) private var player
    @Environment(Fetcher.self) private var fetcher
    @Environment(Store.self) private var store

    var body: some View {
        let current = player.song?.id == song.id
        HStack(spacing: 12) {
            Button(action: play) {
                HStack(spacing: 12) {
                    if let number { Text("\(number)").foregroundStyle(.secondary).monospacedDigit().frame(width: 28) } else { Cover(song: song, corner: 6).frame(width: 48) }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(song.title).foregroundStyle(current ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary)).lineLimit(1)
                        HStack(spacing: 4) {
                            if store.isLiked(song) { Image(systemName: "star.fill").font(.caption2).foregroundStyle(.tint) }
                            if fetcher.isKept(song) { Image(systemName: "arrow.down.circle.fill").font(.caption2) }
                            Text(song.artist).lineLimit(1)
                        }.font(.subheadline).foregroundStyle(.secondary)
                    }
                    Spacer(minLength: 0)
                    if current { Image(systemName: "waveform").symbolEffect(.variableColor.iterative, isActive: player.playing).foregroundStyle(.tint) }
                }.contentShape(.rect)
            }.buttonStyle(.plain)
            Menu { SongMenu(song: song) } label: { Image(systemName: "ellipsis").foregroundStyle(.secondary).frame(width: 32, height: 44).contentShape(.rect) }
                .buttonStyle(.plain).accessibilityLabel("More for \(song.title)")
        }
        .contextMenu { SongMenu(song: song) }
        .listRowInsets(EdgeInsets(top: 6, leading: 20, bottom: 6, trailing: 12))
        .listRowBackground(Color.clear)
    }
}

/// Play and Shuffle, at the head of a list.
struct PlayButtons: View {
    let songs: [Song]
    @Environment(Player.self) private var player
    var body: some View {
        HStack(spacing: 12) {
            Button { player.play(songs) } label: { Label("Play", systemImage: "play.fill").frame(maxWidth: .infinity) }
            Button { if !player.shuffled { player.toggleShuffle() }; player.play(songs.shuffled()) } label: { Label("Shuffle", systemImage: "shuffle").frame(maxWidth: .infinity) }
        }
        .fontWeight(.semibold).buttonStyle(.bordered).controlSize(.large).buttonBorderShape(.capsule).disabled(songs.isEmpty)
        .listRowSeparator(.hidden).listRowBackground(Color.clear)
    }
}
