/*
 * What the iPhone app asks of the shared Automix engine. The assembly of an analysis follows
 * SongAnalyzer.kt in the Android app, adapted from BitChord (GPL-3.0-or-later) and Orchard (AGPL-3.0-or-later).
 */
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.appy.engine

import com.halo.music.automix.BeatPhase
import com.halo.music.automix.MixFilters
import com.halo.music.automix.MixLevels
import com.halo.music.automix.MixRender
import com.music.bitchord.playback.smart.*
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.get
import kotlinx.cinterop.reinterpret
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import platform.Foundation.NSData
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

private fun NSData?.floats(): FloatArray? {
    val count = ((this?.length ?: return null) / 4u).toInt()
    if (count == 0) return null
    val from = bytes!!.reinterpret<FloatVar>()
    return FloatArray(count) { from[it] }
}

class Span(val start: Double, val end: Double)

/** What the models found in one stretch of a song: raw float curves, as the phone measured them. */
class Region(
    val start: Double, val seconds: Double,
    beats: NSData?, downbeats: NSData?, private val beatRate: Double,
    vocals: NSData?, private val vocalRate: Double, level: NSData?,
) {
    internal val grid = beats.floats()?.let { b -> downbeats.floats()?.let { d -> Beats.grid(b, d, beatRate, start) } }
    internal val voice = vocals.floats()
    internal val vocalWindow = voice?.let { CurveWindow(start, vocalRate, it) }
    internal val levelWindow = level.floats()?.let { CurveWindow(start, LEVEL_FRAME_RATE, it) }

    internal fun mask(curve: List<EnergySample>): DoubleArray? {
        val values = voice ?: return null
        if (curve.isEmpty()) return null
        return DoubleArray(curve.size) { index ->
            val frame = ((curve[index].time - start) * vocalRate).toInt()
            if (curve[index].time >= start && frame in values.indices) values[frame].toDouble() else NEUTRAL_VOCAL
        }
    }
}

/** Below the policy's vocal threshold on purpose: "not measured" never counts as singing. */
private const val NEUTRAL_VOCAL = 0.2

/** One planned change of songs, with the curves the player reads while it happens. */
class Mix internal constructor(plan: TransitionPlan, private val from: TrackAnalysis, private val to: TrackAnalysis) {
    private val render = MixRender(plan)
    val style: String = plan.transitionStyle.name
    val reason: String = plan.reason
    val startTime = plan.transitionStart
    val endTime = plan.transitionEnd
    val cue = plan.incomingCueTime
    val inRate = plan.incomingPlaybackRate
    val outRate = plan.outgoingPlaybackRate
    val beatSeconds = plan.beatSeconds
    val clash = plan.vocalOverlap
    val handoffAt: Double = render.handoffAt.toDouble()
    val gapless = plan.transitionStyle == TransitionStyle.GAPLESS
    val beatMatched =
        (plan.transitionStyle == TransitionStyle.DJ_BLEND || plan.transitionStyle == TransitionStyle.DJ_FILTER) &&
            from.beatConfidence >= MIN_BEATMATCH_CONFIDENCE && to.beatConfidence >= MIN_BEATMATCH_CONFIDENCE &&
            stretchReachable(from.bpm, to.bpm) &&
            abs(inRate / outRate / incomingRateBetween(from.bpm, to.bpm) - 1) < 0.002

    fun levels(progress: Double): MixLevels = render.levels(progress.toFloat())
    fun filters(progress: Double): MixFilters = render.filters(progress.toFloat())

    /** Seconds the incoming song is ahead (positive) or behind, given where both are and where the blend began. */
    fun beatError(outAt: Double, inAt: Double, blendStart: Double, blendCue: Double): Double {
        val ratio = inRate / outRate
        return BeatPhase.error(from, outAt, to, inAt, ratio, inAt - (blendCue + (outAt - blendStart) * ratio))
    }
}

class SongInfo(val id: String, val title: String, val artist: String, val album: String, val seconds: Double) {
    internal val track get() = TransitionTrackInfo(id, (seconds * 1000).toLong(), title, artist, album, album)
}

class Automix {
    /** Windows of [span] seconds that cover the opening and the ending, which is all a mix reads. */
    fun spans(duration: Double, span: Double): List<Span> {
        val headEnd = headEnd(duration, span)
        val tailStart = tailStart(duration, span)
        val parts = if (tailStart <= headEnd) listOf(0.0 to duration) else listOf(0.0 to headEnd, tailStart to duration)
        return parts.flatMap { (from, to) ->
            val length = to - from
            when {
                length < 1.0 -> emptyList()
                length <= span -> listOf(Span(from, to))
                else -> {
                    val count = ceil((length - OVERLAP) / (span - OVERLAP) - 1e-6).toInt()
                    val stride = (length - span) / (count - 1)
                    List(count) { i -> (from + i * stride).let { Span(it, minOf(to, it + span)) } }
                }
            }
        }
    }

    private fun headEnd(duration: Double, span: Double) = minOf(duration, HEAD * span - (HEAD - 1) * OVERLAP)
    private fun tailStart(duration: Double, span: Double) = max(0.0, duration - (TAIL * span - (TAIL - 1) * OVERLAP))

    /** Nothing is known about this song yet. */
    fun unknown(id: String) = TrackAnalysis(trackId = id)

