package com.halo.music

import com.halo.music.library.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PerformanceTest {
    @Test fun oneBadStretchIsNotEnough() { val e = Easing(0); assertFalse(e.stretch(90, 60)); assertFalse(e.stretch(90, 2)); assertFalse(e.stretch(90, 60)); assertEquals(0, e.level) }
    @Test fun stepsDownWhileFramesAreLateAndStopsAtTheLast() { val e = Easing(0); repeat(20) { e.stretch(90, 60) }; assertEquals(Easing.MOST, e.level) }
    @Test fun doesNotGoBackToALevelThatWasTooMuch() { val e = Easing(1); e.stretch(90, 60); e.stretch(90, 60); assertEquals(2, e.level); repeat(60) { e.stretch(90, 0) }; assertEquals(2, e.level) }
    @Test fun aCautiousGuessWorksItsWayBackUp() { val e = Easing(2); repeat(12) { e.stretch(90, 0) }; assertEquals(1, e.level); repeat(12) { e.stretch(90, 0) }; assertEquals(0, e.level) }
    @Test fun easingNeverAddsAnEffectOrTouchesOtherChoices() {
        val off = Settings().withEffects(false).copy(automix = false, wifiQuality = 3)
        (0..3).forEach { l -> assertEquals(off.copy(glassMode = off.eased(l).glassMode), off.eased(l)); assertEquals(2, off.eased(l).glassMode) }
        val full = Settings(); assertEquals(full, full.eased(0))
        // The glass is the last to go, and only as far as the quicker shader.
        assertEquals(listOf(0, 0, 3), (1..3).map { full.eased(it).glassMode })
        assertTrue(full.eased(1).movingBackdrop); assertFalse(full.eased(2).movingBackdrop)
    }
    @Test fun theOriginalGlassStaysWhenAskedFor() {
        val kept = Settings(keepGlass = true)
        (0..3).forEach { assertEquals(0, kept.eased(it).glassMode) }
        assertFalse(kept.eased(3).beatPulse)
        assertEquals(2, kept.copy(glassMode = 2).eased(1).glassMode)
    }
}
