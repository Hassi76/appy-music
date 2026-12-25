/* Beat phase measurement, after BitChord's CrossfadeController (GPL-3.0-or-later). */
package com.halo.music.automix

import com.music.bitchord.playback.smart.TrackAnalysis
import kotlin.math.abs
import kotlin.math.roundToInt

object BeatPhase {
    /** Seconds since the last beat, and that beat's length; null without a grid. */
    fun at(analysis: TrackAnalysis, position: Double): Pair<Double, Double>? {
        if (analysis.bpm <= 0) return null
        val nominal = 60 / analysis.bpm
        val bars = analysis.downbeats
        val next = bars.binarySearch(position).let { if (it >= 0) it + 1 else -it - 1 }
        var beat = nominal
        val origin = if (next in 1 until bars.size) {
            val bar = bars[next] - bars[next - 1]
            val count = (bar / nominal).roundToInt()
            if (count in 1..8) beat = bar / count
            bars[next - 1]
        } else if (next >= 1) bars[next - 1] else analysis.firstBeat
        return (((position - origin) % beat) + beat) % beat to beat
    }

    /**
     * How far the incoming deck runs ahead (positive) or behind, in its own seconds.
     *
     * [linear] is the error against the planned position. With two beat grids the
     * nearest beat refines it, unless that beat belongs to a different count than planned.
     */
    fun error(
        outgoing: TrackAnalysis, outPosition: Double,
        incoming: TrackAnalysis, inPosition: Double,
        ratio: Double, linear: Double,
    ): Double {
        val (outSince, outBeat) = at(outgoing, outPosition) ?: return linear
        val (inSince, inBeat) = at(incoming, inPosition) ?: return linear
        val period = minOf(outBeat, inBeat / ratio)
        var diff = (inSince / ratio - outSince) % period
        if (diff > period / 2) diff -= period else if (diff < -period / 2) diff += period
        diff *= ratio
        return if (abs(linear - diff) < period * ratio / 2) diff else linear
    }
}
