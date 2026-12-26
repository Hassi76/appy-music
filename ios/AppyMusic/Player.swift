/*
 * Two decks behind one player. How a mix is prepared, lined up and handed over follows HaloPlayer.kt in the
 * Android app, whose mixing is after BitChord's CrossfadeController (GPL-3.0-or-later).
 */
import AVFoundation
import AppyEngine
import MediaPlayer
import SwiftUI

@MainActor @Observable final class Player {
    struct Item: Identifiable, Equatable { let id = UUID(); let song: Song }
    enum Repeating: Int { case off, all, one }
    struct MixView: Equatable { let from: Song; let to: Song; var progress: Double; let style: String; let beatMatched: Bool }
    struct Upcoming: Equatable { let start: Double; let end: Double; let style: String; let beatMatched: Bool }

    private(set) var queue: [Item] = []
    private(set) var index = 0
    private(set) var playing = false
    private(set) var loading = false
    private(set) var position = 0.0
    private(set) var duration = 0.0
    private(set) var mix: MixView?
    private(set) var upcoming: Upcoming?
    private(set) var shuffled = false
    var repeating = Repeating.off { didSet { dropMix() } }
    /// When to stop: a clock time, the end of this song (infinity), or nil.
    private(set) var sleepAt: Double?
    var trouble: String?
    var current: Item? { queue.indices.contains(index) ? queue[index] : nil }
    var song: Song? { current?.song }

    @ObservationIgnored let store: Store
    @ObservationIgnored let analyzer: Analyzer
    @ObservationIgnored let fetcher: Fetcher
    @ObservationIgnored let library: Library
    // Made when something is first played: opening the app must not wait for the phone's sound system.
    @ObservationIgnored private(set) lazy var engine: AVAudioEngine = {
        let engine = AVAudioEngine()
        if let offline { try? engine.enableManualRenderingMode(.offline, format: offline, maximumFrameCount: 4096) }
        return engine
    }()
    @ObservationIgnored private lazy var active = Deck(engine: engine)
    @ObservationIgnored private lazy var spare = Deck(engine: engine)
    @ObservationIgnored private var built = false
    @ObservationIgnored private var ordered: [Item]?
    @ObservationIgnored private var starting: Task<Void, Never>?
    @ObservationIgnored private var ahead: Task<Void, Never>?
    @ObservationIgnored private var extending = false
    @ObservationIgnored private var nextTry = 0.0
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var counted: UUID?
    /// The last beat errors that were measured, in seconds, for the tests and the log.
    @ObservationIgnored private(set) var beatErrors: [Double] = []
    /// Time as the mixing sees it. The tests render faster than real time and bring their own.
    @ObservationIgnored var now: () -> Double = { CACurrentMediaTime() }
    @ObservationIgnored private let offline: AVAudioFormat?

    init(store: Store, library: Library, analyzer: Analyzer, fetcher: Fetcher, offline: AVAudioFormat? = nil) {
        self.store = store
        self.library = library
        self.analyzer = analyzer
        self.fetcher = fetcher
        self.offline = offline
        if offline == nil {
            listen()
            queue = store.data.queue.map { Item(song: $0) }
            index = min(max(0, store.data.index), max(0, queue.count - 1))
            position = store.data.place
            duration = song?.duration ?? 0
        }
    }

    // MARK: The queue

    func play(_ songs: [Song], from: Int = 0) {
        guard songs.indices.contains(from) else { return }
        queue = songs.map { Item(song: $0) }
        index = from
        ordered = nil
        if shuffled { shuffled = false; toggleShuffle() }
        start(at: 0, play: true)
    }
    /// Plays `song`, and then whatever is like it.
    func radio(_ song: Song) { play([song]); extend() }
    func playNext(_ song: Song) {
        guard current != nil else { return play([song]) }
        queue.insert(Item(song: song), at: index + 1)
        queueChanged()
    }
    func playLast(_ song: Song) {
        guard current != nil else { return play([song]) }
        queue.append(Item(song: song))
        queueChanged()
    }
    func jump(to item: Item) { if let at = queue.firstIndex(of: item) { index = at; start(at: 0, play: true) } }
    func removeUpcoming(at offsets: IndexSet) { queue.remove(atOffsets: IndexSet(offsets.map { $0 + index + 1 })); queueChanged() }
    func moveUpcoming(from: IndexSet, to: Int) { queue.move(fromOffsets: IndexSet(from.map { $0 + index + 1 }), toOffset: to + index + 1); queueChanged() }

