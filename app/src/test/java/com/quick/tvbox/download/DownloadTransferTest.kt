package com.quick.tvbox.download

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream

class DownloadTransferTest {
    @get:Rule val files = TemporaryFolder()

    private fun response(
        code: Int,
        range: String? = null,
        length: Long = -1L,
        body: ResponseBody = ResponseBody.create(null, length, Buffer())
    ): Response = Response.Builder()
        .request(Request.Builder().url("https://example.org/video").build())
        .protocol(Protocol.HTTP_1_1).code(code).message("test")
        .apply { if (range != null) header("Content-Range", range) }
        .body(body).build()

    @Test fun ignoredRangeProbeDoesNotReadWholeMovie() {
        var read = 0
        val movie = object : InputStream() {
            override fun read(): Int {
                check(++read <= 16 * 1024) { "probe tried to consume the movie" }
                return 0
            }
        }
        val body = ResponseBody.create(null, -1, movie.source().buffer())
        response(200, body = body).use { assertFalse(it.isPlaylistProbe()) }
        assertTrue(read in 1..16 * 1024)
    }

    @Test fun partialMpegUrlCanIdentifyButNotSubstituteForPlaylist() {
        val prefix = "#EXTM3U\n"
        val body = ResponseBody.create(null, prefix)
        val probe = response(206, "bytes 0-7/9000", body = body).newBuilder()
            .header("Content-Type", "application/vnd.apple.mpegurl").build()
        probe.use {
            assertTrue(it.isPlaylistProbe())
            assertThrows(IllegalStateException::class.java) { it.readPlaylist() }
        }
        val playlist = prefix + "#EXTINF:10,\nvideo.ts\n#EXT-X-ENDLIST"
        response(200, body = ResponseBody.create(null, playlist)).use {
            assertTrue(it.isPlaylistProbe())
            assertEquals(playlist, it.readPlaylist())
        }
    }

    @Test fun chunkedPlaylistIsBoundedEvenWithoutLength() {
        val data = Buffer().writeUtf8("#EXTM3U\n").write(ByteArray(4 * 1024 * 1024))
        response(200, body = ResponseBody.create(null, -1, data)).use {
            assertThrows(IllegalStateException::class.java) { it.readPlaylist() }
        }
    }

    @Test fun partialResponseMustMatchOffsetEndLengthAndKnownSize() {
        assertEquals(100L, response(206, "bytes 30-99/100", 70).validatedTransferSize(30, 100))
        assertEquals(100L, response(206, "BYTES 30-99/100").validatedTransferSize(30))
        assertEquals(100L, response(206, "bytes 0-99/100").validatedTransferSize())
        for (range in listOf(null, "bytes 0-99/100", "bytes 30-70/100", "bytes 30-100/100",
            "bytes 30-99/*", "bytes 30-29/30", "bytes 30-99/99999999999999999999999")) {
            assertNull(range, response(206, range).validatedTransferSize(30))
        }
        assertNull(response(206, "bytes 30-99/100", 69).validatedTransferSize(30))
        assertNull(response(206, "bytes 30-99/100").validatedTransferSize(30, 120))
    }

    @Test fun unsatisfiedRangeRequiresProofOfExactEof() {
        assertEquals(30L, response(416, "bytes */30").validatedTransferSize(30))
        assertNull(response(416, "bytes */30").validatedTransferSize(30, 100))
        assertNull(response(416, "bytes */0").validatedTransferSize())
        for (range in listOf(null, "bytes */29", "bytes */31", "bytes 0-29/30", "bytes */*")) {
            assertNull(range, response(416, range).validatedTransferSize(30))
        }
    }

    @Test fun fullResponseDiscardsOldSizeAndRejectsEmptyBody() {
        assertEquals(70L, response(200, length = 70).validatedTransferSize(30, 100))
        assertEquals(-1L, response(200).validatedTransferSize(30))
        assertNull(response(200, length = 0).validatedTransferSize())
        assertNull(response(200, "bytes 0-9/100").validatedTransferSize())
        assertNull(response(204).validatedTransferSize())
    }

    @Test fun fileIsPublishedOnlyAfterLengthAndRenameSucceed() {
        val part = files.newFile("video.part")
        val blocked = files.newFolder("blocked")
        val video = files.root.resolve("video.mp4")
        assertThrows(IllegalStateException::class.java) { part.publishDownload(video, 0) }
        part.writeText("data")
        assertThrows(IllegalStateException::class.java) { part.publishDownload(video, 5) }
        assertThrows(IllegalStateException::class.java) { part.publishDownload(blocked, 4) }
        assertTrue(part.isFile)
        assertFalse(video.exists())
        part.publishDownload(video, 4)
        assertEquals("data", video.readText())
    }

    @Test fun playlistRequiresEveryLocalKeyMapAndSegment() {
        val index = files.newFile("local_index.m3u8")
        index.writeText("""
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key_0.key"
            #EXT-X-MAP:URI="init_0.mp4"
            #EXTINF:10,
            seg_00000.ts
            #EXT-X-ENDLIST
        """.trimIndent())
        val segment = files.newFile("seg_00000.ts")
        files.newFile("key_0.key").writeBytes(ByteArray(16))
        assertFalse(index.hasPlaylistFiles(1))
        files.newFile("init_0.mp4").writeText("init")
        assertFalse(index.hasPlaylistFiles(1))
        segment.writeText("data")
        assertTrue(index.hasPlaylistFiles(1))
        assertFalse(index.hasPlaylistFiles(2))
    }
}
