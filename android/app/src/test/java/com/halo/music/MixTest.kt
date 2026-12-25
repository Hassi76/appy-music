package com.halo.music

import com.halo.music.automix.BeatPhase
import com.halo.music.automix.MixRender
import com.music.bitchord.playback.smart.FilterTransitionVariant
import com.music.bitchord.playback.smart.TrackAnalysis
import com.music.bitchord.playback.smart.TransitionPlan
import com.music.bitchord.playback.smart.TransitionStyle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MixTest {
    private val plans = buildList {
        for (style in TransitionStyle.entries) for (variant in FilterTransitionVariant.entries)
            for (clash in listOf(0.0, 0.5, 1.0)) for (beat in listOf(0.0, 0.5))
                add(TransitionPlan(fadeSeconds = 8.0, transitionStyle = style, filterVariant = variant, bassSwap = true,
                    filterSweep = 1.0, vocalOverlap = clash, beatSeconds = beat))
    }

    @Test fun `every mix starts on the old song and ends on the new one, without clipping`() = plans.forEach { plan ->
        val mix = MixRender(plan)
        assertEquals(0f, mix.levels(0f).incoming, 1e-4f)
        assertEquals(1f, mix.levels(0f).outgoing, 1e-4f)
        assertEquals(1f, mix.levels(1f).incoming, 1e-4f)
        assertEquals(0f, mix.levels(1f).outgoing, 1e-4f)
        for (i in 0..200) {
            val l = mix.levels(i / 200f)
            assertTrue(l.incoming + l.outgoing <= 1.0001f, "$plan at $i")
            assertTrue(l.incoming >= 0 && l.outgoing >= -1e-6f)
        }
    }

    @Test fun `the new song is whole by the end`() = plans.forEach { plan ->
        val f = MixRender(plan).filters(1f).incoming
        assertTrue(f.highPass < 21f && f.lowPass > 19_999f, "$plan $f")
    }

    @Test fun `only one kick at a time in a bass swap`() {
        val mix = MixRender(TransitionPlan(fadeSeconds = 8.0, transitionStyle = TransitionStyle.DJ_BLEND, bassSwap = true, beatSeconds = 0.5))
        for (i in 0..200) mix.filters(i / 200f).let { assertTrue(it.incoming.highPass > 60 || it.outgoing.highPass > 60) }
    }

    @Test fun `a late deck reads as behind, and the wrong beat is not chosen`() {
        fun grid(bpm: Double) = TrackAnalysis(status = "ready", bpm = bpm, downbeats = List(40) { it * 240 / bpm })
        val a = grid(120.0)
        // 40 ms behind on the same beat.
        assertTrue(abs(BeatPhase.error(a, 60.0, a, 9.96, 1.0, -0.04) + 0.04) < 1e-6)
        // The grid refines a plan that was 20 ms off it.
        assertTrue(abs(BeatPhase.error(a, 60.0, a, 10.02, 1.0, 0.0) - 0.02) < 1e-6)
        // A whole beat out: the plan wins, so the bars still line up.
        assertEquals(0.5, BeatPhase.error(a, 60.0, a, 10.5, 1.0, 0.5), 1e-6)
    }
}
