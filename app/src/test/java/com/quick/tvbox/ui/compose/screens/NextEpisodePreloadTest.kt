package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.player.engine.MediaCacheManager
import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextEpisodePreloadTest {
    private val current = "https://videos.example.org/series/01.mp4"
    private val next = "https://videos.example.org/series/02.mp4"

    @Test fun waitsForBufferedTailAndUsesActualOutroBoundary() {
        assertTrue(inPreloadWindow(100_000, 120_000, 120_000, 0))
        assertTrue(inPreloadWindow(55_000, 120_000, 60_000, 60))
        assertFalse(inPreloadWindow(55_000, 120_000, 59_000, 60))
        assertFalse(inPreloadWindow(10_000, 120_000, 120_000, 0))
        assertFalse(inPreloadWindow(119_000, 120_000, 120_000, 0))
        assertFalse(inPreloadWindow(5_000, 0, 0, 0))
        assertTrue(inPreloadWindow(15_000, 20_000, 20_000, 10)) // 小于 30s 时引擎不跳片尾
        assertTrue(inPreloadWindow(100_000, 120_000, 120_000, 120))
    }

    @Test fun onlyCleanSameHostEpisodesMayUseTheNetwork() {
        assertEquals("videos.example.org", MediaCacheManager.preloadHost(current, next))
        assertEquals("videos.example.org", MediaCacheManager.preloadHost(current, next.replace("mp4", "m3u8")))
        for (unsafe in listOf(current, "$next?token=foo", "$next#fragment", next.replace("//", "//a:b@"),
            next.replace("https:", "http:"), next.replace(".org", ".org:443"), next.replace("series/", "../"),
            next.replace("series/", "proxy/"), next.replace("02.mp4", "02.mpd"), next.replace("videos.", "other."),
            "magnet:?xt=urn:btih:test", "file:///video.mp4", "http://127.0.0.1:9978/proxy/episode.mp4")) {
            assertNull(unsafe, MediaCacheManager.preloadHost(current, unsafe))
        }
        assertNull(MediaCacheManager.preloadHost("$current?sig=secret", next))
        assertNull(MediaCacheManager.preloadHost("https://127.0.0.1/a.mp4", "https://127.0.0.1/b.mp4"))
    }

    @Test fun preciseMp4PrefixCanBeReadAgainButMalformedOrPrivateResponsesAreRejected() {
        val size = MediaCacheManager.PRELOAD_BYTES.toInt()
        val bytes = ByteArray(size).apply { "ftyp".toByteArray().copyInto(this, 4) }
        fun response(data: ByteArray = bytes) = Response.Builder()
            .request(Request.Builder().url(next).build()).code(206).message("Partial Content").protocol(Protocol.HTTP_1_1)
            .header("Content-Range", "bytes 0-${size - 1}/1000000").header("Content-Type", "video/mp4")
            .body(ResponseBody.create(MediaType.parse("video/mp4"), data))
        response().build().use {
            assertTrue(MediaCacheManager.safePrefix(it))
            assertEquals(size, it.body()!!.bytes().size)
        }
        for (bad in listOf(response().code(200), response().header("Content-Type", "text/html"),
            response().header("Content-Range", "bytes 1-$size/1000000"), response().header("Cache-Control", "private"),
            response().header("Cache-Control", "no-store"), response().header("Set-Cookie", "auth=1"),
            response().header("Content-Encoding", "gzip"), response().header("Vary", "Authorization"),
            response(ByteArray(size)), response(bytes.copyOf(size - 1)))) {
            bad.build().use { assertFalse(MediaCacheManager.safePrefix(it)) }
        }
    }
}