    func toggleShuffle() {
        guard let current else { shuffled.toggle(); return }
        shuffled.toggle()
        if shuffled {
            ordered = queue
            queue = [current] + queue.filter { $0 != current }.shuffled()
            index = 0
        } else if let was = ordered {
            queue = was + queue.filter { !was.contains($0) }
            index = queue.firstIndex(of: current) ?? 0
            ordered = nil
        }
        queueChanged()
    }

    private func queueChanged() { dropMix(); lookAhead(); keepPlace() }

    private var nextIndex: Int? {
        if index + 1 < queue.count { return index + 1 }
        return repeating == .all && !queue.isEmpty ? 0 : nil
    }

    // MARK: Controls

    func toggle() { setPlaying(!playing) }

    func setPlaying(_ on: Bool) {
        guard current != nil, on != playing else { return }
        if on {
            guard built, active.item == current else { return start(at: position, play: true) }
            guard wake() else { return }
            playing = true
            active.play()
            if case .blending = stage { spare.play() } else if case .armed(let a) = stage, a.rolling { spare.play() }
        } else {
            playing = false
            active.pause()
            if spare.rolling { spare.pause() }
            if offline == nil { engine.pause() }
            keepPlace()
        }
        schedule()
        announce()
    }

    func next() {
        guard let to = nextIndex else { return }
        index = to
        start(at: 0, play: true)
    }
    func previous() {
        if position > 3 || index == 0 { seek(0) } else { index -= 1; start(at: 0, play: true) }
    }
    func seek(_ seconds: Double) {
        dropMix()
        position = min(max(0, seconds), max(0, duration - 0.5))
        if built, active.item == current { active.seek(position) }
        announce()
    }

    private func start(at seconds: Double, play: Bool) {
        dropMix()
        guard let item = current else { return }
        if built { active.clear() }
        position = seconds
        duration = item.song.duration
        loading = true
        starting?.cancel()
        starting = Task {
            do {
                let url = try await fetcher.fetch(item.song)
                guard !Task.isCancelled, current == item else { return }
                guard wake() else { loading = false; return }
                try active.load(item, url, at: seconds)
                level(at: 1)
                loading = false
                playing = play
                if play { active.play() }
                started()
                schedule()
            } catch {
                guard !Task.isCancelled, current == item else { return }
                loading = false
                trouble = "\(item.song.title): \(error.localizedDescription)"
                log.error("Could not play \(item.song.title, privacy: .public): \(error.localizedDescription, privacy: .public)")
                playing = false
                announce()
            }
        }
        announce()
    }

    /// A song has become the one on screen.
    private func started() {
        duration = active.length
        announce()
        lookAhead()
        if queue.count - index <= 3 { extend() }
        keepPlace()
    }

    /// Starts the sound hardware. False, with a word to the listener, when something else has it.
    private func wake() -> Bool {
        if built, engine.isRunning { return true }
        do {
            if offline == nil {
                try AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
                try AVAudioSession.sharedInstance().setActive(true)
            }
            if !built { _ = (active, spare); built = true; applySound() }
            try engine.start()
            return true
        } catch {
            trouble = "The sound could not be started: \(error.localizedDescription)"
            log.error("Engine: \(error.localizedDescription, privacy: .public)")
            return false
        }
    }

    // MARK: Looking ahead

