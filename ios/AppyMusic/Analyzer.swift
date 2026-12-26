import AVFoundation
import AppyEngine
import os

let log = Logger(subsystem: "com.appy.music", category: "automix")

/// Measures songs for Automix, on the phone, one at a time and off the main thread.
@MainActor @Observable final class Analyzer {
    /// The song being measured, by id.
    private(set) var busy: String?
    /// Ticks whenever a result lands.
    private(set) var version = 0
    @ObservationIgnored let engine = Automix()
    @ObservationIgnored private var results: [String: TrackAnalysis] = [:]
    @ObservationIgnored private var blanks: [String: TrackAnalysis] = [:]
    @ObservationIgnored private var waiting: [(Song, URL)] = []
    @ObservationIgnored private let queue = DispatchQueue(label: "appy.analyzer", qos: .utility)
    @ObservationIgnored private nonisolated(unsafe) let native: AppyNative = {
        func model(_ name: String) -> String { Bundle.main.path(forResource: name, ofType: "onnx") ?? "" }
        return AppyNative(beatModel: model("beat_this_final0_q8"), vocalModel: model("vocals_umxhq_int8"), threads: Int32(min(3, max(1, ProcessInfo.processInfo.activeProcessorCount - 2))))
    }()

    /// What the models said, kept raw: a song is only ever listened to once.
    struct Measured: Codable {
        var duration: Double
        var features: String
        var regions: [Piece]
        struct Piece: Codable { var start, seconds: Double; var beats, downbeats, vocals, level: Data? }
    }

    func analysis(_ song: Song) -> TrackAnalysis {
        if let found = results[song.id] { return found }
        if let blank = blanks[song.id] { return blank }
        if let data = try? Data(contentsOf: Analyzer.file(song)), let saved = try? PropertyListDecoder().decode(Measured.self, from: data),
           song.duration <= 0 || abs(saved.duration - song.duration) < 3, let found = Analyzer.assemble(engine, song.id, saved) {
            results[song.id] = found
            return found
        }
        let blank = engine.unknown(id: song.id)
        blanks[song.id] = blank
        return blank
    }
    func isMeasured(_ song: Song) -> Bool { !analysis(song).status.isEmpty }
    var measuredCount: Int { _ = version; return results.count }

    /// Measures these next, in this order, instead of anything else that was waiting.
    func prepare(_ songs: [(Song, URL)]) {
        waiting = songs.filter { !isMeasured($0.0) && $0.0.id != busy }
        next()
    }

    private func next() {
        guard busy == nil, !waiting.isEmpty else { return }
        let (song, url) = waiting.removeFirst()
        busy = song.id
        let native = native, engine = engine
        queue.async {
            let started = CACurrentMediaTime()
            let measured = Analyzer.measure(url, native, engine)
            let found = measured.flatMap { Analyzer.assemble(engine, song.id, $0) }
            if let measured, found != nil {
                let coder = PropertyListEncoder()
                coder.outputFormat = .binary
                try? coder.encode(measured).write(to: Analyzer.file(song), options: .atomic)
            }
            let took = CACurrentMediaTime() - started
            DispatchQueue.main.async { [self] in
                MainActor.assumeIsolated {
                    if let found {
                        results[song.id] = found
                        log.info("\(song.title, privacy: .public): \(found.bpm, format: .fixed(precision: 1)) BPM \(found.key, privacy: .public) confidence \(found.beatConfidence, format: .fixed(precision: 2)) in \(took, format: .fixed(precision: 1)) s")
                    } else {
                        // Not tried again until the app is next opened; a plain crossfade is used instead.
                        let empty = engine.assemble(id: song.id, duration: song.duration, span: AppyNative.span, features: "{}", regions: [])
                        results[song.id] = empty
                        log.error("Could not measure \(song.title, privacy: .public): \(native.problem ?? "unreadable", privacy: .public)")
                    }
                    busy = nil
                    version += 1
                    next()
                }
            }
        }
    }

