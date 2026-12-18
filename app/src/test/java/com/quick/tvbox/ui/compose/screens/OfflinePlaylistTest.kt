package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.cache.DownloadTaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflinePlaylistTest {
    @get:Rule val files = TemporaryFolder()

    private fun episode(index: Int): DownloadTaskEntity {
        val file = files.newFile("video $index.mp4").apply { writeText("data") }
        return DownloadTaskEntity(
            taskId = "task$index", sourceKey = "site", sourceName = "站点", vodId = "7", vodName = "影片", vodPic = "",
            playFlag = "高清", episodeName = "第${index + 1}集", episodeIndex = index, rawEpisodeUrl = "spider://episode",
            streamType = DownloadTaskEntity.STREAM_DIRECT, status = DownloadTaskEntity.STATUS_COMPLETED,
            localPlayPath = file.toURI().toASCIIString(), totalBytes = 4L
        )
    }

    @Test fun playlistKeepsOnlyCompletedLocalEpisodesOfTheSelectedSourceMovieAndLine() = runBlocking {
        val first = episode(0)
        val selected = episode(10)
        val last = episode(101)
        val tasks = listOf(
            last, episode(1).copy(playFlag = "特别篇"), episode(2).copy(sourceKey = "other"),
            episode(3).copy(vodId = "8"), episode(4).copy(status = DownloadTaskEntity.STATUS_PAUSED),
            episode(5).copy(localPlayPath = ""), episode(6).copy(totalBytes = 10), episode(-1), selected, first
        )
        val playlist = OfflinePlaylist.create(tasks, selected)!!
        assertEquals("", playlist.sourceKey)
        assertEquals("高清", playlist.playFlag)
        assertEquals(1, playlist.getplayIndex())
        assertEquals(listOf(first, selected, last).map { it.localPlayPath }, playlist.seriesMap["高清"]!!.map { it.url })
        assertEquals(0, playlist.playablePosition(1, -1))
        assertEquals(2, playlist.playablePosition(1, 1))
        assertNull(playlist.playablePosition(0, -1))
        assertNull(playlist.playablePosition(2, 1))
        assertNull(playlist.playablePosition(-1, 1))
    }

    @Test fun missingOrReplacedTargetNeverStartsAtAnotherEpisode() = runBlocking {
        val selected = episode(1)
        val other = episode(0)
        assertNull(OfflinePlaylist.create(listOf(other), selected))
        assertNull(OfflinePlaylist.create(listOf(other, selected.copy(localPlayPath = other.localPlayPath)), selected))
        assertNull(OfflinePlaylist.create(listOf(other, selected.copy(episodeIndex = 2)), selected))
        files.root.resolve("video 1.mp4").writeText("")
        assertNull(OfflinePlaylist.create(listOf(other, selected), selected))
        val single = OfflinePlaylist.create(listOf(other), other)!!
        assertNull(single.playablePosition(0, 1))
        assertNull(single.playablePosition(0, -1))
    }

    @Test fun checksHlsOnlyWhenNeededAndSkipsBrokenOrLostFilesInEitherDirection() = runBlocking {
        val first = episode(0)
        val stale = episode(1)
        val index = files.newFile("local_index.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:10,\nmissing.ts\n#EXT-X-ENDLIST")
        }
        val hls = episode(2).copy(streamType = DownloadTaskEntity.STREAM_HLS, totalSegments = 1,
            localPlayPath = index.toURI().toASCIIString())
        val tasks = listOf(first, stale, hls, episode(3))
        assertNull(OfflinePlaylist.create(tasks, hls))
        val playlist = OfflinePlaylist.create(tasks, first)!!
        files.root.resolve("video 1.mp4").writeText("bad")
        assertNull(playlist.playablePosition(1, 0))
        assertNull(playlist.playablePosition(2, 0))
        assertEquals(3, playlist.playablePosition(0, 1))
        assertEquals(0, playlist.playablePosition(3, -1))
        playlist.reverseSort = true
        assertEquals(0, playlist.playablePosition(3, 1))
        assertEquals(3, playlist.playablePosition(0, -1))
        assertNull(playlist.playablePosition(0, 1))
        files.newFile("missing.ts").writeText("data")
        assertEquals(2, playlist.playablePosition(3, 1))
    }

    @Test fun reverseSteppingAcrossGroupsPreservesAbsolutePositionAndOriginalEpisodeName() = runBlocking {
        val tasks = (0..22).map { episode(it * 2) }
        val playlist = OfflinePlaylist.create(tasks.reversed(), tasks[20])!!
        assertEquals(1, playlist.playGroup)
        assertEquals(0, playlist.playIndex)
        assertEquals("第41集", playlist.playNote)
        playlist.reverseSort = true
        playlist.select(playlist.playablePosition(playlist.getplayIndex(), 1)!!)
        assertEquals(19, playlist.getplayIndex())
        assertEquals(0, playlist.playGroup)
        assertEquals("第39集", playlist.playNote)
        assertEquals(20, playlist.playablePosition(playlist.getplayIndex(), -1))
    }
}
