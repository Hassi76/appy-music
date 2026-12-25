/*
 * The filter rides and fader curves are BitChord's Advanced Automix
 * (CrossfadeController, https://github.com/kushagrasinghx/BitChord, GPL-3.0-or-later),
 * restated as a pure function of the blend's progress.
 */
package com.halo.music.automix

import com.music.bitchord.playback.TransitionFilter
import com.music.bitchord.playback.smart.FilterTransitionVariant
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin

/** Where one deck's filter pair sits. */
data class Cutoffs(val lowPass: Float, val highPass: Float) {
    companion object { val OPEN = Cutoffs(TransitionFilter.OPEN_HZ, TransitionFilter.OFF_HZ) }
}

data class MixLevels(val incoming: Float, val outgoing: Float)
data class MixFilters(val incoming: Cutoffs, val outgoing: Cutoffs)

/** One planned transition, resolved into curves the player reads every tick. */
class MixRender(plan: TransitionPlan) {
    private val style = plan.transitionStyle
    private val variant = plan.filterVariant
    private val bassSwap = plan.bassSwap
    private val sweep = plan.filterSweep.coerceIn(0.0, 1.0)
    private val clash = plan.vocalOverlap.coerceIn(0.0, 1.0)

    /** The overlap in outgoing beats, or 0 when that grid is not trusted. */
    private val beats = (if (plan.beatSeconds > 0) plan.fadeSeconds / plan.beatSeconds else 0.0).takeIf { it >= 2 } ?: 0.0

    private fun onBeat(f: Double) =
        if (beats > 0) (round(f * beats) / beats).coerceIn(1 / beats, 1 - 1 / beats) else f
    private fun onBar(f: Double) =
        if (beats >= 8) (round(f * beats / 4) * 4 / beats).coerceIn(4 / beats, 1 - 4 / beats) else onBeat(f)

    private val swapAt = onBeat(plan.bassSwapFraction.coerceIn(0.05, 0.95))
    private val swapWidth = if (beats > 0) 0.5 / beats else 0.2
    private val swapFrom = if (beats > 0) swapAt - swapWidth else swapAt - 0.1
    private val entryOpenBy = onBar(when (variant) {
        FilterTransitionVariant.SWEEP -> 0.6
        FilterTransitionVariant.BASS_HANDOFF -> 0.38
        FilterTransitionVariant.ECHO_RIDE -> 0.52
    })
    private val vocalEntryOpenBy = onBar(entryOpenBy + (0.78 - entryOpenBy) * clash)
    private val blendEntryOpenBy = onBar(0.45 + 0.25 * clash)
    private val blendExitFrom = onBar(0.3 - 0.18 * clash)
    private val filterSwapAt = onBar(when (variant) {
        FilterTransitionVariant.SWEEP -> 0.5
        FilterTransitionVariant.BASS_HANDOFF -> 0.43
        FilterTransitionVariant.ECHO_RIDE -> 0.58
    })
    private val fallFrom = max(0.0, min(min(swapAt, 0.5), if (beats > 0) 1 - 4 / beats else 0.5))

    /** Where the app moves on to the new song: when it actually takes over. */
    val handoffAt: Float = when {
        style == TransitionStyle.DJ_BLEND && bassSwap -> swapAt
        style == TransitionStyle.DJ_FILTER && variant == FilterTransitionVariant.BASS_HANDOFF -> filterSwapAt
        else -> 0.5
    }.toFloat()

    fun levels(progress: Float): MixLevels {
        val p = progress.toDouble().coerceIn(0.0, 1.0)
        val hold = 1 - clash
        val rise = when (style) {
            TransitionStyle.DJ_BLEND -> if (bassSwap) lerp(rise(p), rise(p / swapAt), hold) else rise(p)
            TransitionStyle.DJ_FILTER -> rise(p.pow(0.8))
            else -> rise(p)
        }
        val fall = when (style) {
            TransitionStyle.DJ_BLEND -> if (bassSwap) {
                lerp(fall(p), if (p <= fallFrom) 1.0 else fall((p - fallFrom) / (1 - fallFrom)), hold)
            } else fall(p)
            TransitionStyle.DJ_FILTER -> fall(p.pow(1.6))
            else -> fall(p)
        }
        val into = lerp(rise, rise(p.pow(1.65)), clash)
        val out = lerp(fall, fall(p.pow(0.65)), clash)
        // Two faders at full would sum past full scale; trim both by the same amount.
        val trim = 1 / max(1.0, into + out)
        return MixLevels((into * trim).toFloat(), (out * trim).toFloat())
    }