    private nonisolated static func file(_ song: Song) -> URL { Folders.measured.appending(path: song.fileName + ".plist") }

    nonisolated static func assemble(_ engine: Automix, _ id: String, _ m: Measured) -> TrackAnalysis? {
        engine.assemble(id: id, duration: m.duration, span: AppyNative.span, features: m.features, regions: m.regions.map {
            Region(start: $0.start, seconds: $0.seconds, beats: $0.beats, downbeats: $0.downbeats, beatRate: AppyNative.beatRate, vocals: $0.vocals, vocalRate: AppyNative.vocalRate, level: $0.level)
        })
    }

    nonisolated static func measure(_ url: URL, _ native: AppyNative, _ engine: Automix) -> Measured? {
        guard let file = try? AVAudioFile(forReading: url), file.length > 0 else { return nil }
        let rate = file.processingFormat.sampleRate, duration = Double(file.length) / rate
        // Pass 1: the whole song through the C++ analyser: structure, key, energy, cue points.
        var features: String?
        autoreleasepool {
            var mono: [Float] = []
            mono.reserveCapacity(Int(file.length))
            while let part = read(file, frames: 1 << 18) { mono += mixed(part) }
            features = Double(mono.count) < Double(file.length) * 0.95 ? nil : native.structure(of: mono, count: mono.count, rate: rate, duration: duration)
        }
        guard let features else { return nil }
        // Pass 2: the beat and vocal models over the opening and the ending, which is all a mix reads.
        var pieces: [Measured.Piece] = []
        for span in engine.spans(duration: duration, span: AppyNative.span) {
            autoreleasepool {
                file.framePosition = AVAudioFramePosition(span.start * rate)
                guard let part = read(file, frames: AVAudioFrameCount((span.end - span.start) * rate)), Double(part.frameLength) > rate else { return }
                let count = Int(part.frameLength), mono = mixed(part)
                let left = part.floatChannelData![0], right = part.format.channelCount > 1 ? part.floatChannelData![1] : left
                let beats = native.beats(in: mono, count: count, rate: rate)
                pieces.append(.init(start: span.start, seconds: Double(count) / rate, beats: beats?.beats, downbeats: beats?.downbeats,
                                    vocals: native.singing(in: left, right: right, count: count, rate: rate), level: level(mono, rate)))
            }
        }
        return Measured(duration: duration, features: features, regions: pieces)
    }

    private nonisolated static func read(_ file: AVAudioFile, frames: AVAudioFrameCount) -> AVAudioPCMBuffer? {
        let left = AVAudioFrameCount(clamping: max(0, file.length - file.framePosition))
        guard left > 0, let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: min(frames, left)),
              (try? file.read(into: buffer, frameCount: min(frames, left))) != nil, buffer.frameLength > 0 else { return nil }
        return buffer
    }

    private nonisolated static func mixed(_ b: AVAudioPCMBuffer) -> [Float] {
        let count = Int(b.frameLength), data = b.floatChannelData!
        guard b.format.channelCount > 1 else { return Array(UnsafeBufferPointer(start: data[0], count: count)) }
        return [Float](unsafeUninitializedCapacity: count) { out, made in
            for i in 0..<count { out[i] = (data[0][i] + data[1][i]) * 0.5 }
            made = count
        }
    }

    /// Ten loudness values a second, -60 to 0 dB as 0 to 1.
    private nonisolated static func level(_ mono: [Float], _ rate: Double) -> Data {
        let frame = Int(rate / 10)
        let values = (0..<mono.count / frame).map { index -> Float in
            var sum = 0.0, n = 0.0
            for i in stride(from: index * frame, to: (index + 1) * frame, by: 4) { sum += Double(mono[i] * mono[i]); n += 1 }
            let rms = (sum / n).squareRoot()
            return rms <= 1e-3 ? 0 : Float(min(1, max(0, (20 * log10(rms) + 60) / 60)))
        }
        return values.withUnsafeBytes { Data($0) }
    }
}
