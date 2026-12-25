package com.halo.music.online

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamRateTest {
    private fun pick(ceiling: Int, vararg rates: Int) = YouTubeMusic.withinRate(rates.toList(), ceiling) { it }

    @Test fun highTakesTheBestThatFits() = assertEquals(160, pick(170, 48, 70, 128, 160, 256))
    @Test fun lowStaysUnderItsCeiling() = assertEquals(70, pick(80, 48, 70, 128, 160))
    @Test fun nothingLightEnoughFallsBackToTheLightest() = assertEquals(128, pick(80, 160, 128))
    @Test fun eachLevelTakesItsOwnStream() =
        assertEquals(listOf(70, 128, 160), listOf(0, 2, 1).map { pick(YouTubeMusic.ceiling(it), 48, 50, 70, 128, 160) })
    @Test fun aDownloadIsFetchedAgainOnlyWhenTheStreamedCopyIsWorse() {
        assertEquals(listOf(true, false, false), listOf(0, 2, 1).map { YouTubeMusic.enough(70, it) })
        assertEquals(listOf(true, true, true), listOf(0, 2, 1).map { YouTubeMusic.enough(160, it) })
    }
    @Test fun noStreams() = assertNull(pick(80))
}
