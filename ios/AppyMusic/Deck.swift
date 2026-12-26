import AVFoundation

/// One of the player's two turntables: a file, its speed, and everything its sound goes through.
@MainActor final class Deck {
    private let engine: AVAudioEngine
    private let node = AVAudioPlayerNode()
    private let stretch = AVAudioUnitTimePitch()
    private let unit: AVAudioUnitEffect
    let effect: AppyEffect
    private var format: AVAudioFormat?
    private(set) var file: AVAudioFile?
    private(set) var item: Player.Item?
    /// Where in the song the node's own count began, and the last place heard.
    private var base = 0.0
    private var held = 0.0
    private(set) var rolling = false

    init(engine: AVAudioEngine) {
        AppyEffect.enroll()
        self.engine = engine
        unit = AVAudioUnitEffect(audioComponentDescription: AppyEffect.kind)
        effect = unit.auAudioUnit as! AppyEffect
        [node, stretch, unit].forEach(engine.attach)
        connect(AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!)
    }

    private func connect(_ next: AVAudioFormat) {
        guard next != format else { return }
        format = next
        engine.connect(node, to: stretch, format: next)
        engine.connect(stretch, to: unit, format: next)
        engine.connect(unit, to: engine.mainMixerNode, format: next)
    }

    var length: Double { file.map { Double($0.length) / $0.processingFormat.sampleRate } ?? 0 }

    func load(_ item: Player.Item, _ url: URL, at seconds: Double, rate: Double = 1, fader: Double = 1) throws {
        node.stop()
        rolling = false
        let file = try AVAudioFile(forReading: url)
        guard file.length > 0, file.processingFormat.channelCount <= 2 else { throw Failure("This file has no sound an iPhone can play") }
        self.item = item
        self.file = file
        connect(file.processingFormat)
        aim(low: 20_000, high: 20)
        self.rate = rate
        self.fader = fader
        seek(seconds)
    }

    func seek(_ seconds: Double) {
        guard let file else { return }
        let was = rolling
        node.stop()
        let sampleRate = file.processingFormat.sampleRate
        let from = min(max(0, AVAudioFramePosition(seconds * sampleRate)), max(0, file.length - 1))
        base = Double(from) / sampleRate
        held = base
        node.scheduleSegment(file, startingFrame: from, frameCount: AVAudioFrameCount(file.length - from), at: nil)
        if was { node.play() }
    }

    func play() { guard file != nil, engine.isRunning else { return }; rolling = true; node.play() }
    func pause() { _ = seconds; rolling = false; node.pause() }

    /// After the engine was rebuilt, everything has to be handed over again.
    func revive() { let at = held, was = rolling; rolling = false; seek(at); if was { play() } }

    func clear() {
        node.stop()
        rolling = false
        file = nil
        item = nil
        base = 0
        held = 0
        rate = 1
        fader = 1
        aim(low: 20_000, high: 20)
    }

    /// Seconds into the song, as of the last stretch of sound that was made.
    var seconds: Double {
        if rolling, let time = node.lastRenderTime, let played = node.playerTime(forNodeTime: time), played.isSampleTimeValid {
            held = min(length, max(base, base + Double(played.sampleTime) / played.sampleRate))
        }
        return held
    }
    var ended: Bool { file != nil && rolling && seconds >= length - 0.005 }

    // The listener's own speed and pitch, under whatever a mix asks for.
    var listening = 1.0 { didSet { if oldValue != listening { bend() } } }
    var pitch = 0.0 { didSet { if oldValue != pitch { bend() } } }
    var rate = 1.0 { didSet { bend() } }
    private func bend() {
        let speed = Float(rate * listening)
        if stretch.rate != speed { stretch.rate = speed }
        if stretch.pitch != Float(pitch * 100) { stretch.pitch = Float(pitch * 100) }
    }

    /// The mix's fader, under which `gain` levels a loud song.
    var fader = 1.0 { didSet { effect.fader = Float(fader * gain) } }
    var gain = 1.0 { didSet { effect.fader = Float(fader * gain) } }
    func aim(low: Double, high: Double) { effect.aimLowPass(Float(low), highPass: Float(high)) }
}
