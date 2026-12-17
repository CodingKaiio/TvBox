package com.quick.tvbox.viewmodel

import com.lzy.okgo.OkGo
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.Movie
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** 每站在调用方协程中回调一次：空列表为无匹配，null 为失败或超时。取消后不再回调。 */
suspend fun SourceViewModel.searchSites(
    config: ApiConfig,
    sourceKeys: List<String>,
    keyword: String,
    quick: Boolean,
    onResult: (String, List<Movie.Video>?) -> Unit
) = searchBatch(sourceKeys, onResult = onResult) { key, registerCall ->
    if (config !== ApiConfig.get() || keyword.isBlank()) return@searchBatch null
    val site = config.getSource(key) ?: return@searchBatch null
    val content = when (site.type) {
        3 -> config.getCSP(site).searchContent(keyword, quick)
        0, 1, 4 -> {
            val request = OkGo.get<String>(site.api).params("wd", keyword)
            if (site.type != 0) request.params("ac", "detail")
            if (site.type == 4) request.params("quick", quick.toString())
            val call = request.rawCall
            registerCall(call)
            call.execute().use { if (it.isSuccessful) it.body()?.string() else null }
        }
        else -> null
    }
    if (content.isNullOrBlank() || config !== ApiConfig.get()) return@searchBatch null
    val parsed = parseSearch(key, content, site.type == 0) ?: return@searchBatch null
    parsed.movie?.videoList.orEmpty().filter { !it.id.isNullOrBlank() }.distinctBy { it.id }
        .onEach { it.sourceKey = key }
}

private const val PARALLEL_SITES = 5
private val permits = Semaphore(PARALLEL_SITES)

// 某些第三方爬虫不响应中断，不能用 withContext(IO) 等待它们退出。隔离实际线程数和队列，
// 同时让界面协程能独立超时，避免卡住分类、详情与后续搜索的调度。
private val workers = ThreadPoolExecutor(
    PARALLEL_SITES, PARALLEL_SITES, 30, TimeUnit.SECONDS, ArrayBlockingQueue(PARALLEL_SITES)
).apply { allowCoreThreadTimeOut(true) }

internal suspend fun searchBatch(
    sourceKeys: List<String>,
    siteTimeoutMs: Long = 12_000,
    batchTimeoutMs: Long = 30_000,
    onResult: (String, List<Movie.Video>?) -> Unit,
    fetch: (String, registerCall: (Call) -> Unit) -> List<Movie.Video>?
) = coroutineScope {
    sourceKeys.forEach { key ->
        launch {
            // 整批时限包含排队时间；站点时限从取得并发名额起算。
            val videos = withTimeoutOrNull(batchTimeoutMs) {
                permits.withPermit {
                    withTimeoutOrNull(siteTimeoutMs) { awaitSite { register -> fetch(key, register) } }
                }
            }
            ensureActive()
            onResult(key, videos)
        }
    }
}

private suspend fun awaitSite(
    fetch: (registerCall: (Call) -> Unit) -> List<Movie.Video>?
): List<Movie.Video>? = suspendCancellableCoroutine { continuation ->
    val http = AtomicReference<Call?>()
    val task = FutureTask {
        val result = runCatching {
            fetch { call ->
                http.set(call)
                if (!continuation.isActive) call.cancel()
            }
        }.getOrNull()
        continuation.resume(result)
    }
    continuation.invokeOnCancellation {
        http.get()?.cancel()
        task.cancel(true)
        workers.remove(task)
    }
    try {
        workers.execute(task)
    } catch (_: RejectedExecutionException) {
        continuation.resume(null)
    }
}
