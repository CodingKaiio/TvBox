package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.cache.DownloadTaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadPresentationTest {
    private val first = DownloadTaskEntity(
        taskId = "a", sourceKey = "s:1", sourceName = "站点", vodId = "2", vodName = "电影", vodPic = "",
        playFlag = "A", episodeName = "", episodeIndex = 0, rawEpisodeUrl = "", localPlayPath = "file:///video.mp4",
        status = DownloadTaskEntity.STATUS_COMPLETED, downloadedBytes = 100, totalBytes = 100
    )

    @Test fun groupsKeepOriginalLineAndEpisodeOrderAndDisambiguateIds() {
        val other = first.copy(taskId = "b", sourceKey = "s", vodId = "1:2")
        val line = first.copy(taskId = "c", playFlag = "B", downloadedBytes = -1)
        val last = first.copy(taskId = "d", episodeIndex = 11)
        val groups = downloadSeries(listOf(line, other, last, first))
        assertEquals(2, groups.size)
        assertNotEquals(groups[0].key, groups[1].key)
        assertEquals(listOf(first, last, line), groups[0].episodes)
        assertEquals(200L, groups[0].bytes)
        assertEquals("第12集", last.episodeLabel)
    }

    @Test fun groupTogglesKeepOtherShowsAndRejectReplacedOrIncompleteTasks() {
        val other = first.copy(taskId = "b", vodId = "3")
        val last = first.copy(taskId = "c", episodeIndex = 1)
        val loading = first.copy(taskId = "d", status = DownloadTaskEntity.STATUS_DOWNLOADING)
        val targets = listOf(first, last, loading)
        val selected = setOf(other, first).toggleDownloads(targets)
        assertEquals(setOf(first, last, other), selected)
        assertFalse(first.copy(updatedAt = first.updatedAt + 1) in selected)
        assertEquals(setOf(other), selected.toggleDownloads(targets))
    }

    private val running = first.copy(status = DownloadTaskEntity.STATUS_DOWNLOADING, speedBytesPerSec = 10L)

    @Test fun directEstimateRoundsUpAndDoesNotOverflow() {
        assertEquals("1 秒", running.copy(totalBytes = 101).remainingTime())
        assertEquals("1 分 1 秒", running.copy(totalBytes = 701).remainingTime())
        assertEquals("1 小时 2 分", running.copy(totalBytes = 37300).remainingTime())
        assertEquals("1 秒", running.copy(totalBytes = Long.MAX_VALUE, speedBytesPerSec = Long.MAX_VALUE).remainingTime())
    }

    @Test fun segmentsUseMeanSizeWithoutEstimatingUnknownOrStalledTasks() {
        val hls = running.copy(totalBytes = -1, completedSegments = 2, totalSegments = 14)
        assertEquals("1 分", hls.remainingTime())
        assertNull(hls.copy(completedSegments = 0).remainingTime())
        assertNull(hls.copy(speedBytesPerSec = 0).remainingTime())
        assertNull(hls.copy(status = DownloadTaskEntity.STATUS_PAUSED).remainingTime())
        assertNull(running.copy(totalBytes = -1).remainingTime())
        assertNull(running.remainingTime())
    }
}