    /** Null when [features] cannot be read. */
    fun assemble(id: String, duration: Double, span: Double, features: String, regions: List<Region>): TrackAnalysis? = runCatching {
        val f = Json.parseToJsonElement(features) as JsonObject
        val curve = f.curve("energyCurve")
        val sorted = regions.sortedBy { it.start }
        val all = seam(sorted)
        val headEnd = headEnd(duration, span)
        val tailStart = tailStart(duration, span)
        val head = side(all, 0.0, headEnd)
        val tail = side(all, tailStart, duration)
        val leading = tail ?: head
        TrackAnalysis(
            status = TrackAnalysis.STATUS_READY, trackId = id, duration = duration,
            contentEndTime = f.number("contentEndTime").takeIf { it > 0 } ?: duration,
            bpm = leading?.bpm ?: f.number("bpm"),
            beatInterval = leading?.let { 60 / it.bpm } ?: f.number("beatInterval"),
            beatConfidence = leading?.confidence ?: f.number("beatConfidence"),
            downbeats = (head?.downbeats.orEmpty() + tail?.downbeats.orEmpty()).distinct().ifEmpty { f.doubles("downbeats") }.sorted(),
            firstBeat = head?.beats?.first() ?: f.number("firstBeat"),
            phraseBoundaries = f.doubles("phraseBoundaries"),
            key = f.text("key"), keyConfidence = f.number("keyConfidence"),
            audibleStartTime = f.number("audibleStartTime"), pickupTime = f.number("pickupTime"),
            introEndTime = f.number("introEndTime"), outroStartTime = f.number("outroStartTime"),
            mixInTime = f.number("mixInTime"), mixOutTime = f.number("mixOutTime"),
            mixInCandidates = f.cues("mixInCandidates"), mixOutCandidates = f.cues("mixOutCandidates"),
            energyCurve = curve, lowEnergyCurve = f.curve("lowEnergyCurve"),
            vocalActivityMask = merge(curve.size, sorted.mapNotNull { it.mask(curve) })
                ?: f.doubles("vocalActivityMask").map(::heuristicVocalOnModelScale),
            vocalProbability = f.number("vocalProbability"),
            headBeats = head, tailBeats = tail,
            vocalWindows = sorted.mapNotNull { it.vocalWindow }, levelWindows = sorted.mapNotNull { it.levelWindow },
        )
    }.getOrNull()

    fun plan(
        from: TrackAnalysis, to: TrackAnalysis, current: SongInfo, next: SongInfo,
        position: Double, crossfade: Double, smart: Boolean, inOrder: Boolean, phraseBars: Int,
    ): Mix? = runCatching {
        planTransition(
            analysis = from, nextAnalysis = to, currentTrack = current.track, nextTrack = next.track,
            currentTime = position, duration = current.seconds, fadeSeconds = crossfade,
            mode = if (smart) CrossfadeMode.SMART else CrossfadeMode.STANDARD,
            albumSequential = inOrder, advanced = smart, phraseBars = phraseBars,
        ).takeIf { !it.blocked && it.transitionEnd > it.transitionStart }?.let { Mix(it, from, to) }
    }.getOrNull()

    /** The song's average level where it was measured, as an RMS, or 0. */
    fun loudness(analysis: TrackAnalysis): Double {
        val rms = analysis.levelWindows.flatMap { it.values.asIterable() }.map { rmsFromLevel(it.toDouble()) }.filter { it > 0.01 }
        return if (rms.isEmpty()) 0.0 else sqrt(rms.sumOf { it * it } / rms.size)
    }

    private fun merge(size: Int, masks: List<DoubleArray>): List<Double>? {
        if (size <= 0 || masks.isEmpty()) return null
        return List(size) { i -> masks.lastOrNull { it[i] != NEUTRAL_VOCAL }?.get(i) ?: NEUTRAL_VOCAL }
    }

    /** One beat list: at each overlap, the earlier window's beats before its midpoint, the later's after. */
    private fun seam(regions: List<Region>): Grid {
        val graded = regions.filter { it.grid != null }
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
            weighted += grid.confidence * kept.size
        }
        return Grid(beats.sorted(), downbeats.sorted(), if (beats.isEmpty()) 0.0 else weighted / beats.size)
    }

    private fun side(all: Grid, from: Double, to: Double): BeatSide? {
        val inside = all.beats.filter { it in from..to }
        val bpm = Beats.tempo(inside)
        if (bpm <= 0) return null
        return BeatSide(inside, all.downbeats.filter { it in from..to }, bpm, all.confidence)
    }

    private fun JsonObject.primitive(name: String) = this[name] as? JsonPrimitive
    private fun JsonObject.number(name: String) = primitive(name)?.doubleOrNull?.takeIf { it.isFinite() } ?: 0.0
    private fun JsonObject.text(name: String) = primitive(name)?.contentOrNull.orEmpty()
    private fun JsonObject.list(name: String) = (this[name] as? JsonArray).orEmpty()
    private fun JsonObject.doubles(name: String) = list(name).mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
    private fun JsonObject.curve(name: String) = list(name).filterIsInstance<JsonObject>().mapNotNull { p ->
        val time = p.primitive("t")?.doubleOrNull ?: return@mapNotNull null
        EnergySample(time, p.primitive("e")?.doubleOrNull ?: return@mapNotNull null)
    }
    private fun JsonObject.cues(name: String) = list(name).filterIsInstance<JsonObject>().mapNotNull { p ->
        MixCandidate(p.primitive("t")?.doubleOrNull ?: return@mapNotNull null, p.number("s"), p.text("y"))
    }

    private companion object {
        const val HEAD = 2
        const val TAIL = 3
        const val OVERLAP = 1.0
    }
}
