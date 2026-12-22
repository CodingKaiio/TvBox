package com.quick.tvbox.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DownloadPolicyTest {
    @Test fun playbackWinsDuringResolveSeekAndLowBufferWithHysteresis() {
        fun budget(buffer: Long = 0, playing: Boolean = true, busy: Boolean = false, local: Boolean = false,
                   full: Boolean = false, speed: Float = 1f, previous: DownloadBudget = DownloadBudget.HOLD) =
            playbackBudget(busy, playing, local, full, buffer, speed, previous)
        assertEquals(DownloadBudget.HOLD, budget(playing = false, busy = true))
        assertEquals(DownloadBudget.HOLD, budget(60_000, busy = true, full = true))
        assertEquals(DownloadBudget.HOLD, budget(20_000))
        assertEquals(DownloadBudget.BACKGROUND, budget(25_000))
        assertEquals(DownloadBudget.BACKGROUND, budget(12_000, previous = DownloadBudget.BACKGROUND))
        assertEquals(DownloadBudget.HOLD, budget(9_000, previous = DownloadBudget.BACKGROUND))
        assertEquals(DownloadBudget.HOLD, budget(30_000, speed = 2f))
        assertEquals(DownloadBudget.BACKGROUND, budget(full = true))
        assertEquals(DownloadBudget.LOCAL, budget(local = true))
        assertEquals(DownloadBudget.NORMAL, budget(playing = false))
    }

    @Test fun slowAndFailedTransfersBackOffAndOnlySustainedRecoveryAddsWorkers() {
        val window = DownloadConcurrency(7)
        window.sample(1_000)
        assertEquals(7, window.limit)
        window.sample(1_000)
        assertEquals(3, window.limit)
        window.failed()
        window.failed()
        assertEquals(1, window.limit)
        repeat(2) { window.sample(2_000_000) }
        assertEquals(1, window.limit)
        window.sample(2_000_000)
        assertEquals(2, window.limit)
        repeat(60) { window.sample(2_000_000) }
        assertEquals(7, window.limit)
    }

    @Test fun restrictedPlaybackSerializesSegmentsAndHoldDoesNotSpendBandwidth() = runBlocking {
        val window = DownloadConcurrency(8)
        try {
            PlaybackPriority.update(DownloadBudget.HOLD, null)
            val waiting = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { PlaybackPriority.pace(1024) }
            assertFalse(waiting.isCompleted)
            PlaybackPriority.update(DownloadBudget.BACKGROUND, null)
            withTimeout(2000) { waiting.join() }
            assertEquals(1, window.limit)
            val received = mutableListOf<Int>()
            val items = (0..20).toList()
            items.downloadConcurrently(8, window) { received.add(it) }
            assertEquals(items, received)
        } finally {
            PlaybackPriority.update(DownloadBudget.NORMAL, null)
        }
        assertEquals(8, window.limit)
    }

    @Test fun independentSegmentCancellationCannotStrandTheWindow() = runBlocking {
        val error = runCatching {
            withTimeout(2000) {
                listOf(1, 2).downloadConcurrently(1) { throw CancellationException("segment cancelled") }
            }
        }.exceptionOrNull()
        assertEquals("segment cancelled", error?.message)
    }

    @Test fun cancellingBlockedCallClosesItAndWaitsForTheWriter() = runBlocking {
        val request = Request.Builder().url("https://example.org/").build()
        val entered = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val exited = CompletableDeferred<Unit>()
        val call = object : Call by OkHttpClient().newCall(request) {
            override fun execute(): Response {
                entered.complete(Unit)
                check(gate.await(5, TimeUnit.SECONDS))
                exited.complete(Unit)
                throw IOException("cancelled")
            }
            override fun cancel() { gate.countDown() }
        }
        val job = launch(Dispatchers.IO) { call.readOnWorker { error("unexpected response") } }
        withTimeout(3000) {
            entered.await()
            job.cancelAndJoin()
        }
        assertTrue(exited.isCompleted)
    }
}
