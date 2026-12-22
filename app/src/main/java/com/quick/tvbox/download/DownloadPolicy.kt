package com.quick.tvbox.download

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

internal enum class DownloadBudget(val simultaneousTasks: Int, val bytesPerSecond: Int) {
    NORMAL(2, 0), HOLD(0, 0), BACKGROUND(1, 192 * 1024), LOCAL(1, 1024 * 1024)
}

/** 缓冲以真实可播放时间计算，倍速时不高估余量。两个水位避免在临界处反复重启下载。 */
internal fun playbackBudget(
    busy: Boolean, playing: Boolean, local: Boolean, fullyBuffered: Boolean,
    bufferedMs: Long, speed: Float, previous: DownloadBudget
): DownloadBudget = when {
    busy -> DownloadBudget.HOLD
    !playing -> DownloadBudget.NORMAL
    local -> DownloadBudget.LOCAL
    fullyBuffered -> DownloadBudget.BACKGROUND
    bufferedMs < (if (previous == DownloadBudget.BACKGROUND) 10_000 else 25_000) * speed.coerceAtLeast(1f) ->
        DownloadBudget.HOLD
    else -> DownloadBudget.BACKGROUND
}

internal object PlaybackPriority {
    private val current = MutableStateFlow(DownloadBudget.NORMAL)
    val budget = current.asStateFlow()
    private val restricted = MutableStateFlow(false)
    val limited = restricted.asStateFlow()

    @Volatile var localUrl: String? = null
        private set

    fun update(mode: DownloadBudget, localMedia: String?) {
        localUrl = localMedia
        current.value = mode
        restricted.value = mode != DownloadBudget.NORMAL
    }

    // 限制实际读取量，而非只把 8 路降到 1 路后仍跑满带宽。受限时调度器只留一项、一路。
    suspend fun pace(bytes: Int) {
        val mode = if (current.value == DownloadBudget.HOLD) {
            current.first { it != DownloadBudget.HOLD }
        } else current.value
        if (mode.bytesPerSecond > 0) delay((bytes * 1000L + mode.bytesPerSecond - 1) / mode.bytesPerSecond)
    }
}

/** 每次任务独立控制。失败立即减半，持续低速收缩，连续稳定后逐路恢复，不越过用户上限。 */
internal class DownloadConcurrency(threads: Int) {
    private val ceiling = threads.coerceIn(DOWNLOAD_THREAD_RANGE)
    @Volatile private var workers = ceiling
    val limit: Int get() = if (PlaybackPriority.limited.value) 1 else workers
    private var streak = 0

    @Synchronized fun failed() {
        workers = maxOf(1, workers / 2)
        streak = 0
    }

    @Synchronized fun sample(bytesPerSecond: Long) {
        if (PlaybackPriority.limited.value) return
        when {
            bytesPerSecond < workers * 48L * 1024 -> {
                streak = minOf(streak, 0) - 1
                if (streak <= -2) failed()
            }
            bytesPerSecond >= workers * 128L * 1024 -> {
                streak = maxOf(streak, 0) + 1
                if (streak >= 3) {
                    workers = minOf(workers + 1, ceiling)
                    streak = 0
                }
            }
            else -> streak = 0
        }
    }
}
