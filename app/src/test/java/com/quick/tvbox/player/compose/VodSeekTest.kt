package com.quick.tvbox.player.compose

import org.junit.Assert.assertEquals
import org.junit.Test

class VodSeekTest {
    @Test fun shortPressUsesSecondsAndClampsBothEdges() {
        assertEquals(5_000L, SeekDirection.BACK.step(20_000, 15, 28_000))
        assertEquals(25_000L, SeekDirection.FORWARD.step(20_000, 5, 28_000))
        assertEquals(0L, SeekDirection.BACK.step(20_000, 60, 28_000))
        assertEquals(28_000L, SeekDirection.FORWARD.step(20_000, 60, 28_000))
    }

    @Test fun rewindUsesElapsedTimeDespiteDelayedFrames() {
        val scan = SeekClock(SeekDirection.BACK, 90_000, 40_000, 3, 100)
        assertEquals(39_820L, scan.advance(160))
        assertEquals(34_000L, scan.advance(2100))
        assertEquals(34_000L, scan.advance(2100))
    }

    @Test fun adjustingSpeedDoesNotRecalculatePreviousMovement() {
        val scan = SeekClock(SeekDirection.FORWARD, 90_000, 10_000, 2, 0)
        assertEquals(12_000L, scan.advance(1000, 8))
        assertEquals(16_000L, scan.advance(1500, 3))
        assertEquals(19_000L, scan.advance(2500))
    }

    @Test fun previewDoesNotCrossBeginningOrTriggerNextEpisode() {
        val back = SeekClock(SeekDirection.BACK, 5000, 4000, 4, 0)
        val forward = SeekClock(SeekDirection.FORWARD, 5000, 4000, 4, 0)
        assertEquals(0L, back.advance(5000))
        assertEquals(4999L, forward.advance(5000))
    }
}
