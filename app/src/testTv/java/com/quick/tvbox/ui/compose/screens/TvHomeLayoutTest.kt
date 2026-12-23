package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.ui.compose.navigation.AppRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvHomeLayoutTest {
    private val layouts = listOf(true, false).flatMap { search ->
        listOf(true, false).map { settings -> TvHomeLayout(search, settings) }
    }

    @Test fun liveAndVodAlwaysOccupyTheFirstRowWithoutDependingOnSubscription() {
        for (layout in layouts) {
            assertEquals(listOf(AppRoutes.LIVE, AppRoutes.TV_VOD), layout.portals.map { it.route })
            val routes = (layout.portals + layout.header + layout.shortcuts).map { it.route }
            assertEquals(TvHomeItem.entries.map { it.route }.toSet(), routes.toSet())
            assertEquals(routes.distinct(), routes)
        }
    }

    @Test fun everyShortcutHasADirectPathBackToPrimaryContent() {
        for (layout in layouts) {
            for (item in layout.shortcuts) {
                assertTrue(layout.above(item) in layout.portals)
                assertNull(layout.below(item))
            }
            for (item in layout.header) {
                assertTrue(layout.below(item) in layout.portals)
                assertNull(layout.above(item))
            }
            for (item in layout.portals) {
                val below = checkNotNull(layout.below(item))
                assertTrue(below in layout.shortcuts)
                assertEquals(item, layout.above(below))
                if (layout.header.isEmpty()) assertNull(layout.above(item))
                else assertTrue(layout.above(item) in layout.header)
            }
        }
    }

    @Test fun searchAndSettingsPlacementRespectTheirOwnPreferences() {
        assertEquals(listOf(TvHomeItem.SETTINGS), TvHomeLayout(false, true).header)
        assertEquals(listOf(TvHomeItem.SEARCH), TvHomeLayout(true, false).header)
        assertTrue(TvHomeLayout(false, false).header.isEmpty())
        assertEquals(listOf(TvHomeItem.SEARCH, TvHomeItem.SETTINGS), TvHomeLayout(true, true).header)
    }
}
