package com.quick.tvbox.player.compose

import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeOrderTest {
    @Test fun selectingFromStripOrGridAlwaysReturnsOriginalIndex() {
        for (size in listOf(0, 1, 19, 20, 21, 40, 43, 201)) {
            for (reverse in listOf(false, true)) {
                val order = EpisodeOrder(size, reverse)
                val grid = (0 until order.groups).flatMap { order.indices(order.groupAt(it)) }
                val expected = (0 until size).toList().let { if (reverse) it.reversed() else it }
                assertEquals(expected, grid)
                assertEquals(expected, (0 until size).map(order::positionOf))
            }
        }
    }

    @Test fun reverseOrderLocatesPlayingEpisodeAcrossGroups() {
        val order = EpisodeOrder(43, true)
        assertEquals(2, order.groupFor(-1))
        assertEquals(listOf(42, 41, 40), order.indices(order.groupFor(41)))
        assertEquals(1, order.groupFor(20))
        assertEquals(0, order.groupFor(19))
        assertEquals(23, order.positionOf(19))
    }

    @Test fun switchingToShorterLineNeverUsesStaleIndex() {
        assertEquals(0, EpisodeOrder(3, true).groupFor(37))
        assertEquals(0, EpisodeOrder(3, false).groupFor(37))
        assertEquals(0, EpisodeOrder(0, true).groupFor(-1))
    }
}
