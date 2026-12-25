package com.halo.music.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EffectsTest {
    @Test fun nothingIsSwitchedOffToStartWith() = assertTrue(Settings().allEffects)

    @Test fun theMasterSwitchGoesBothWays() {
        assertFalse(Settings().withEffects(false).allEffects)
        assertEquals(2, Settings().withEffects(false).glassMode)
        assertEquals(Settings(), Settings().withEffects(false).withEffects(true))
    }

    @Test fun glassBringsItsBarBack() {
        assertEquals(0 to 0, Settings(glassMode = 2, dock = 1).withGlass(true).let { it.glassMode to it.dock })
        assertEquals(2 to 1, Settings(dock = 1).withGlass(false).let { it.glassMode to it.dock })
        assertEquals(2, Settings(dock = 2).withGlass(true).dock)
    }

    @Test fun oldPerformanceModeBecomesItsSwitches() {
        val now = Settings(performance = true, glassMode = 2, dock = 1).untangled()
        assertFalse(now.performance || now.movingBackdrop || now.lyricMotion || now.beatPulse)
        assertEquals(2 to 1, now.glassMode to now.dock)
        assertEquals(Settings(), Settings().untangled())
    }
}
