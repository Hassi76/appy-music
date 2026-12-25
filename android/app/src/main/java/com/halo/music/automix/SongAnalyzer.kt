/*
 * The analysis passes here are adapted from BitChord's TrackAnalyzer
 * (https://github.com/kushagrasinghx/BitChord, GPL-3.0-or-later), which ports
 * parts of Orchard (https://github.com/SFG5453/Orchard, AGPL-3.0-or-later).
 * The streaming, caching and catalogue-matching halves are gone: every file is local.
 */
package com.halo.music.automix

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import com.halo.music.library.Song
import com.music.bitchord.playback.smart.AnalysisStore
import com.music.bitchord.playback.smart.AudioDecoder
import com.music.bitchord.playback.smart.BeatSide
import com.music.bitchord.playback.smart.BeatTracker
import com.music.bitchord.playback.smart.CurveWindow
import com.music.bitchord.playback.smart.LEVEL_FRAME_RATE
import com.music.bitchord.playback.smart.LocalAudioSource
import com.music.bitchord.playback.smart.MelSpectrogram
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TrackFeatures
import com.music.bitchord.playback.smart.VocalSpectrogram
import com.music.bitchord.playback.smart.VocalTracker
import com.music.bitchord.playback.smart.heuristicVocalOnModelScale
import com.music.bitchord.playback.smart.levelFromRms
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/** Measures songs for Automix, on the phone, one at a time and off the playback thread. */
class SongAnalyzer(private val context: Context) {

    private val store = AnalysisStore { context.filesDir }
    private val results = ConcurrentHashMap<String, TrackAnalysis>()
    private val restored = ConcurrentHashMap.newKeySet<String>()

    private val power get() = com.halo.music.HaloApp.get().store.data.value.settings.automixPower
    private val threads = { when (power) { 0 -> 1; 2 -> Runtime.getRuntime().availableProcessors().coerceIn(1, 4); else -> (Runtime.getRuntime().availableProcessors() / 3).coerceIn(1, 3) } }
    private val beats = BeatTracker({ modelPath(BeatTracker.MODEL_ASSET) }, threads)
    private val vocals = VocalTracker({ modelPath(VocalTracker.MODEL_ASSET) }, threads)

    /** What the queue needs, in the order it will need it, and then whatever was asked for in bulk. */
    private val soon = ArrayDeque<Song>()
    private val later = LinkedHashSet<Song>()
    private var working = false
    /** What the queue is asking for right now; an urgent measurement outside it is abandoned. */
    @Volatile private var wanted: Set<String> = emptySet()
    /** The song at the head of the queue: its ending is what the coming mix needs, and never its opening. */
    @Volatile private var playing: String? = null
    private class Abandoned : Exception()

    /** Songs measured only where the coming mix needs them: an opening to mix into, or an ending to mix out of. Never saved. */
    private val openings = ConcurrentHashMap<String, TrackAnalysis>()
    private val openingTried = ConcurrentHashMap.newKeySet<String>()

