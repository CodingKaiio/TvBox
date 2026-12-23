package com.quick.tvbox.util.live

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvLiveInfoTest {
    @Test fun confirmRevealsInfoThenOpensTheGuideOnlyWhileDetailsAreVisible() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            assertEquals(LiveInfoAction.SHOW_INFO, liveInfoAction(key, enteringNumber = false, detailsVisible = false))
            assertEquals(LiveInfoAction.OPEN_CHANNELS, liveInfoAction(key, enteringNumber = false, detailsVisible = true))
        }
    }

    @Test fun infoAlwaysShowsOrRefreshesInsteadOfOpeningTheGuide() {
        for (visible in listOf(false, true)) {
            assertEquals(LiveInfoAction.SHOW_INFO, liveInfoAction(KeyEvent.KEYCODE_INFO, false, visible))
            assertNull(liveInfoAction(KeyEvent.KEYCODE_DPAD_UP, false, visible))
            assertNull(liveInfoAction(KeyEvent.KEYCODE_MENU, false, visible))
        }
    }

    @Test fun numberEntryTakesPrecedenceOverBothInfoAndGuide() {
        for (visible in listOf(false, true)) {
            assertEquals(LiveInfoAction.CONFIRM_NUMBER, liveInfoAction(KeyEvent.KEYCODE_DPAD_CENTER, true, visible))
            assertNull(liveInfoAction(KeyEvent.KEYCODE_INFO, true, visible))
        }
    }
}
