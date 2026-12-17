package com.quick.tvbox.viewmodel

import com.quick.tvbox.bean.Movie
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SiteSearchTest {
    @Test
    fun successEmptyErrorAndTimeoutEachCompleteOnceOnCallerThread() = runBlocking {
        val caller = Thread.currentThread()
        val counts = mutableMapOf<String, Int?>()
        val keys = listOf("hit", "empty", "error", "slow")
        searchBatch(keys, siteTimeoutMs = 500, onResult = { key, videos ->
            assertEquals(caller, Thread.currentThread())
            assertFalse(key in counts)
            counts[key] = videos?.size
        }) { key, _ ->
            when (key) {
                "hit" -> listOf(Movie.Video())
                "empty" -> emptyList()
                "error" -> error("bad response")
                else -> {
                    CountDownLatch(1).await(3, TimeUnit.SECONDS)
                    emptyList()
                }
            }
        }
        assertEquals(mapOf("hit" to 1, "empty" to 0, "error" to null, "slow" to null), counts)
    }

    @Test
    fun cancelledSearchDoesNotDeliverLateResultsOrCancelAnotherCall() = runBlocking {
        val client = OkHttpClient()
        val request = Request.Builder().url("https://example.invalid/").build()
        val oldCall = client.newCall(request)
        val newCall = client.newCall(request)
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val received = mutableListOf<String>()
        val old = launch {
            searchBatch(listOf("same"), onResult = { _, _ -> received.add("old") }) { _, register ->
                register(oldCall)
                started.complete(Unit)
                // 模拟忽略中断的第三方爬虫，直到新搜索返回后才完成。
                try {
                    release.await(3, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    release.await(3, TimeUnit.SECONDS)
                }
                listOf(Movie.Video())
            }
        }
        try {
            withTimeout(3_000) { started.await() }
            old.cancelAndJoin()
            searchBatch(listOf("same"), onResult = { _, _ -> received.add("new") }) { _, register ->
                register(newCall)
                emptyList()
            }
        } finally {
            release.countDown()
        }
        assertTrue(oldCall.isCanceled())
        assertFalse(newCall.isCanceled())
        assertEquals(listOf("new"), received)
    }

    @Test
    fun batchDeadlineAlsoCompletesQueuedSitesWithinConcurrencyLimit() = runBlocking {
        val keys = List(15) { it.toString() }
        val completed = mutableListOf<String>()
        val running = AtomicInteger()
        val peak = AtomicInteger()
        searchBatch(keys, batchTimeoutMs = 350, onResult = { key, videos ->
            assertEquals(null, videos)
            completed.add(key)
        }) { _, _ ->
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            try {
                CountDownLatch(1).await(3, TimeUnit.SECONDS)
                emptyList()
            } finally {
                running.decrementAndGet()
            }
        }
        assertTrue(peak.get() in 1..5)
        assertEquals(keys.sorted(), completed.sorted())
    }
}
