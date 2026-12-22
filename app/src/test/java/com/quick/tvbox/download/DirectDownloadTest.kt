package com.quick.tvbox.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DirectDownloadTest {
    @get:Rule val files = TemporaryFolder()
    private val request = Request.Builder().url("https://example.org/movie.mp4")
        .header("Referer", "https://example.org/").header("Range", "bytes=12-")
        .header("Accept-Encoding", "gzip").build()
    private val data = ByteArray(5 * 1024 * 1024 + 33) { (it * 13 % 251).toByte() }
    private val source = RangeSource(data.size.toLong(), "\"v1\"")

    private fun response(req: Request, code: Int, bytes: ByteArray, range: String? = null): Response =
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .apply { if (range != null) header("Content-Range", range) }
            .header("ETag", "\"v1\"").body(ResponseBody.create(null, bytes)).build()

    private fun ranged(req: Request): Response {
        val (start, end) = req.header("Range")!!.removePrefix("bytes=").split('-')
        val last = end.toIntOrNull() ?: data.lastIndex
        return response(req, 206, data.copyOfRange(start.toInt(), last + 1), "bytes $start-$last/${data.size}")
    }

    private fun download(part: File, known: Long = -1, respond: (Request) -> Response): DirectDownload {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            assertEquals("https://example.org/", req.header("Referer"))
            assertEquals("identity", req.header("Accept-Encoding"))
            respond(req)
        }.build()
        return DirectDownload(client, request, part, known) { written, total, speed ->
            assertEquals(part.length(), written)
            assertTrue(written in 0..total && speed >= 0)
        }
    }

    @Test fun onlyTrustExactPartialProbe() {
        val probe = response(request, 206, ByteArray(1024), "bytes 0-1023/${data.size}")
        assertEquals(source, probe.rangeSource())
        assertNull(probe.newBuilder().header("Content-Encoding", "gzip").build().rangeSource())
        assertNull(probe.newBuilder().header("Content-Range", "bytes 1-1024/2000").build().rangeSource())
        assertNull(probe.newBuilder().header("Content-Range", "bytes 0-1023/*").build().rangeSource())
        assertNull(probe.newBuilder().code(200).build().rangeSource())
        assertNull(probe.newBuilder().header("ETag", "W/\"weak\"").build().rangeSource()!!.validator)
    }

    @Test fun parallelRequestsAreBoundedAndWriteInOrderFromExistingPrefix() = runBlocking {
        val part = files.newFile("video.part").apply { writeBytes(data.copyOf(731)) }
        val arrived = CountDownLatch(3)
        val secondDone = CountDownLatch(1)
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val ranges = ConcurrentLinkedQueue<String>()
        val result = download(part, source.total) { req ->
            assertEquals(source.validator, req.header("If-Range"))
            val range = req.header("Range")!!
            ranges.add(range)
            val current = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            arrived.countDown()
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            if (range.startsWith("bytes=731-")) assertTrue(secondDone.await(5, TimeUnit.SECONDS))
            val block = ranged(req)
            active.decrementAndGet()
            secondDone.countDown()
            block
        }.transfer(source, 3)
        assertEquals(3, peak.get())
        assertEquals(5, ranges.size)
        assertEquals(source.total, result)
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun singleWorkerAndUnsupportedRangeUseOneSequentialRequest() = runBlocking {
        for ((threads, probe) in listOf(1 to source, 8 to null)) {
            val part = files.newFile("$threads.part").apply { writeBytes(data.copyOf(25)) }
            val result = download(part) { req ->
                assertEquals("bytes=25-", req.header("Range"))
                if (probe == null) response(req, 200, data) else ranged(req)
            }.transfer(probe, threads)
            assertEquals(source.total, result)
            assertArrayEquals(data, part.readBytes())
        }
    }

    @Test fun badRangeOrChangedSourceRestartsOnceAndNeverAppendsMixedData() = runBlocking {
        for (bad in listOf("ignored", "bounds", "etag", "encoding", "size")) {
            val part = files.newFile("$bad.part").apply { writeText("stale") }
            val fullGets = AtomicInteger()
            val total = if (bad == "size") source.total + 1 else source.total
            download(part, total) { req ->
                if (req.header("Range") == null) {
                    assertNull(req.header("If-Range"))
                    fullGets.incrementAndGet()
                    response(req, 200, data)
                } else when (bad) {
                    "ignored" -> response(req, 200, byteArrayOf(1))
                    "bounds" -> response(req, 206, byteArrayOf(1), "bytes 0-0/${data.size}")
                    "etag" -> ranged(req).newBuilder().header("ETag", "\"v2\"").build()
                    "encoding" -> ranged(req).newBuilder().header("Content-Encoding", "gzip").build()
                    else -> error("invalid local total should discard offset")
                }
            }.transfer(source, 2)
            assertEquals(1, fullGets.get())
            assertArrayEquals(data, part.readBytes())
        }
    }

    @Test fun sameSizeReplacementAndRejectedResumeNeverAppendToOldFile() = runBlocking {
        for (reason in listOf("replacement", "rejected", "unsupported", "conflict")) {
            val part = files.newFile("$reason.part").apply { writeText("stale") }
            val metadata = files.newFile("$reason.part.validator").apply { writeText("\"old\"") }
            val ranges = mutableListOf<String?>()
            val transfer = download(part, source.total) { req ->
                ranges.add(req.header("Range"))
                if (req.header("Range") == null) response(req, 200, data)
                else {
                    assertEquals("\"old\"", req.header("If-Range"))
                    when (reason) {
                        "rejected" -> response(req, 400, byteArrayOf())
                        "unsupported" -> response(req, 501, byteArrayOf())
                        else -> ranged(req)
                    }
                }
            }
            transfer.transfer(if (reason == "replacement") source else null, 6)
            assertEquals(if (reason == "replacement") listOf(null) else listOf("bytes=5-", null), ranges)
            assertArrayEquals(data, part.readBytes())
            assertEquals(source.validator, metadata.readText())
            transfer.clearVersion()
            assertTrue(!metadata.exists())
        }
    }

    @Test fun transientReadErrorRetriesOnlyTheFailedBlock() = runBlocking {
        val attempts = AtomicInteger()
        val part = files.newFile("retry.part")
        download(part) { req ->
            val range = req.header("Range")!!
            if (range.startsWith("bytes=0-") && attempts.incrementAndGet() == 1) throw IOException("connection reset")
            ranged(req)
        }.transfer(source, 2)
        assertEquals(2, attempts.get())
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun sequentialDisconnectResumesWrittenPrefixAndKeepsValidator() = runBlocking {
        val part = files.newFile("single.part")
        val ranges = mutableListOf<String?>()
        download(part) { req ->
            ranges.add(req.header("Range"))
            if (ranges.size == 1) {
                val partial = ResponseBody.create(null, source.total, okio.Buffer().write(data, 0, 1024))
                response(req, 200, byteArrayOf()).newBuilder().body(partial).build()
            } else {
                assertEquals(source.validator, req.header("If-Range"))
                ranged(req)
            }
        }.transfer(null, 4)
        assertEquals(listOf(null, "bytes=1024-"), ranges)
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun pauseLeavesOnlyContinuousBytesAndResumeCanChangeThreadCount() = runBlocking {
        val part = files.newFile("paused.part")
        val third = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val job = launch(Dispatchers.IO) {
            download(part) { req ->
                val range = req.header("Range")!!
                if (range.startsWith("bytes=2097152-")) {
                    third.complete(Unit)
                    assertTrue(gate.await(5, TimeUnit.SECONDS))
                }
                ranged(req)
            }.transfer(source, 2)
        }
        withTimeout(5000) { third.await() }
        job.cancel()
        gate.countDown()
        job.cancelAndJoin()
        val prefix = part.length().toInt()
        assertTrue(prefix in 1 until data.size)
        assertArrayEquals(data.copyOf(prefix), part.readBytes())
        download(part, source.total) { req ->
            assertTrue(req.header("Range")!!.substringAfter('=').substringBefore('-').toInt() >= prefix)
            ranged(req)
        }.transfer(source, 4)
        assertArrayEquals(data, part.readBytes())
    }

    @Test fun hlsWorkersHonorLimitAndFetchEachSegmentOnce() = runBlocking {
        for (threads in listOf(0, 1, 4, 8, 20)) {
            val expected = threads.coerceIn(1, 8)
            val gate = CountDownLatch(expected)
            val active = AtomicInteger()
            val completed = ConcurrentLinkedQueue<Int>()
            val segments = (0..150).toList()
            segments.downloadConcurrently(threads) { i ->
                assertTrue(active.incrementAndGet() <= expected)
                gate.countDown()
                assertTrue(gate.await(5, TimeUnit.SECONDS))
                completed.add(i)
                active.decrementAndGet()
            }
            assertEquals(segments, completed.sorted())
        }
        emptyList<Int>().downloadConcurrently(4) { error("no segments to download") }
    }
}
