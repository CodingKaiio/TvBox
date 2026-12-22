package com.quick.tvbox.ui.compose.screens

import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.download.OfflineDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 只在内存中传递下载页选中的一条线路。列表位置与原集号不同，续播键始终使用文件路径。 */
internal class OfflinePlaylist private constructor(
    private val entries: List<DownloadTaskEntity>, start: Int
) : VodInfo() {
    init {
        val selected = entries[start]
        id = "offline_${selected.sourceKey}_${selected.vodId}"
        name = selected.vodName
        pic = selected.vodPic
        sourceKey = ""
        val flag = selected.playFlag.ifBlank { "离线缓存" }
        playFlag = flag
        seriesFlags = arrayListOf(VodInfo.VodSeriesFlag(flag))
        seriesMap = linkedMapOf(flag to entries.map { VodInfo.VodSeries(it.episodeName, it.localPlayPath) })
        playGroupCount = 20
        select(start)
    }

    fun select(position: Int) {
        playNote = entries[position].episodeName
        playGroup = position / playGroupCount
        playIndex = position % playGroupCount
    }

    fun preloadTask(position: Int): DownloadTaskEntity? = entries.getOrNull(position)

    /** 点选只校验目标；手动前后切集和自动连播都跳过已丢失的文件，不循环。 */
    suspend fun playablePosition(position: Int, step: Int): Int? {
        if (position !in entries.indices || step !in -1..1) return null
        val direction = if (reverseSort) -step else step
        return withContext(Dispatchers.IO) {
            var candidate = position + direction
            while (candidate in entries.indices) {
                ensureActive()
                if (OfflineDownloadManager.hasLocalEpisode(entries[candidate], verifySegments = true)) {
                    return@withContext candidate
                }
                if (direction == 0) break
                candidate += direction
            }
            null
        }
    }

    companion object {
        suspend fun create(tasks: List<DownloadTaskEntity>, selected: DownloadTaskEntity): OfflinePlaylist? =
            withContext(Dispatchers.IO) {
                if (!selected.isCompleted) return@withContext null
                // 非目标集只查入口，不在打开长剧时遍历全部 HLS 分片。
                val entries = tasks.filter {
                    ensureActive()
                    it.sourceKey == selected.sourceKey && it.vodId == selected.vodId &&
                        it.playFlag == selected.playFlag && it.episodeIndex >= 0 && it.isCompleted &&
                        OfflineDownloadManager.hasLocalEpisode(it, verifySegments = it.taskId == selected.taskId)
                }.sortedBy { it.episodeIndex }
                val start = entries.indexOfFirst {
                    it.taskId == selected.taskId && it.episodeIndex == selected.episodeIndex && it.localPlayPath == selected.localPlayPath
                }
                if (start < 0) null else OfflinePlaylist(entries, start)
            }
    }
}