    /// Fetches the next two songs and measures them, so a plan is ready long before it is needed.
    private func lookAhead() {
        ahead?.cancel()
        let coming = (index + 1...index + 2).compactMap { queue.indices.contains($0) ? queue[$0].song : nil }
        measureAhead()
        ahead = Task {
            for song in coming where !fetcher.isReady(song) {
                do { _ = try await fetcher.fetch(song) } catch { log.error("Could not fetch ahead \(song.title, privacy: .public): \(error.localizedDescription, privacy: .public)") }
                if Task.isCancelled { return }
                measureAhead()
            }
        }
    }
    private func measureAhead() {
        guard store.settings.automix else { return }
        analyzer.prepare((index...index + 2).compactMap { i in queue.indices.contains(i) ? fetcher.file(queue[i].song).map { (queue[i].song, $0) } : nil })
    }
    /// Tries again for what the network let down.
    private func keepSupplied() {
        guard now() > nextTry else { return }
        nextTry = now() + 12
        if queue.count - index <= 3 { extend() }
        if let to = nextIndex, !fetcher.isReady(queue[to].song) { lookAhead() }
    }
    /// Autoplay: more songs like the last one.
    private func extend() {
        guard store.settings.autoplay, store.settings.online || queue.last?.song.isLocal == true, repeating == .off, !extending, offline == nil, let last = queue.last?.song else { return }
        extending = true
        Task {
            defer { extending = false }
            let have = Set(queue.map(\.song.id))
            var fresh: [Song] = []
            if last.isYouTube { fresh = ((try? await YouTubeMusic.radio(last)) ?? []).filter { !have.contains($0.id) } }
            else if last.isLocal { fresh = library.songs.filter { !have.contains($0.id) }.shuffled() }
            guard !fresh.isEmpty, queue.last?.song == last else { return }
            let items = fresh.prefix(10).map { Item(song: $0) }
            queue += items
            ordered? += items
            if case .idle = stage { lookAhead() }
        }
    }

    // MARK: Mixing

    private final class Armed {
        let item: Item, mix: Mix?, start: Double, cue: Double, preroll: Double
        let rampSteps: Int, rampBeat: Double
        var rampStep = 0, rolling = false
        var errors: [Double] = [], nudgeUntil = 0.0, quietUntil = 0.0
        init(item: Item, mix: Mix?, start: Double = 0, cue: Double = 0, preroll: Double = 0) {
            self.item = item; self.mix = mix; self.start = start; self.cue = cue; self.preroll = preroll
            let bend = mix.map { abs($0.outRate - 1) } ?? 0
            rampSteps = bend < 1e-4 ? 0 : Int((bend / Player.tempoStep).rounded(.up))
            rampBeat = mix.map { $0.beatSeconds > 0 ? $0.beatSeconds : 0.5 } ?? 0.5
        }
    }
    private final class Blend { let armed: Armed, from: Song; var handed = false; init(_ a: Armed, _ from: Song) { armed = a; self.from = from } }
    private enum Stage { case idle, armed(Armed), blending(Blend) }
    @ObservationIgnored private var stage = Stage.idle

    private static let tempoStep = 0.0075, armLead = 6.0, gaplessLead = 8.0, prerollTime = 2.5, lateStart = 1.2, loadTime = 0.6, minBlend = 1.5
    private static let silentNudge = 0.25, heardNudge = 0.03, targetRMS = 0.178

