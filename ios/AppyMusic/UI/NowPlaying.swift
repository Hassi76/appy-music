import AVKit
import CoreImage
import MediaPlayer
import SwiftUI

struct NowPlaying: View {
    @Environment(Player.self) private var player
    @Environment(Store.self) private var store
    @Environment(Analyzer.self) private var analyzer
    @Environment(\.dismiss) private var dismiss
    @State private var page = Page.cover
    @State private var pulled = 0.0
    enum Page { case cover, lyrics, queue }

    var body: some View {
        VStack(spacing: 0) {
            Capsule().fill(.white.opacity(0.4)).frame(width: 40, height: 5).padding(.top, 8).padding(.bottom, 10)
                .frame(maxWidth: .infinity).contentShape(.rect).onTapGesture { dismiss() }.accessibilityLabel("Close").accessibilityAddTraits(.isButton).accessibilityIdentifier("close")
            if page == .cover {
                Spacer(minLength: 0)
                MixCover().padding(.horizontal, 28)
                Spacer(minLength: 0)
                heading.padding(.horizontal, 28)
            } else {
                HStack(spacing: 12) {
                    Cover(song: player.song, corner: 8).frame(width: 56)
                    heading
                }.padding(.horizontal, 24).padding(.bottom, 8)
                if page == .lyrics { LyricsPage() } else { QueuePage() }
            }
            Group {
                Scrubber().padding(.top, 18)
                transport.padding(.vertical, 18)
                VolumeBar().frame(height: 34)
                foot.padding(.top, 14).padding(.bottom, 8)
            }.padding(.horizontal, 28)
        }
        .foregroundStyle(.white)
        .background { Backdrop(song: player.song).ignoresSafeArea() }
        .environment(\.colorScheme, .dark)
        .offset(y: pulled)
        .gesture(DragGesture(minimumDistance: 20).onChanged { if page == .cover { pulled = max(0, $0.translation.height) } }.onEnded { if pulled > 130 || page == .cover && $0.predictedEndTranslation.height > 400 { dismiss() }; withAnimation(.snappy) { pulled = 0 } })
        .animation(.smooth(duration: 0.35), value: page)
        .onChange(of: player.song == nil) { _, gone in if gone { dismiss() } }
    }

    private var heading: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(player.song?.title ?? "").font(.title2.bold()).lineLimit(1).accessibilityIdentifier("title")
                Text(player.song?.artist ?? "").font(.title3).foregroundStyle(.white.opacity(0.65)).lineLimit(1)
            }.contentTransition(.opacity).animation(.smooth, value: player.song)
            Spacer(minLength: 0)
            if let song = player.song {
                RoundButton(symbol: store.isLiked(song) ? "star.fill" : "star", label: "Favourite", on: store.isLiked(song), size: 38) { store.toggleLike(song) }
                Menu {
                    SongMenu(song: song)
                    Divider()
                    Menu("Sleep Timer", systemImage: "moon.zzz") {
                        ForEach([15, 30, 45, 60], id: \.self) { m in Button("\(m) minutes") { player.sleep(minutes: m) } }
                        Button("End of This Song") { player.sleep(minutes: 0) }
                        if player.sleepAt != nil { Button("Turn Off", role: .destructive) { player.sleep(minutes: nil) } }
                    }
                } label: { Image(systemName: "ellipsis").font(.system(size: 15, weight: .semibold)).frame(width: 38, height: 38).contentShape(.circle) }
                    .pane(Circle(), on: store.settings.glass).accessibilityLabel("More")
            }
        }
    }

    private var transport: some View {
        HStack {
            Spacer()
            Button { player.previous() } label: { Image(systemName: "backward.fill").font(.system(size: 32)) }.accessibilityLabel("Previous")
            Spacer()
            Button { player.toggle() } label: {
                ZStack { if player.loading { ProgressView().controlSize(.large).tint(.white) } else { Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.system(size: 46)).contentTransition(.symbolEffect(.replace)) } }.frame(width: 70, height: 60)
            }.accessibilityLabel(player.playing ? "Pause" : "Play")
            Spacer()
            Button { player.next() } label: { Image(systemName: "forward.fill").font(.system(size: 32)) }.accessibilityLabel("Next")
            Spacer()
        }.buttonStyle(.plain)
    }

    private var foot: some View {
        HStack {
            RoundButton(symbol: page == .lyrics ? "quote.bubble.fill" : "quote.bubble", label: "Lyrics", on: page == .lyrics) { page = page == .lyrics ? .cover : .lyrics }
            Spacer()
            RoundButton(symbol: "Automix", label: "Automix", on: store.settings.automix) { store.settings.automix.toggle(); player.applySound() }
            Spacer()
            RoundButton(symbol: "list.bullet", label: "Queue", on: page == .queue) { page = page == .queue ? .cover : .queue }
        }.padding(.horizontal, 26)
    }
}

