/*
 * The peak picking and grading of BitChord's BeatTracker, which is ported from Orchard
 * (https://github.com/SFG5453/Orchard). Copyright (C) 2026 SFG545, Kushagra Singh.
 * AGPL-3.0-or-later, combined here with GPL-3.0 code under section 13 of both licences.
 * Keep in step with android/.../playback/smart/BeatTracker.kt.
 */
package com.appy.engine

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class Grid(val beats: List<Double>, val downbeats: List<Double>, val confidence: Double)

internal object Beats {
    private const val PEAK_WINDOW = 7
    private const val MIN_BEATS = 8

    fun grid(beatLogits: FloatArray, downbeatLogits: FloatArray, fps: Double, offset: Double): Grid? {
        val frames = pickPeaks(beatLogits)
        val beats = frames.map { it / fps + offset }
        if (tempo(beats) <= 0) return null
        // Every downbeat is a beat, so each is snapped onto the nearest one.
        val downbeats = pickPeaks(downbeatLogits).map { it / fps + offset }
            .map { time -> beats.minByOrNull { abs(it - time) } ?: beats.first() }.distinct().sorted()
        return Grid(beats, downbeats, confidence(beats, frames.map { beatLogits.getOrElse(it.roundToInt()) { 0f }.toDouble() }))
    }

    private fun median(values: List<Double>) = if (values.isEmpty()) 0.0 else values.sorted()[values.size / 2]

    private fun pickPeaks(logits: FloatArray): List<Double> {
        val half = PEAK_WINDOW / 2
        val peaks = logits.indices.filter { i ->
            logits[i] > 0f && (-half..half).none { i + it in logits.indices && logits[i + it] > logits[i] }
        }
        val deduped = ArrayList<Int>()
        var index = 0
        while (index < peaks.size) {
            var mean = peaks[index].toDouble()
            var count = 1
            while (index + 1 < peaks.size && peaks[index + 1] - mean <= 1) {
                index += 1
                count += 1
                mean += (peaks[index] - mean) / count
            }
            deduped += mean.roundToInt()
            index += 1
        }
        // A parabola through each peak finds where it really sits between two 20 ms frames.
        return deduped.map { frame ->
            if (frame <= 0 || frame + 1 >= logits.size) return@map frame.toDouble()
            val left = logits[frame - 1].toDouble()
            val centre = logits[frame].toDouble()
            val right = logits[frame + 1].toDouble()
            val denominator = left - 2 * centre + right
            if (abs(denominator) <= 1e-9) frame.toDouble()
            else frame + (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5)
        }
    }

    fun tempo(beats: List<Double>): Double {
        if (beats.size < MIN_BEATS) return 0.0
        val gaps = beats.zipWithNext { left, right -> right - left }
        val rough = median(gaps)
        if (rough <= 0) return 0.0
        val kept = gaps.filter { abs(it - rough) <= rough * 0.2 }
        val interval = median(if (kept.size >= 4) kept else gaps)
        if (interval <= 0) return 0.0
        return (60 / interval).takeIf { it in 40.0..220.0 } ?: 0.0
    }

    private fun confidence(beats: List<Double>, peakLogits: List<Double>): Double {
        val gaps = beats.zipWithNext { left, right -> right - left }
        val interval = median(gaps)
        if (interval <= 0) return 0.0
        val regular = gaps.count { abs(it - interval) <= interval * 0.1 }.toDouble() / gaps.size
        val strength = 1 / (1 + exp(-(median(peakLogits) - 0.5)))
        return max(0.0, min(0.95, 0.35 + 0.4 * regular + 0.25 * strength))
    }
}
