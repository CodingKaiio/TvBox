package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.player.compose.cachedEpisodeIndices
import com.quick.tvbox.player.engine.ResolvedPlayMedia
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EpisodeRequestTest {
    @get:Rule val files = TemporaryFolder()
    private val request = EpisodeRequest("site", "7", "高清", 33, "spider://episode", "第34集")

    private fun completed(file: File) = DownloadTaskEntity(
        taskId = OfflineDownloadManager.buildTaskId("site", "7", "高清", 33),
        sourceKey = "site", sourceName = "站点", vodId = "7", vodName = "影片", vodPic = "",
        playFlag = "高清", episodeIndex = 33, episodeName = "第34集", rawEpisodeUrl = "spider://episode",
        status = DownloadTaskEntity.STATUS_COMPLETED, streamType = DownloadTaskEntity.STREAM_DIRECT,
        localPlayPath = URI("file", "", file.absolutePath, null).toASCIIString(), totalBytes = 4L
    )

    private suspend fun route(task: DownloadTaskEntity?, expectLocal: Boolean): ResolvedPlayMedia? {
        val caller = Thread.currentThread()
        val local = mutableListOf<ResolvedPlayMedia>()
        var online = 0
        request.resolve(
            isCurrent = { true },
            playLocal = { assertSame(caller, Thread.currentThread()); local.add(it) },
            resolveOnline = { assertSame(caller, Thread.currentThread()); online++ },
            getTask = { id ->
                assertNotSame(caller, Thread.currentThread())
                assertEquals(OfflineDownloadManager.buildTaskId("site", "7", "高清", 33), id)
                task
            }
        )
        assertEquals(if (expectLocal) 1 else 0, local.size)
        assertEquals(if (expectLocal) 0 else 1, online)
        return local.singleOrNull()
    }

    @Test fun directHitBypassesResolverAndPreservesOnlineKeys() = runBlocking {
        val video = files.newFile("第 34 集+#%.mp4").apply { writeText("data") }
        val task = completed(video)
        for (path in listOf(task.localPlayPath, video.absolutePath)) {
            val media = route(task.copy(localPlayPath = path), true)!!
            assertTrue(media.url.startsWith("file:///"))
            assertEquals(video, File(URI(media.url)))
            assertEquals("site7高清33", media.progressKey)
            assertEquals("site-7-高清-33-第34集-subt", media.subtitleCacheKey)
            assertTrue(media.headers.isEmpty())
            assertFalse(media.showParseSelector)
        }
    }

    @Test fun absentPartialOrDifferentEpisodeFallsBackExactlyOnce() = runBlocking {
        val file = files.root.resolve("video.mp4")
        val task = completed(file)
        route(null, false)
        route(task, false)
        file.writeText("bad")
        route(task, false)
        file.writeText("data")
        for (invalid in listOf(
            task.copy(status = DownloadTaskEntity.STATUS_DOWNLOADING), task.copy(playFlag = "特别篇"),
            task.copy(sourceKey = "another"), task.copy(vodId = "8"), task.copy(episodeIndex = 34),
            task.copy(localPlayPath = "https://example.org/video.mp4"), task.copy(localPlayPath = "file:///%XX")
        )) route(invalid, false)
        Unit
    }

    @Test fun hlsRequiresCompleteIndexKeyMapAndEverySegment() = runBlocking {
        val playlist = files.newFile("local_index.m3u8")
        val task = completed(playlist).copy(streamType = DownloadTaskEntity.STREAM_HLS, totalSegments = 2)
        val index = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:10,
            first.ts
            #EXTINF:10,
            second.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        playlist.writeText(index)
        files.newFile("first.ts").writeText("aa")
        val second = files.newFile("second.ts").apply { writeText("bb") }
        route(task, false)
        val key = files.newFile("key.key").apply { writeBytes(ByteArray(16)) }
        route(task, false)
        files.newFile("init.mp4").writeText("init")
        assertEquals(playlist, File(URI(route(task, true)!!.url)))
        key.writeBytes(ByteArray(15))
        route(task, false)
        key.writeBytes(ByteArray(16))
        playlist.writeText(index.substringBefore("#EXT-X-ENDLIST"))
        route(task, false)
        playlist.writeText(index.replace("second.ts", "missing.ts"))
        route(task, false)
        playlist.writeText(index)
        second.writeText("b")
        route(task, false)
        Unit
    }

    @Test fun failedLookupFallsBackButMissingIdentifiersSkipTheDatabase() = runBlocking {
        var reads = 0
        var online = 0
        for (episode in listOf(request, EpisodeRequest("site", null, "高清", 0, "url", null),
            EpisodeRequest("site", "", "高清", 0, "url", null), EpisodeRequest("", "7", "", 0, "", null))) {
            episode.resolve({ true }, { error("unexpected local media") }, { online++ }) {
                reads++
                throw IOException("unavailable")
            }
        }
        assertEquals(1, reads)
        assertEquals(4, online)
    }

    @Test fun supersededOrCancelledLookupCannotPlayOrStartOnlineResolution() = runBlocking {
        val task = completed(files.newFile("video.mp4").apply { writeText("data") })
        for (hit in listOf(task, null)) for (cancel in listOf(false, true)) {
            var current = true
            var callbacks = 0
            val started = CompletableDeferred<Unit>()
            val gate = CountDownLatch(1)
            val job = launch {
                request.resolve({ current }, { callbacks++ }, { callbacks++ }) {
                    started.complete(Unit)
                    check(gate.await(5, TimeUnit.SECONDS))
                    hit
                }
            }
            started.await()
            if (cancel) job.cancel() else current = false
            gate.countDown()
            job.join()
            assertEquals(0, callbacks)
        }
    }

    @Test fun badgesOnlyMarkCompletedEpisodesOnTheBrowsedLine() {
        val task = completed(files.newFile("video.mp4"))
        val tasks = listOf(task, task.copy(playFlag = "特别篇", episodeIndex = 3),
            task.copy(episodeIndex = 4, status = DownloadTaskEntity.STATUS_PAUSED))
        assertEquals(setOf(33), cachedEpisodeIndices(tasks, "高清"))
        assertEquals(setOf(3), cachedEpisodeIndices(tasks, "特别篇"))
        assertTrue(cachedEpisodeIndices(tasks, "其他").isEmpty())
    }
}
