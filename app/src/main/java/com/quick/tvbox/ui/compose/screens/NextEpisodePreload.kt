package com.quick.tvbox.ui.compose.screens

import android.content.Context
import androidx.lifecycle.Lifecycle
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.MediaCacheManager
import com.quick.tvbox.player.engine.ResolvedPlayMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun inPreloadWindow(position: Long, duration: Long, buffered: Long, outroSeconds: Int): Boolean {
    val outro = (outroSeconds * 1000L).takeIf { duration > 30_000 && it in 1 until duration } ?: 0L
    val end = duration - outro
    return position >= 2_000 && end - position in 4_000L..30_000L && buffered >= end - 250L
}

/** 只观察正在播放的一代媒体，绝不调用解析器、修改 VodInfo 或预写进度。每集最多尝试一次。 */
internal suspend fun preloadNextEpisode(
    engine: ExoPlayerEngine, owner: VodPlaybackSession, context: Context, lifecycle: Lifecycle,
    info: VodInfo, media: ResolvedPlayMedia, outro: () -> Int
) {
    val flag = info.playFlag ?: return
    val episodes = info.seriesMap?.get(flag) ?: return
    val index = info.getplayIndex()
    val site = info.sourceKey.orEmpty()
    if (episodes.size < 2 || index !in episodes.indices || (info !is OfflinePlaylist && site.isEmpty())) return

    fun ready(): Boolean {
        val state = engine.uiState.value
        return lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && engine.ownsPlayback(owner) &&
            state.currentUrl == media.url && state.isPlaying && state.isPrepared && !state.isBuffering &&
            !state.isEnded && state.errorMsg == null && !state.isTempBoostSpeed && !engine.isSeekingByUser &&
            engine.playerOrNull?.isLoading == false &&
            inPreloadWindow(engine.getCurrentPosition(), engine.getDuration(), engine.getBufferedPosition(), outro())
    }

    try {
        val generation = engine.uiState.first { it.isPlaying || it.errorMsg != null || it.isEnded }.mediaGeneration
        while (engine.ownsPlayback(owner)) {
            val state = engine.uiState.first { it.isPlaying || it.errorMsg != null || it.isEnded || it.mediaGeneration != generation }
            if (state.mediaGeneration != generation || state.errorMsg != null || state.isEnded) return
            delay(1_000)
            val reverse = info.reverseSort
            val next = index + if (reverse) -1 else 1
            if (engine.uiState.value.mediaGeneration != generation) return
            if (next !in episodes.indices || !ready()) continue
            val episode = episodes[next]
            val url = episode.url.orEmpty()
            val request = if (info is OfflinePlaylist) null else EpisodeRequest(site, info.id, flag, next, url, episode.name)
            val cached = (info as? OfflinePlaylist)?.preloadTask(next)
            val source = if (request != null && media.url == episodes[index].url && media.headers.isEmpty() && !media.showParseSelector)
                ApiConfig.get().getSource(site) else null
            val direct = source != null && source.type in 0..1 && source.playerUrl.isNullOrBlank()
            coroutineScope {
                val work = launch(Dispatchers.IO) {
                    val task = cached ?: request?.localTask()
                    ensureActive()
                    if (task != null) {
                        // 只预读入口到系统页缓存；正式切集仍重新验证全部分片，防止用户已删除或替换。
                        val file = OfflineDownloadManager.localEpisodeFile(task, verifySegments = false) ?: return@launch
                        file.inputStream().use { it.read(ByteArray(64 * 1024)) }
                    } else if (direct && AppDataManager.get().downloadTaskDao.observeActiveCount().first() == 0) {
                        MediaCacheManager.preloadNext(context, media.url, url)
                    }
                }
                var position = engine.getCurrentPosition()
                while (work.isActive) {
                    delay(250)
                    val now = engine.getCurrentPosition()
                    if (!ready() || engine.uiState.value.mediaGeneration != generation || reverse != info.reverseSort ||
                        now - position !in 0L..1_500L) work.cancel()
                    position = now
                }
            }
            return
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 预热失败不能打断正在播放的内容，也不触发重试或换源。
    }
}