/// The cover, which in a mix is slowly replaced by the next one.
struct MixCover: View {
    @Environment(Player.self) private var player
    @Environment(Store.self) private var store
    var body: some View {
        ZStack {
            if let mix = player.mix {
                Cover(song: mix.from, corner: 16).scaleEffect(1 - 0.12 * mix.progress).opacity(1 - smooth(mix.progress)).blur(radius: 14 * mix.progress)
                Cover(song: mix.to, corner: 16).scaleEffect(0.88 + 0.12 * mix.progress).opacity(smooth(mix.progress)).blur(radius: 14 * (1 - mix.progress))
            } else { Cover(song: player.song, corner: 16) }
        }
        .frame(maxWidth: 420)
        .shadow(color: .black.opacity(0.35), radius: 24, y: 14)
        .scaleEffect(player.playing || !store.settings.coverPulse ? 1 : 0.84)
        .animation(.spring(duration: 0.5, bounce: 0.3), value: player.playing)
    }
    private func smooth(_ x: Double) -> Double { let t = min(1, max(0, (x - 0.2) / 0.6)); return t * t * (3 - 2 * t) }
}

struct Backdrop: View {
    let song: Song?
    @Environment(Store.self) private var store
    @State private var image: UIImage?
    @State private var tone = Color(white: 0.15)
    var body: some View {
        ZStack {
            Color.black
            switch store.settings.backdrop {
            case 2: EmptyView()
            case 1: LinearGradient(colors: [tone, tone.mix(with: .black, by: 0.6)], startPoint: .top, endPoint: .bottom)
            default:
                Group {
                    if let image {
                        // Blurred once, when it was made, so drawing it costs next to nothing however it moves.
                        TimelineView(.animation(minimumInterval: 1 / 20, paused: !store.settings.movingBackdrop)) { time in
                            let t = store.settings.movingBackdrop ? time.date.timeIntervalSinceReferenceDate : 0
                            GeometryReader { g in
                                let side = max(g.size.width, g.size.height)
                                ZStack {
                                    Image(uiImage: image).resizable().interpolation(.high).frame(width: side * 1.7, height: side * 1.7).rotationEffect(.degrees(t * 2.2))
                                    Image(uiImage: image).resizable().interpolation(.high).frame(width: side * 1.7, height: side * 1.7).rotationEffect(.degrees(120 - t * 3.1)).opacity(0.5)
                                }.position(x: g.size.width / 2, y: g.size.height / 2)
                            }
                        }
                    } else { LinearGradient(colors: Cover.colours(song), startPoint: .topLeading, endPoint: .bottomTrailing) }
                }.overlay(.black.opacity(0.42))
            }
        }
        .animation(.smooth(duration: 1), value: image)
        .task(id: song?.id) {
            guard let song else { return }
            image = await Covers.load(song, store.settings.servers).flatMap(Backdrop.blurred)
            tone = image.flatMap(Backdrop.average) ?? Cover.colours(song)[1]
        }
    }
    /// A small, heavily blurred, richer copy, with its edges carried outwards so none of them show.
    static func blurred(_ image: UIImage) -> UIImage? {
        guard let cg = image.cgImage else { return nil }
        let from = CIImage(cgImage: cg), size = 160.0
        let small = from.transformed(by: CGAffineTransform(scaleX: size / from.extent.width, y: size / from.extent.height))
        let soft = small.clampedToExtent().applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 22]).applyingFilter("CIColorControls", parameters: [kCIInputSaturationKey: 1.5])
        return CIContext().createCGImage(soft, from: CGRect(x: 0, y: 0, width: size, height: size)).map { UIImage(cgImage: $0) }
    }
    static func average(_ image: UIImage) -> Color? {
        guard let cg = image.cgImage else { return nil }
        var pixel = [UInt8](repeating: 0, count: 4)
        guard let context = CGContext(data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.interpolationQuality = .medium
        context.draw(cg, in: CGRect(x: 0, y: 0, width: 1, height: 1))
        return Color(red: Double(pixel[0]) / 255, green: Double(pixel[1]) / 255, blue: Double(pixel[2]) / 255)
    }
}

