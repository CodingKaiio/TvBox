package com.quick.tvbox.util.live

import android.view.KeyEvent
import com.quick.tvbox.bean.LiveChannelGroup
import com.quick.tvbox.bean.LiveChannelItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNotSame
import org.junit.Test

class LiveChannelGuideTest {
    private fun group(vararg numbers: Int) = LiveChannelGroup().apply {
        liveChannels = numbers.mapTo(arrayListOf()) { number ->
            LiveChannelItem().apply {
                channelNum = number
                channelName = "台$number"
                channelUrls = arrayListOf("https://test.invalid/$number")
            }
        }
    }

    private val guide = LiveChannelGuide(listOf(group(1, 2), group(), group(3, 4), group(5)))

    @Test fun bothDirectionsCrossGroupsAndWrapWithoutOpeningTheMenu() {
        var station = guide.all.first()
        for (number in listOf(2, 3, 4, 5, 1)) {
            station = guide.step(station, 1, guide.all)!!
            assertEquals(number, station.number)
        }
        for (number in listOf(5, 4, 3, 2, 1)) {
            station = guide.step(station, -1, guide.all)!!
            assertEquals(number, station.number)
        }
    }

    @Test fun combinedListsRenumberCopiesAndKeepRealAlternateLinesWithoutRepeats() {
        val base = group(1, 2).apply { liveChannels.first().apply {
            channelName = "CCTV-5 体育"
            channelUrls = arrayListOf("web+https://tv.cctv.com/live/cctv5/")
        } }
        val subscribed = group(1, 2, 3).apply {
            liveChannels[0].channelName = "CCTV5HD"
            liveChannels[2].channelNum = 1
        }
        val mixed = LiveChannelGuide(listOf(base, subscribed, subscribed))
        assertEquals(listOf(1, 2, 3), mixed.all.map { it.number })
        assertEquals(listOf("https://test.invalid/1", "web+https://tv.cctv.com/live/cctv5/"), mixed.all[0].channel.channelUrls)
        assertEquals(1, subscribed.liveChannels[2].channelNum)
        assertEquals(1, base.liveChannels[0].sourceNum)
    }

    @Test fun sportsPlusAndOverseasEditionsAreNotMergedIntoOtherChannels() {
        val group = group(1, 2, 3, 4, 5, 6)
        listOf("CCTV-5 体育", "CCTV-5+ 体育赛事", "CCTV-4 中文国际（亚洲）", "CCTV-4 中文国际（欧洲）",
            "CCTV-4 中文国际（美洲）", "CCTV4").forEachIndexed { i, name -> group.liveChannels[i].channelName = name }
        val guide = LiveChannelGuide(listOf(group))
        assertEquals(5, guide.all.size)
        assertEquals(2, guide.byNumber("3")?.channel?.sourceNum)
    }

    @Test fun lockedGroupsAreSkippedButCanStillBeAddressedForUnlock() {
        val locked = group(1, 4).apply { groupPassword = "1234"; liveChannels[0].channelUrls = arrayListOf("https://test.invalid/private") }
        val guide = LiveChannelGuide(listOf(group(1, 2), locked, group(5)))
        val open = guide.all.filterNot { it.group == locked }
        assertEquals(5, guide.step(guide.byNumber("2"), 1, open)?.number)
        assertEquals(2, guide.step(guide.byNumber("5"), -1, open)?.number)
        assertSame(locked, guide.byNumber("004")?.group)
        assertEquals(1, guide.all.first().channel.sourceNum)
        assertNull(guide.step(null, 1, emptyList()))
    }

    @Test fun numberEntryTargetsExactStationAndRejectsUnknownNumbers() {
        val channels = LiveChannelGuide(listOf(group(1, 2), group(*(3..18).toList().toIntArray())))
        assertSame(channels.all[11], channels.byNumber("12"))
        assertEquals(18, channels.byNumber("0018")?.number)
        for (text in listOf("", "0", "19", "-1", "wrong", "99999999999")) assertNull(channels.byNumber(text))
    }

    @Test fun dedicatedChannelKeysFollowNumbersWhileArrowsRespectReversal() {
        for (reverse in listOf(true, false)) {
            assertEquals(1, liveChannelStep(KeyEvent.KEYCODE_CHANNEL_UP, reverse))
            assertEquals(-1, liveChannelStep(KeyEvent.KEYCODE_CHANNEL_DOWN, reverse))
            assertEquals(if (reverse) 1 else -1, liveChannelStep(KeyEvent.KEYCODE_DPAD_DOWN, reverse))
            assertEquals(if (reverse) -1 else 1, liveChannelStep(KeyEvent.KEYCODE_DPAD_UP, reverse))
            assertEquals(1, liveChannelStep(KeyEvent.KEYCODE_PAGE_UP, reverse))
            assertEquals(-1, liveChannelStep(KeyEvent.KEYCODE_PAGE_DOWN, reverse))
        }
        assertNull(liveChannelStep(KeyEvent.KEYCODE_DPAD_RIGHT, false))
    }

    @Test fun remoteAndNumpadUseTheSameDigits() {
        for (n in 0..9) {
            assertEquals(n.toString(), guide.numberKey(KeyEvent.KEYCODE_0 + n, null)?.display)
            assertEquals(n.toString(), guide.numberKey(KeyEvent.KEYCODE_NUMPAD_0 + n, null)?.display)
        }
        assertNull(guide.numberKey(KeyEvent.KEYCODE_ENTER, null))
        assertNull(guide.numberKey(KeyEvent.KEYCODE_DPAD_UP, null))
    }

    @Test fun directEntryEchoesOnlyTypedDigitsAndRestartsConfirmation() {
        val channels = LiveChannelGuide(listOf(group(*(1..38).toList().toIntArray())))
        val one = channels.numberKey(KeyEvent.KEYCODE_1, null)!!
        assertEquals("1", one.display)
        val thirteen = channels.numberKey(KeyEvent.KEYCODE_3, one)!!
        assertNotSame(one, thirteen)
        assertEquals(1800L, thirteen.timeoutMs)
        assertEquals("13", thirteen.display)
        assertEquals(13, channels.byNumber(thirteen.digits)?.number)
        assertEquals("1", thirteen.backspace()?.display)
        assertNull(one.backspace())
    }

    @Test fun numberModeKeyOnlyPreparesAnEmptyOverlay() {
        for (code in listOf(KeyEvent.KEYCODE_TV_NUMBER_ENTRY, KeyEvent.KEYCODE_NUM)) {
            val prompt = guide.numberKey(code, null)!!
            assertEquals("---", prompt.display)
            assertEquals(3000L, prompt.timeoutMs)
            assertNull(guide.byNumber(prompt.digits))
            val zero = guide.numberKey(KeyEvent.KEYCODE_0, prompt)!!
            val channel = guide.numberKey(KeyEvent.KEYCODE_NUMPAD_2, zero)!!
            assertEquals("02", channel.display)
            assertEquals(2, guide.byNumber(channel.digits)?.number)
            assertEquals("---", guide.numberKey(code, channel)?.display)
        }
    }

    @Test fun invalidInputDoesNotTuneAndTheNextDigitCanStartOver() {
        var entry: LiveNumberEntry? = null
        repeat(4) { entry = guide.numberKey(KeyEvent.KEYCODE_9, entry) }
        assertEquals("9999", entry?.display)
        assertNull(guide.byNumber(entry!!.digits))
        assertEquals("3", guide.numberKey(KeyEvent.KEYCODE_3, entry)?.display)
    }
}