    fun filters(progress: Float): MixFilters {
        val p = progress.toDouble().coerceIn(0.0, 1.0)
        return when (style) {
            TransitionStyle.GAPLESS -> MixFilters(Cutoffs.OPEN, Cutoffs.OPEN)
            TransitionStyle.EQUAL_POWER -> vocalSeparation(p)
            TransitionStyle.DJ_BLEND -> if (bassSwap) bassSwap(p) else vocalSeparation(p)
            TransitionStyle.DJ_FILTER ->
                if (variant == FilterTransitionVariant.BASS_HANDOFF) bassHandoff(p) else filterSweep(p)
        }
    }

    /** Two voices colliding are nudged into separate bands; anything else stays open. */
    private fun vocalSeparation(p: Double): MixFilters {
        if (clash <= 0) return MixFilters(Cutoffs.OPEN, Cutoffs.OPEN)
        val floor = glide(OPEN, 1_600.0, clash)
        return MixFilters(
            incoming = cut(OPEN, entry(p, clash, 700.0, 0.6)),
            outgoing = cut(glide(OPEN, floor, p.pow(0.75)), OFF),
        )
    }

    /** Beat-matched blend: exactly one kick at a time, changing hands on a beat. */
    private fun bassSwap(p: Double): MixFilters {
        val handover = ((p - swapFrom) / swapWidth).coerceIn(0.0, 1.0)
        val exit = ((p - blendExitFrom) / (1 - blendExitFrom)).coerceIn(0.0, 1.0)
        return MixFilters(
            incoming = cut(OPEN, max(bass(1 - handover), entry(p, 1.0, glide(520.0, 950.0, clash), blendEntryOpenBy))),
            outgoing = cut(glide(OPEN, glide(2_200.0, 1_100.0, clash), exit), bass(handover)),
        )
    }

    /** Tempi that cannot meet: the old song darkens while the new one opens up from the top. */
    private fun filterSweep(p: Double): MixFilters {
        if (sweep <= 0) return MixFilters(Cutoffs.OPEN, Cutoffs.OPEN)
        val cutoff = glide(glide(OPEN, 7_000.0, sweep), glide(OPEN, 300.0, sweep), p.pow(0.75))
        val handover = ((p - (filterSwapAt - swapWidth)) / swapWidth).coerceIn(0.0, 1.0)
        val entry = entry(p, sweep, glide(1_200.0, 2_400.0, clash), vocalEntryOpenBy)
        return MixFilters(cut(OPEN, max(entry, bass(1 - handover))), cut(cutoff, bass(handover)))
    }

    private fun bassHandoff(p: Double): MixFilters {
        val handover = ((p - (filterSwapAt - swapWidth)) / swapWidth).coerceIn(0.0, 1.0)
        val exit = ((p - filterSwapAt) / (1 - filterSwapAt)).coerceIn(0.0, 1.0)
        val tone = min(glide(OPEN, 1_600.0, exit.pow(0.8)), glide(OPEN, 1_600.0, clash * p.pow(0.55)))
        val entry = entry(p, 1.0, glide(900.0, 2_400.0, clash), vocalEntryOpenBy)
        return MixFilters(cut(OPEN, max(entry, bass(1 - handover))), cut(tone, bass(handover)))
    }

    private fun entry(p: Double, amount: Double, top: Double, openBy: Double) =
        glide(OFF, top, amount * (1 - p / openBy).coerceIn(0.0, 1.0).pow(0.35))

    private fun bass(amount: Double) = glide(OFF, 200.0, amount)
    private fun cut(low: Double, high: Double) = Cutoffs(low.toFloat(), high.toFloat())

    companion object {
        private val OPEN = TransitionFilter.OPEN_HZ.toDouble()
        private val OFF = TransitionFilter.OFF_HZ.toDouble()
        private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
        /** Geometric, because pitch is logarithmic. */
        private fun glide(from: Double, to: Double, t: Double) = from * (to / from).pow(t.coerceIn(0.0, 1.0))
        private fun rise(p: Double) = sin(p.coerceIn(0.0, 1.0) * PI / 2)
        private fun fall(p: Double) = cos(p.coerceIn(0.0, 1.0) * PI / 2)
    }
}
