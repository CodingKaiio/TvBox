package com.quick.tvbox.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LiveQualityTest {
    private val hd = LiveVideoTrack(0, 1, 1280, 720, 2_340_800)
    private val fullHd = LiveVideoTrack(0, 0, 1920, 1080, 4_540_800)
    private val variants = listOf(hd, LiveVideoTrack(0, 3, 320, 180, 635_800), fullHd,
        LiveVideoTrack(0, 2, 640, 360, 1_075_800))

    @Test fun highestSortsByPixelsThenBitrateKeepingOriginalIndices() {
        val higherRate = fullHd.copy(groupIndex = 1, bitrate = 6_000_000)
        val quality = LiveQuality(true).withTracks(variants + higherRate + hd.copy(bitrate = 7_000_000))
        assertSame(higherRate, quality.overrideTrack)
        assertSame(fullHd, quality.tracks[1])
        assertEquals("1920 × 1080 · 4.54 Mbps", fullHd.label)
    }

    @Test fun autoLeavesMedia3InControlEvenWhenMultipleTracksExist() {
        val quality = LiveQuality(false).withTracks(variants)
        assertEquals(4, quality.tracks.size)
        assertNull(quality.overrideTrack)
    }

    @Test fun manualTrackSurvivesUpdatesButIsDroppedWhenNoLongerAvailable() {
        val manual = LiveQuality(true, fixed = hd).withTracks(variants)
        assertSame(hd, manual.withTracks(variants.reversed()).overrideTrack)
        val changed = manual.withTracks(variants - hd)
        assertNull(changed.fixed)
        assertSame(fullHd, changed.overrideTrack)
    }

    @Test fun newChannelRestoresPreferenceInsteadOfPinningTheOldChannelIndex() {
        val first = LiveQuality(false).withTracks(variants).copy(fixed = hd)
        assertSame(hd, first.overrideTrack)
        assertNull(LiveQuality(first.preferHighest).withTracks(variants).overrideTrack)
    }

    @Test fun singleQualityOrEmptyStreamsNeedNoOverride() {
        val single = LiveQuality(true).withTracks(listOf(hd, hd.copy(trackIndex = 3)))
        assertEquals(1, single.tracks.size)
        assertNull(single.overrideTrack)
        assertNull(single.withTracks(emptyList()).overrideTrack)
    }

    @Test fun unknownDimensionsUseAvailableBitratesWithoutInventingAResolution() {
        val low = LiveVideoTrack(2, 0, -1, -1, 700_000)
        val high = low.copy(trackIndex = 1, bitrate = 1_200_000)
        assertEquals("700 kbps", low.label)
        assertSame(high, LiveQuality(true).withTracks(listOf(low, high)).overrideTrack)
        val unknown = listOf(low, high).map { it.copy(bitrate = -1) }
        assertNull(LiveQuality(true).withTracks(unknown).overrideTrack)
    }
}