struct Scrubber: View {
    @Environment(Player.self) private var player
    @Environment(Analyzer.self) private var analyzer
    @Environment(Store.self) private var store
    @State private var dragging: Double?
    var body: some View {
        let length = max(player.duration, 1), at = dragging ?? player.position
        VStack(spacing: 8) {
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.25))
                    // Where the next song will come in.
                    if let next = player.upcoming { Capsule().fill(.white.opacity(0.3)).frame(width: max(4, g.size.width * (next.end - next.start) / length)).offset(x: g.size.width * next.start / length) }
                    Rectangle().fill(.white.opacity(0.9)).frame(width: g.size.width * min(1, at / length))
                }
                .clipShape(.capsule).frame(height: dragging == nil ? 7 : 12).frame(maxHeight: .infinity).contentShape(.rect)
                .gesture(DragGesture(minimumDistance: 0).onChanged { dragging = min(1, max(0, $0.location.x / g.size.width)) * length }.onEnded { _ in if let to = dragging { player.seek(to) }; dragging = nil })
                .animation(.snappy, value: dragging == nil)
            }.frame(height: 24)
                .accessibilityElement().accessibilityLabel("Position").accessibilityValue(clock(at)).accessibilityIdentifier("scrubber")
                .accessibilityAdjustableAction { player.seek(player.position + ($0 == .increment ? 15 : -15)) }
            ZStack {
                HStack { Text(clock(at)).accessibilityIdentifier("elapsed"); Spacer(); Text("-" + clock(length - at)) }
                Text(status).lineLimit(1).padding(.horizontal, 60).accessibilityIdentifier("status")
            }.font(.caption.weight(.medium)).monospacedDigit().foregroundStyle(.white.opacity(0.6))
        }
    }
    private var status: String {
        if let mix = player.mix { return mix.beatMatched ? "Mixing on the beat" : "Mixing" }
        if let next = player.upcoming, next.start - player.position < 30 { return "\(next.beatMatched ? "Beat mix" : "Mix") in \(clock(max(0, next.start - player.position)))" }
        if store.settings.automix, let song = player.song, analyzer.busy == song.id { return "Listening for the beat" }
        return player.stats
    }
}

/// The phone's own volume. Apple gives apps no other way to it.
struct VolumeBar: View {
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "speaker.fill")
            #if targetEnvironment(simulator)
            Capsule().fill(.white.opacity(0.25)).overlay(alignment: .leading) { GeometryReader { g in Capsule().fill(.white.opacity(0.9)).frame(width: g.size.width * 0.7) } }.frame(height: 7)
            #else
            SystemVolume().frame(height: 22)
            #endif
            Image(systemName: "speaker.wave.3.fill")
            RoutePicker().frame(width: 30, height: 30)
        }.font(.footnote).foregroundStyle(.white.opacity(0.6))
    }
    private struct SystemVolume: UIViewRepresentable {
        func makeUIView(context: Context) -> MPVolumeView { let v = MPVolumeView(); v.showsRouteButton = false; v.tintColor = .white; return v }
        func updateUIView(_: MPVolumeView, context: Context) {}
    }
    private struct RoutePicker: UIViewRepresentable {
        func makeUIView(context: Context) -> UIView { let v = AVRoutePickerView(); v.tintColor = .white.withAlphaComponent(0.7); v.activeTintColor = .white; return v }
        func updateUIView(_: UIView, context: Context) {}
    }
}