    private func schedule() {
        timer?.invalidate()
        guard playing, offline == nil else { return }
        let wait: Double
        switch stage {
        case .blending: wait = 0.03
        case .armed(let a): wait = a.mix != nil ? 0.03 : duration - active.seconds < 0.6 ? 0.008 : 0.2
        case .idle: wait = 0.25
        }
        let timer = Timer(timeInterval: wait, repeats: false) { [weak self] _ in MainActor.assumeIsolated { self?.tick(); self?.schedule() } }
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    func tick() {
        guard playing, active.item != nil else { return }
        driveSleep()
        level(at: 0.12)
        keepSupplied()
        easeBack()
        switch stage {
        case .idle: considerNext()
        case .armed(let a): if let mix = a.mix { approach(a, mix) }
        case .blending(let b): blend(b)
        }
        if case .blending = stage {} else if active.ended { finished() }
        let at = active.seconds
        if abs(at - position) > 0.02 { position = at }
        countPlay()
    }

    private func considerNext() {
        // Stopping after this song means nothing may be mixed into it.
        guard let from = song, sleepAt != .infinity, repeating != .one, let to = nextIndex, let url = fetcher.file(queue[to].song) else { upcoming = nil; return }
        let next = queue[to], at = active.seconds, length = active.length
        guard let mix = plan(from, next.song, at, length), !mix.gapless else {
            upcoming = nil
            if length - at < Player.gaplessLead { arm(Armed(item: next, mix: nil), url, at: 0) }
            return
        }
        let coming = Upcoming(start: mix.startTime, end: mix.endTime, style: mix.style, beatMatched: mix.beatMatched)
        if coming != upcoming { upcoming = coming }
        let bend = abs(mix.outRate - 1)
        let ramp = bend < 1e-4 ? 0 : (bend / Player.tempoStep).rounded(.up) * max(0.3, mix.beatSeconds)
        if at < mix.startTime - ramp - Player.armLead { return }

        // Arriving late (a seek into the last seconds) still mixes, over what is left.
        let start = max(mix.startTime, at + Player.lateStart)
        if mix.endTime - start < Player.minBlend {
            if length - at < Player.gaplessLead { arm(Armed(item: next, mix: nil), url, at: 0) }
            return
        }
        let cue = mix.cue + (start - mix.startTime) * mix.inRate / mix.outRate
        let preroll = max(0, min(Player.prerollTime, cue / mix.inRate, start - at - Player.loadTime))
        log.info("Mix \(from.title, privacy: .public) -> \(next.song.title, privacy: .public): \(mix.reason, privacy: .public) \(mix.style, privacy: .public) at \(start, format: .fixed(precision: 1)) s for \(mix.endTime - start, format: .fixed(precision: 1)) s, cue \(cue, format: .fixed(precision: 1)) s, rates \(mix.outRate, format: .fixed(precision: 3))/\(mix.inRate, format: .fixed(precision: 3))")
        arm(Armed(item: next, mix: mix, start: start, cue: cue, preroll: preroll), url, at: cue - preroll * mix.inRate)
    }

    private func plan(_ from: Song, _ to: Song, _ at: Double, _ length: Double) -> Mix? {
        let s = store.settings
        if !s.automix && s.crossfade < 0.5 { return nil }
        let inOrder = !shuffled && !from.album.isEmpty && from.album == to.album && from.artist == to.artist && to.track == from.track + 1
        if !s.automix && inOrder { return nil }
        func info(_ song: Song, _ seconds: Double) -> SongInfo { SongInfo(id: song.id, title: song.title, artist: song.artist, album: song.album, seconds: seconds) }
        return analyzer.engine.plan(from: analyzer.analysis(from), to: analyzer.analysis(to), current: info(from, length), next: info(to, to.duration > 0 ? to.duration : analyzer.analysis(to).duration),
                                    position: at, crossfade: s.crossfade < 0.5 ? 6 : s.crossfade, smart: s.automix, inOrder: inOrder, phraseBars: Int32(s.phraseBars))
    }

    private func arm(_ a: Armed, _ url: URL, at seconds: Double) {
        do {
            try spare.load(a.item, url, at: seconds, rate: a.mix?.inRate ?? 1, fader: a.mix == nil ? 1 : 0)
            level(at: 1)
            stage = .armed(a)
        } catch {
            // Unreadable: take it out and let the one after it be cued instead.
            log.error("Could not load \(a.item.song.title, privacy: .public): \(error.localizedDescription, privacy: .public)")
            queue.removeAll { $0 == a.item }
            index = queue.firstIndex { $0 == active.item } ?? index
        }
    }

    /// The seconds before the blend: bring the tempo up, then roll the next song silently and line it up.
    private func approach(_ a: Armed, _ mix: Mix) {
        let at = active.seconds
        if a.rampStep < a.rampSteps {
            let from = a.start - Double(a.rampSteps) * a.rampBeat
            let due = min(a.rampSteps, max(0, Int(((at - from) / a.rampBeat + 1).rounded(.down))))
            if due > a.rampStep {
                ease = nil
                a.rampStep = due
                active.rate = 1 + (mix.outRate - 1) * Double(due) / Double(a.rampSteps)
            }
        }
        if !a.rolling, at >= a.start - a.preroll * mix.outRate {
            a.rolling = true
            a.quietUntil = now() + 0.35
            beatErrors = []
            spare.play()
        }
        if a.rolling { align(a, mix, active, spare, Player.silentNudge) }
        if a.rolling, at >= a.start, let from = song {
            let b = Blend(a, from)
            stage = .blending(b)
            blend(b)
        }
    }

    private func blend(_ b: Blend) {
        let a = b.armed, mix = a.mix!
        let out = b.handed ? spare : active, into = b.handed ? active : spare
        let progress = out.ended || out.file == nil ? 1 : min(1, max(0, (out.seconds - a.start) / (mix.endTime - a.start)))
        let levels = mix.levels(progress: progress), filters = mix.filters(progress: progress)
        into.fader = Double(levels.incoming)
        out.fader = Double(levels.outgoing)
        into.aim(low: Double(filters.incoming.lowPass), high: Double(filters.incoming.highPass))
        out.aim(low: Double(filters.outgoing.lowPass), high: Double(filters.outgoing.highPass))
        if progress < 0.35 { align(a, mix, out, into, Player.heardNudge) } else if a.nudgeUntil != 0 { endNudge(a, mix, into) }
        self.mix = MixView(from: b.from, to: a.item.song, progress: progress, style: mix.style, beatMatched: mix.beatMatched)
        if !b.handed, progress >= mix.handoffAt { b.handed = true; takeOver(a.item) }
        if progress >= 1 {
            stage = .idle
            self.mix = nil
            spare.clear()
            active.fader = 1
            active.aim(low: 20_000, high: 20)
            ease = Ease(rate: mix.inRate, beat: mix.beatSeconds > 0 ? mix.beatSeconds : 0.5, from: active.seconds)
        }
    }

    /// The incoming deck becomes the player: from here on it is the song on screen.
    private func takeOver(_ item: Item) {
        swap(&active, &spare)
        upcoming = nil
        index = queue.firstIndex(of: item) ?? index
        position = active.seconds
        started()
    }

    /// Ends any mix now, leaving the active deck alone at its own tempo.
    private func dropMix() {
        guard built else { return }
        if case .idle = stage {} else {
            stage = .idle
            spare.clear()
            active.fader = 1
            active.aim(low: 20_000, high: 20)
        }
        if mix != nil { mix = nil }
        if upcoming != nil { upcoming = nil }
        ease = nil
        if active.rate != 1 { active.rate = 1 }
    }

    /// Rides the incoming song's speed for a moment to put its beats on the outgoing ones: measure (the median of a few
    /// readings), nudge for exactly long enough to close the gap, let it play out, measure again.
    private func align(_ a: Armed, _ mix: Mix, _ out: Deck, _ into: Deck, _ nudge: Double) {
        let clock = now()
        if a.nudgeUntil != 0 { if clock >= a.nudgeUntil { endNudge(a, mix, into) }; return }
        guard mix.beatMatched, clock >= a.quietUntil, out.rolling, into.rolling else { return }
        let before = into.seconds, outAt = out.seconds, inAt = (before + into.seconds) / 2
        a.errors.append(mix.beatError(outAt: outAt, inAt: inAt, blendStart: a.start, blendCue: a.cue))
        guard a.errors.count >= 5 else { return }
        let error = a.errors.sorted()[2]
        a.errors = []
        beatErrors.append(error)
        log.info("Beat error \(error * 1000, format: .fixed(precision: 0)) ms")
        if abs(error) < 0.008 { a.quietUntil = clock + 0.5; return }
        into.rate = mix.inRate * (error > 0 ? 1 - nudge : 1 + nudge)
        a.nudgeUntil = clock + min(1.5, max(0.001, abs(error) / (mix.inRate * nudge)))
    }
    private func endNudge(_ a: Armed, _ mix: Mix, _ into: Deck) {
        into.rate = mix.inRate
        a.nudgeUntil = 0
        a.quietUntil = now() + 0.4
    }

    /// Walks a beat-matched song back to its own tempo, a step per beat, too small to hear.
    private struct Ease {
        var rate: Double, step: Double, beat: Double, nextAt: Double
        init?(rate: Double, beat: Double, from: Double) {
            guard abs(rate - 1) > 1e-4 else { return nil }
            self.rate = rate
            step = (rate - 1) / (abs(rate - 1) / Player.tempoStep).rounded(.up)
            self.beat = beat
            nextAt = from + beat
        }
    }
    @ObservationIgnored private var ease: Ease?
    private func easeBack() {
        if case .blending = stage { return }
        guard var e = ease, active.seconds >= e.nextAt else { return }
        e.rate -= e.step
        e.nextAt += e.beat
        let done = abs(e.rate - 1) < 1e-4
        active.rate = done ? 1 : e.rate
        ease = done ? nil : e
    }

    private func finished() {
        if sleepAt == .infinity { sleepAt = nil; seek(0); return setPlaying(false) }
        if repeating == .one { counted = nil; active.seek(0); return }
        if case .armed(let a) = stage {
            // Nothing to blend, or the blend never got its turn: the next song is loaded, so just start it.
            stage = .idle
            if a.mix != nil { spare.seek(0) }
            spare.rate = 1
            spare.fader = 1
            spare.play()
            // The old deck is left to run dry: its last moment of sound is still on its way out.
            takeOver(a.item)
        } else if nextIndex != nil { next() } else { seek(0); setPlaying(false) }
    }

    // MARK: Sound

    func applySound() {
        guard built else { return }
        let s = store.settings
        for deck in [active, spare] {
            deck.listening = s.speed
            deck.pitch = s.pitch
            deck.effect.setBands(s.equalizer ? s.bands.map { NSNumber(value: $0) } : nil)
            deck.effect.setLeft(Float(min(1, 1 - s.balance)), right: Float(min(1, 1 + s.balance)), mono: s.mono, karaoke: Float(s.karaoke))
        }
        level(at: 1)
        // Only what changes the mix itself may disturb one that is under way.
        let mixing = [s.automix ? 1 : 0, Double(s.phraseBars), s.crossfade]
        if mixing != planned { planned = mixing; dropMix(); measureAhead() }
    }

    /// Turns loud masters down to a common level. Quiet ones are left alone rather than pushed into clipping.
    private func level(at share: Double) {
        for deck in [active, spare] {
            guard let song = deck.item?.song else { continue }
            var want = 1.0
            if store.settings.normalize {
                let loud = loudness[song.id] ?? analyzer.engine.loudness(analysis: analyzer.analysis(song))
                if analyzer.isMeasured(song) { loudness[song.id] = loud }
                if loud > 0 { want = min(1, max(0.35, Player.targetRMS / loud)) }
            }
            // Moved a little at a time: a song may be measured while it is playing.
            if abs(deck.gain - want) > 1e-4 { deck.gain = abs(deck.gain - want) < 0.02 || deck.fader == 0 ? want : deck.gain + (want - deck.gain) * share }
        }
    }
    @ObservationIgnored private var loudness: [String: Double] = [:]
    @ObservationIgnored private var planned: [Double] = []

    var stats: String {
        guard built, let file = active.file else { return "" }
        let kind = file.url.pathExtension.uppercased().replacingOccurrences(of: "M4A", with: "AAC")
        return "\(kind)  ·  \((file.fileFormat.sampleRate / 1000).formatted()) kHz  ·  \(file.fileFormat.channelCount == 1 ? "Mono" : "Stereo")"
    }
    func takePeak() -> Float { max(active.effect.takePeak(), spare.effect.takePeak()) }

    // MARK: Sleep

    func sleep(minutes: Int?) {
        sleepAt = minutes.map { $0 == 0 ? .infinity : now() + Double($0) * 60 }
        if built, case .idle = stage { active.fader = 1 }
        if minutes == 0 { dropMix() }
    }
    private func driveSleep() {
        guard let at = sleepAt, at != .infinity else { return }
        let left = at - now()
        if left <= 0 { sleepAt = nil; setPlaying(false); active.fader = 1 }
        else if left < 6, case .idle = stage { active.fader = left / 6 }
    }

    // MARK: Listening history and the last place

    private func countPlay() {
        guard let item = active.item, counted != item.id, position > min(30, duration / 2) else { return }
        counted = item.id
        store.played(item.song)
        keepPlace()
    }
    func keepPlace() {
        guard offline == nil else { return }
        store.data.queue = queue.map(\.song)
        store.data.index = index
        store.data.place = position
    }

    // MARK: The rest of the phone

    private func listen() {
        let center = NotificationCenter.default
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let kind = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            let resume = (note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt).map { AVAudioSession.InterruptionOptions(rawValue: $0).contains(.shouldResume) } ?? false
            MainActor.assumeIsolated {
                guard let self else { return }
                if kind == .began { self.interrupted = self.playing; self.setPlaying(false) }
                else if self.interrupted, resume { self.setPlaying(true) }
            }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            let why = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            // Headphones pulled out: the room should not hear the rest.
            if why == .oldDeviceUnavailable { MainActor.assumeIsolated { self?.setPlaying(false) } }
        }
        center.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.built, self.playing else { return }
                if self.wake() { self.active.revive(); if self.spare.item != nil { self.spare.revive() } }
            }
        }
        let remote = MPRemoteCommandCenter.shared()
        func on(_ command: MPRemoteCommand, _ act: @escaping @MainActor (Player, MPRemoteCommandEvent) -> Void) {
            command.addTarget { [weak self] event in
                MainActor.assumeIsolated { if let self { act(self, event) } }
                return .success
            }
        }
        on(remote.playCommand) { p, _ in p.setPlaying(true) }
        on(remote.pauseCommand) { p, _ in p.setPlaying(false) }
        on(remote.togglePlayPauseCommand) { p, _ in p.toggle() }
        on(remote.nextTrackCommand) { p, _ in p.next() }
        on(remote.previousTrackCommand) { p, _ in p.previous() }
        on(remote.changePlaybackPositionCommand) { p, e in if let e = e as? MPChangePlaybackPositionCommandEvent { p.seek(e.positionTime) } }
    }
    @ObservationIgnored private var interrupted = false

    /// The lock screen, Control Centre and the Dynamic Island.
    private func announce() {
        guard offline == nil else { return }
        let center = MPNowPlayingInfoCenter.default()
        guard let song else { center.nowPlayingInfo = nil; return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: song.title, MPMediaItemPropertyArtist: song.artist, MPMediaItemPropertyAlbumTitle: song.album,
            MPMediaItemPropertyPlaybackDuration: duration, MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? store.settings.speed : 0,
        ]
        if let art = Covers.ready(song) { info[MPMediaItemPropertyArtwork] = artwork(art) } else {
            Task { if await Covers.load(song, store.settings.servers) != nil, self.song == song { announce() } }
        }
        center.nowPlayingInfo = info
        center.playbackState = playing ? .playing : .paused
    }
}

/// Called by the system on its own thread, so it must not belong to the main one.
private nonisolated func artwork(_ image: UIImage) -> MPMediaItemArtwork { MPMediaItemArtwork(boundsSize: image.size) { _ in image } }