    private val executor = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingDeque()) { task ->
        Thread(task, "halo-analyzer")
    }.apply { allowCoreThreadTimeOut(true) }

    private val _busyWith = MutableStateFlow<String?>(null)
    /** The song being measured right now, by key. */
    val busyWith: StateFlow<String?> = _busyWith

    private val _version = MutableStateFlow(0)
    /** Ticks whenever a result lands, so a screen showing tempo and key can re-read it. */
    val version: StateFlow<Int> = _version

    /** What is known about [song]; a blank analysis when it has not been measured. Never blocks for long. */
    fun analysisFor(song: Song): TrackAnalysis {
        results[song.key]?.let { return it }
        if (restored.add(song.key)) {
            runCatching { store.load(song.key) }.getOrNull()?.let {
                // MediaStore ids are reused after a rescan: a different length is a different file.
                if (song.durationMs <= 0 || abs(it.duration * 1000 - song.durationMs) < 2_500) {
                    results[song.key] = it
                    return it
                }
            }
        }
        return openings[song.key] ?: TrackAnalysis(trackId = song.key)
    }

    fun isMeasured(song: Song): Boolean = analysisFor(song).let { it.status == TrackAnalysis.STATUS_READY && it !== openings[song.key] }

    /** Measures [songs] next, in this order, ahead of anything else waiting. */
    fun prepare(songs: List<Song>) {
        wanted = songs.mapTo(HashSet()) { it.key }
        playing = songs.firstOrNull()?.key
        synchronized(soon) { soon.clear(); soon.addAll(songs) }
        work()
    }

    /** Works through [songs] whenever the queue has nothing to measure. */
    fun measureAll(songs: List<Song>) {
        synchronized(soon) { later.addAll(songs) }
        work()
    }

    fun stopMeasuringAll() = synchronized(soon) { later.clear() }

    private fun work() {
        synchronized(soon) {
            if (working) return
            working = true
        }
        executor.execute {
            while (true) {
                val (song, urgent) = synchronized(soon) {
                    val next = soon.removeFirstOrNull()
                    val bulk = if (next == null) later.firstOrNull()?.also(later::remove) else null
                    if (next == null && bulk == null) working = false
                    (next ?: bulk) to (next != null)
                }
                if (song == null) break
                if (isMeasured(song)) continue
                // A song about to be mixed is worth more of the processor than a library scan is.
                Process.setThreadPriority(if (urgent && power != 0) 4 else Process.THREAD_PRIORITY_BACKGROUND)
                // The next song's opening first: a few seconds of work that makes the coming mix possible.
                if (urgent) { nextOpening(); if (song.key != playing) openingOnce(song) }
                if (!isMeasured(song)) measure(song, urgent)
            }
        }
    }

    /** The opening of the song after the one playing, if it has arrived and nothing is known about it yet. */
    private fun nextOpening() {
        val next = synchronized(soon) { soon.firstOrNull { it.key != playing } } ?: return
        openingOnce(next)
    }

    private fun openingOnce(song: Song) {
        if (!isMeasured(song) && !openings.containsKey(song.key) && openingTried.add(song.key)) opening(song)
    }

    private fun opening(song: Song) {
        val started = System.currentTimeMillis()
        val found = runCatching {
            val (stereo, start) = open(song.uri)?.use { AudioDecoder.decodeRegionStereo(it, 0.0, 28.0) } ?: return
            val seconds = stereo.left.size / stereo.sampleRate
            if (seconds < 12) return
            val mono = FloatArray(stereo.left.size) { (stereo.left[it] + stereo.right[it]) * 0.5f }
            val features = TrackFeatures.resample(mono, stereo.sampleRate, TrackFeatures.sampleRate)?.let { TrackFeatures.analyze(it, seconds) } ?: return
            val grid = modelInput(stereo)?.let { beats.track(it, start) }
            val length = song.durationMs / 1000.0
            TrackAnalysis(
                status = TrackAnalysis.STATUS_READY, trackId = song.key, duration = length, contentEndTime = length,
                bpm = grid?.bpm ?: features.bpm, beatInterval = grid?.beatInterval ?: features.beatInterval,
                beatConfidence = grid?.beatConfidence ?: features.beatConfidence, downbeats = grid?.downbeats ?: features.downbeats,
                firstBeat = grid?.firstBeat ?: features.firstBeat, phraseBoundaries = features.phraseBoundaries, key = features.key, keyConfidence = features.keyConfidence,
                audibleStartTime = features.audibleStartTime, pickupTime = features.pickupTime, introEndTime = features.introEndTime, mixInTime = features.mixInTime,
                mixInCandidates = features.mixInCandidates, energyCurve = features.energyCurve, lowEnergyCurve = features.lowEnergyCurve,
                vocalActivityMask = features.vocalActivityMask.map(::heuristicVocalOnModelScale), vocalProbability = features.vocalProbability,
            )
        }.onFailure { Log.w(TAG, "Opening of ${song.title} failed", it) }.getOrNull() ?: return
        openings[song.key] = found
        Log.i(TAG, "Opening of ${song.title}: ${"%.1f".format(found.bpm)} BPM in ${System.currentTimeMillis() - started} ms")
        _version.value++
    }

    private fun measure(song: Song, urgent: Boolean) {
        _busyWith.value = song.key
        val started = System.currentTimeMillis()
        val stale = { urgent && song.key !in wanted }
        val attempt = runCatching { analyze(song, urgent, stale) }
        if (attempt.exceptionOrNull() is Abandoned) { _busyWith.value = null; return }
        val analysis = attempt
            .onFailure { Log.w(TAG, "Analysis of ${song.title} failed", it) }
            .getOrNull() ?: empty(song, song.durationMs / 1000.0)
        results[song.key] = analysis
        store.save(song.key, analysis)
        Log.i(TAG, "${song.title}: ${"%.1f".format(analysis.bpm)} BPM ${analysis.key} " +
            "confidence ${"%.2f".format(analysis.beatConfidence)} in ${System.currentTimeMillis() - started} ms")
        _busyWith.value = null
        _version.value++
    }

    // ---- The passes ----------------------------------------------------------

    private fun analyze(song: Song, urgent: Boolean, stale: () -> Boolean): TrackAnalysis? {
        val uri = song.uri
        var duration = song.durationMs / 1000.0
        if (duration <= 0) duration = open(uri)?.use(AudioDecoder::containerDurationSeconds) ?: 0.0
        if (duration <= 0) return null

        // Pass 1: the whole track through BitChord's DSP: structure, key, energy, cue points.
        val features = structure(uri, duration) ?: return null

        // Pass 2: the beat and vocal models over the opening and the ending, which is all a mix reads.
        val span = if (VocalSpectrogram.available) {
            (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate
        } else {
            BeatTracker.WINDOW_SECONDS
        }
        val headEnd = minOf(duration, HEAD_WINDOWS * span - (HEAD_WINDOWS - 1) * OVERLAP)
        val tailStart = max(0.0, duration - (TAIL_WINDOWS * span - (TAIL_WINDOWS - 1) * OVERLAP))
        val spans = windows(headEnd, tailStart, duration, span)
        // A slow phone may not get through the whole song before it ends. The ending of the one playing is
        // what the mix leaves from, so that is measured first and used as soon as it is known.
        val leaving = urgent && song.key == playing && tailStart > headEnd
        val (tails, heads) = spans.partition { leaving && it.first >= tailStart }
        val regions = ArrayList<Region>()
        (tails + heads).forEachIndexed { index, (from, to) ->
            if (stale()) throw Abandoned()
            if (urgent) nextOpening()
            region(uri, from, to, features)?.let(regions::add)
            if (leaving && index == tails.lastIndex) {
                openings[song.key] = assemble(song, duration, features, regions, headEnd, tailStart)
                Log.i(TAG, "Ending of ${song.title} is measured")
                _version.value++
            }
        }
        return assemble(song, duration, features, regions, headEnd, tailStart)
    }

    private fun assemble(song: Song, duration: Double, features: TrackFeatures.Features, measured: List<Region>, headEnd: Double, tailStart: Double): TrackAnalysis {
        val regions = measured.sortedBy { it.start }
        val all = seam(regions)
        val head = side(all, 0.0, headEnd)
        val tail = side(all, tailStart, duration)
        val leading = tail ?: head

        return TrackAnalysis(
            status = TrackAnalysis.STATUS_READY,
            trackId = song.key,
            duration = duration,
            contentEndTime = features.contentEndTime.takeIf { it > 0 } ?: duration,
            bpm = leading?.bpm ?: features.bpm,
            beatInterval = leading?.let { 60 / it.bpm } ?: features.beatInterval,
            beatConfidence = leading?.confidence ?: features.beatConfidence,
            downbeats = (head?.downbeats.orEmpty() + tail?.downbeats.orEmpty()).distinct()
                .ifEmpty { features.downbeats }.sorted(),
            firstBeat = head?.beats?.first() ?: features.firstBeat,
            phraseBoundaries = features.phraseBoundaries,
            key = features.key,
            keyConfidence = features.keyConfidence,
            audibleStartTime = features.audibleStartTime,
            pickupTime = features.pickupTime,
            introEndTime = features.introEndTime,
            outroStartTime = features.outroStartTime,
            mixInTime = features.mixInTime,
            mixOutTime = features.mixOutTime,
            mixInCandidates = features.mixInCandidates,
            mixOutCandidates = features.mixOutCandidates,
            energyCurve = features.energyCurve,
            lowEnergyCurve = features.lowEnergyCurve,
            vocalActivityMask = mergeMasks(features.energyCurve.size, regions.mapNotNull { it.mask })
                ?: features.vocalActivityMask.map(::heuristicVocalOnModelScale),
            vocalProbability = features.vocalProbability,
            headBeats = head,
            tailBeats = tail,
            vocalWindows = regions.mapNotNull { it.vocals },
            levelWindows = regions.mapNotNull { it.level },
        )
    }

    private fun open(uri: Uri) = LocalAudioSource.open(context.contentResolver, uri)

    /** In its own frame so the full-track buffer is collectible before the models allocate. */
    private fun structure(uri: Uri, duration: Double): TrackFeatures.Features? {
        val (pcm, _) = open(uri)?.use { AudioDecoder.decodeRegion(it, 0.0, duration) } ?: return null
        // A decode that stops early reads as a song that fades out minutes too soon.
        if (pcm.samples.size / pcm.sampleRate < duration * 0.95) return null
        val rate = TrackFeatures.sampleRate
        val samples = if (abs(pcm.sampleRate - rate) > 1.0) {
            TrackFeatures.resample(pcm.samples, pcm.sampleRate, rate) ?: return null
        } else pcm.samples
        return TrackFeatures.analyze(samples, duration)
    }

    private class Region(
        val start: Double,
        val seconds: Double,
        val grid: BeatTracker.Grid?,
        val mask: DoubleArray?,
        val vocals: CurveWindow?,
        val level: CurveWindow?,
    )

    private fun region(uri: Uri, from: Double, to: Double, features: TrackFeatures.Features): Region? {
        val (stereo, start) = open(uri)?.use { AudioDecoder.decodeRegionStereo(it, from, to) } ?: return null
        if (stereo.left.size < stereo.sampleRate) return null
        val forModel = modelInput(stereo)
        val voice = vocalValues(stereo)
        return Region(
            start = start,
            seconds = stereo.left.size / stereo.sampleRate,
            grid = forModel?.let { beats.track(it, offsetSeconds = start) },
            mask = voice?.let { maskOver(it, features, start) },
            vocals = voice?.let { CurveWindow(start, VocalSpectrogram.frameRate, it) },
            level = levelCurve(stereo, start),
        )
    }

    private fun modelInput(stereo: AudioDecoder.StereoPcm): FloatArray? {
        val mono = FloatArray(stereo.left.size) { (stereo.left[it] + stereo.right[it]) * 0.5f }
        return if (abs(stereo.sampleRate - MelSpectrogram.sampleRate) > 1.0) {
            MelSpectrogram.resample(mono, stereo.sampleRate, MelSpectrogram.sampleRate)
        } else mono
    }

    private fun vocalValues(stereo: AudioDecoder.StereoPcm): FloatArray? {
        if (!VocalSpectrogram.available) return null
        val seconds = (VocalTracker.FIXED_FRAMES - 2) * VocalSpectrogram.hop / VocalSpectrogram.sampleRate
        val limit = (seconds * stereo.sampleRate).toInt().coerceAtMost(stereo.left.size)
        if (limit <= 0) return null
        return vocals.track(stereo.left.copyOf(limit), stereo.right.copyOf(limit), stereo.sampleRate)
    }

    private fun maskOver(values: FloatArray, features: TrackFeatures.Features, start: Double): DoubleArray? {
        val curve = features.energyCurve
        if (curve.isEmpty()) return null
        return DoubleArray(curve.size) { index ->
            val frame = ((curve[index].time - start) * VocalSpectrogram.frameRate).toInt()
            if (curve[index].time >= start && frame in values.indices) values[frame].toDouble() else NEUTRAL_VOCAL
        }
    }

    private fun mergeMasks(size: Int, masks: List<DoubleArray>): List<Double>? {
        if (size <= 0 || masks.isEmpty()) return null
        return List(size) { i -> masks.lastOrNull { it[i] != NEUTRAL_VOCAL }?.get(i) ?: NEUTRAL_VOCAL }
    }

    private fun levelCurve(stereo: AudioDecoder.StereoPcm, start: Double): CurveWindow? {
        val frame = (stereo.sampleRate / LEVEL_FRAME_RATE).toInt()
        val count = if (frame > 0) stereo.left.size / frame else 0
        if (count <= 0) return null
        val values = FloatArray(count) { index ->
            var sum = 0.0
            var n = 0
            for (sample in index * frame until (index + 1) * frame step 4) {
                val mixed = (stereo.left[sample] + stereo.right[sample]) * 0.5f
                sum += mixed * mixed
                n++
            }
            levelFromRms(sqrt(sum / n)).toFloat()
        }
        return CurveWindow(start, LEVEL_FRAME_RATE, values)
    }

    /** As few windows as cover the head and tail with an overlap, so a beat on a seam is seen twice. */
    private fun windows(headEnd: Double, tailStart: Double, duration: Double, span: Double): List<Pair<Double, Double>> {
        val spans = if (tailStart <= headEnd) listOf(0.0 to duration) else listOf(0.0 to headEnd, tailStart to duration)
        return spans.flatMap { (from, to) ->
            val length = to - from
            when {
                length < 1.0 -> emptyList()
                length <= span -> listOf(from to to)
                else -> {
                    val count = ceil((length - OVERLAP) / (span - OVERLAP) - 1e-6).toInt()
                    val stride = (length - span) / (count - 1)
                    List(count) { i -> (from + i * stride).let { it to minOf(to, it + span) } }
                }
            }
        }
    }

    private class Beats(val beats: List<Double>, val downbeats: List<Double>, val confidence: Double)

    /** One beat list: at each overlap, the earlier window's beats before its midpoint, the later's after. */
    private fun seam(regions: List<Region>): Beats {
        val graded = regions.filter { it.grid != null }.sortedBy { it.start }
        val beats = ArrayList<Double>()
        val downbeats = ArrayList<Double>()
        var weighted = 0.0
        graded.forEachIndexed { index, region ->
            val grid = region.grid!!
            val from = graded.getOrNull(index - 1)?.let { (it.start + it.seconds + region.start) / 2 }
                ?.takeIf { it > region.start } ?: Double.NEGATIVE_INFINITY
            val until = graded.getOrNull(index + 1)?.let { (region.start + region.seconds + it.start) / 2 }
                ?.takeIf { it < region.start + region.seconds } ?: Double.POSITIVE_INFINITY
            val kept = grid.beats.filter { it >= from && it < until }
            beats += kept
            downbeats += grid.downbeats.filter { it >= from && it < until }
            weighted += grid.beatConfidence * kept.size
        }
        return Beats(beats.sorted(), downbeats.sorted(), if (beats.isEmpty()) 0.0 else weighted / beats.size)
    }

    private fun side(all: Beats, from: Double, to: Double): BeatSide? {
        val inside = all.beats.filter { it in from..to }
        val bpm = BeatTracker.tempoFromBeats(inside)
        if (bpm <= 0) return null
        return BeatSide(inside, all.downbeats.filter { it in from..to }, bpm, all.confidence)
    }

    /** Recorded as ready but empty, so a file that cannot be decoded is not tried forever. */
    private fun empty(song: Song, duration: Double) =
        TrackAnalysis(status = TrackAnalysis.STATUS_READY, trackId = song.key, duration = duration)

    /** ONNX Runtime wants a real file, so each model is unpacked once. */
    @Synchronized
    private fun modelPath(asset: String): String {
        val file = File(context.noBackupFilesDir, asset)
        if (!file.exists()) {
            val part = File(file.path + ".part")
            context.assets.open(asset).use { input -> part.outputStream().use(input::copyTo) }
            part.renameTo(file)
        }
        return file.path
    }

    private companion object {
        const val TAG = "HaloAnalyzer"
        const val HEAD_WINDOWS = 2
        const val TAIL_WINDOWS = 3
        const val OVERLAP = 1.0
        /** Below the policy's vocal threshold on purpose: "not measured" never counts as singing. */
        const val NEUTRAL_VOCAL = 0.2
    }
}