struct QueuePage: View {
    @Environment(Player.self) private var player
    @Environment(Store.self) private var store
    var body: some View {
        let next = Array(player.queue.dropFirst(player.index + 1))
        List {
            HStack(spacing: 10) {
                toggle("shuffle", "Shuffle", player.shuffled) { player.toggleShuffle() }
                toggle(player.repeating == .one ? "repeat.1" : "repeat", "Repeat", player.repeating != .off) { player.repeating = [.all, .one, .off][player.repeating.rawValue] }
                toggle("infinity", "Autoplay", store.settings.autoplay) { store.settings.autoplay.toggle() }
            }.listRowSeparator(.hidden).listRowBackground(Color.clear)
            Section {
                ForEach(next) { item in
                    Button { player.jump(to: item) } label: {
                        HStack(spacing: 12) {
                            Cover(song: item.song, corner: 6).frame(width: 44)
                            VStack(alignment: .leading) { Text(item.song.title).lineLimit(1); Text(item.song.artist).font(.subheadline).foregroundStyle(.white.opacity(0.6)).lineLimit(1) }
                            Spacer(minLength: 0)
                        }.contentShape(.rect)
                    }.buttonStyle(.plain).listRowBackground(Color.clear).listRowSeparatorTint(.white.opacity(0.15))
                }.onDelete { player.removeUpcoming(at: $0) }.onMove { player.moveUpcoming(from: $0, to: $1) }
            } header: { Text(next.isEmpty ? "Nothing after this" : "Playing Next").font(.headline).foregroundStyle(.white) }
        }
        .listStyle(.plain).scrollContentBackground(.hidden).environment(\.defaultMinListRowHeight, 56)
    }
    private func toggle(_ symbol: String, _ label: String, _ on: Bool, _ act: @escaping () -> Void) -> some View {
        Button(action: act) { Image(systemName: symbol).fontWeight(.semibold).frame(maxWidth: .infinity, minHeight: 38).foregroundStyle(on ? .black : .white).background(.white.opacity(on ? 0.9 : 0.15), in: .capsule).contentShape(.capsule) }
            .buttonStyle(.plain).accessibilityLabel(label).accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct LyricsPage: View {
    @Environment(Player.self) private var player
    @Environment(Store.self) private var store
    @State private var lyrics: Lyrics?
    @State private var looking = true
    /// Following the song, until the listener scrolls by hand.
    @State private var following = true

    var body: some View {
        Group {
            if let lyrics {
                let now = lyrics.timed ? lyrics.lines.last { $0.start <= player.position + 0.25 }?.id ?? -1 : -1
                ScrollViewReader { scroll in
                    ScrollView(showsIndicators: false) {
                        LazyVStack(alignment: .leading, spacing: 22) {
                            ForEach(lyrics.lines) { line in
                                Group {
                                    if line.id == now, store.settings.wordLyrics, !line.words.isEmpty { Sung(line: line) } else { Text(line.text.isEmpty ? " " : line.text) }
                                }
                                .font(.system(size: lyrics.timed ? 30 : 22, weight: .bold))
                                .opacity(!lyrics.timed || line.id == now ? 1 : 0.38)
                                .blur(radius: lyrics.timed && store.settings.lyricBlur && following && line.id != now ? min(4, Double(abs(line.id - now)) * 0.8) : 0)
                                .scaleEffect(line.id == now || !lyrics.timed ? 1 : 0.96, anchor: .leading)
                                .frame(maxWidth: .infinity, alignment: .leading).contentShape(.rect).id(line.id)
                                .onTapGesture { if lyrics.timed { player.seek(line.start); following = true } }
                            }
                            Text("Lyrics from \(lyrics.source)").font(.footnote).foregroundStyle(.white.opacity(0.4)).padding(.top, 10)
                        }.padding(.horizontal, 28).padding(.vertical, 60)
                    }
                    .accessibilityIdentifier("lyrics")
                    .simultaneousGesture(DragGesture().onChanged { _ in following = false })
                    .onChange(of: now, initial: true) { _, line in if following, line >= 0 { withAnimation(.spring(duration: 0.6, bounce: 0.12)) { scroll.scrollTo(line, anchor: UnitPoint(x: 0, y: 0.28)) } } }
                    .task(id: following) { if !following { try? await Task.sleep(for: .seconds(4)); if !Task.isCancelled { following = true } } }
                    .animation(.smooth(duration: 0.4), value: now)
                }
                .mask(LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.08), .init(color: .black, location: 0.9), .init(color: .clear, location: 1)], startPoint: .top, endPoint: .bottom))
            } else if looking { ProgressView().tint(.white).frame(maxHeight: .infinity) }
            else { ContentUnavailableView("No lyrics found", systemImage: "quote.bubble").frame(maxHeight: .infinity) }
        }
        .task(id: player.song?.id) {
            lyrics = nil
            looking = true
            if let song = player.song { lyrics = await AppModel.shared.lyrics.lyrics(song) }
            looking = false
        }
    }

    /// The line being sung, lit word by word.
    private struct Sung: View {
        let line: LyricLine
        @Environment(Player.self) private var player
        /// The player reports its place a few times a second; between reports the clock carries on.
        @State private var anchor = (at: 0.0, date: Date.now)
        var body: some View {
            TimelineView(.animation(paused: !player.playing)) { time in
                let at = anchor.at + (player.playing ? min(0.6, time.date.timeIntervalSince(anchor.date)) * AppModel.shared.store.settings.speed : 0)
                line.words.reduce(Text("")) { text, word in
                    let lit = min(1, max(0, (at - word.start + 0.05) / max(0.08, word.end - word.start)))
                    return text + Text(word.text).foregroundStyle(.white.opacity(0.4 + 0.6 * lit))
                }
            }
            .onChange(of: player.position, initial: true) { _, at in anchor = (at, .now) }
        }
    }
}
