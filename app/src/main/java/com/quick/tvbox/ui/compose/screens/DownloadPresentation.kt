package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.cache.DownloadTaskEntity
import kotlin.math.ceil

internal class DownloadSeries(val episodes: List<DownloadTaskEntity>) {
    val first = episodes.first()
    // 用长度前缀避免站点或影片 ID 内的分隔符导致碰撞；String 可由 LazyColumn 跨页面保存。
    val key = "series:${first.sourceKey.length}:${first.sourceKey}${first.vodId}"
    val bytes = episodes.sumOf { it.downloadedBytes.coerceAtLeast(0) }
}

internal fun downloadSeries(completed: List<DownloadTaskEntity>): List<DownloadSeries> =
    completed.groupBy { it.sourceKey to it.vodId }.values.map { episodes ->
        DownloadSeries(episodes.sortedWith(compareBy({ it.playFlag }, { it.episodeIndex })))
    }

internal val DownloadTaskEntity.episodeLabel: String
    get() = episodeName.ifBlank { "第${episodeIndex + 1}集" }

internal fun DownloadTaskEntity.fullLabel(): String =
    "《$vodName》 · $episodeLabel · $sourceName / ${playFlag.ifBlank { "默认线路" }}"

// 选择与确认保留完整的不可变记录。即使相同 taskId 重新入队，也不能替代原来选中的那一集。
internal fun Set<DownloadTaskEntity>.toggleDownloads(targets: List<DownloadTaskEntity>): Set<DownloadTaskEntity> {
    val episodes = targets.filter { it.status == DownloadTaskEntity.STATUS_COMPLETED }
    return if (containsAll(episodes)) this - episodes.toSet() else this + episodes
}

/** 直链按剩余字节估算；HLS 无 Content-Length 时用已完成分片的平均大小。 */
internal fun DownloadTaskEntity.remainingTime(): String? {
    if (status != DownloadTaskEntity.STATUS_DOWNLOADING || speedBytesPerSec <= 0 || downloadedBytes < 0) return null
    val remaining = when {
        totalBytes > 0 -> (totalBytes - downloadedBytes).toDouble()
        completedSegments > 0 && totalSegments > completedSegments ->
            downloadedBytes.toDouble() / completedSegments * (totalSegments - completedSegments)
        else -> return null
    }
    if (remaining <= 0) return null
    val seconds = ceil(remaining / speedBytesPerSec).toLong()
    return when {
        seconds < 60 -> "$seconds 秒"
        seconds < 3600 -> "${seconds / 60} 分" + if (seconds % 60 == 0L) "" else " ${seconds % 60} 秒"
        else -> "${seconds / 3600} 小时" + if (seconds / 60 % 60 == 0L) "" else " ${seconds / 60 % 60} 分"
    }
}
