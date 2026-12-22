package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.MainActivity
import com.quick.tvbox.bean.ParseBean
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.download.episodeProgressKey
import com.quick.tvbox.player.compose.FullscreenVodPlayerContainer
import com.quick.tvbox.player.compose.rememberEpisodeDownloads
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.player.engine.ResolvedPlayMedia
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.MD5
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI

/** 在切集前固定线路、绝对下标和原始地址；命中本地只换媒体，不换在线进度键和字幕键。 */
internal class EpisodeRequest(
    private val sourceKey: String, private val vodId: String?, private val flag: String, private val index: Int,
    private val url: String, episodeName: String?
) {
    // 下载页的连播列表随增删重排，仍按文件路径续播。
    private val localList = sourceKey.isEmpty() && url.isNotBlank()
    val progressKey = episodeProgressKey(sourceKey, vodId, flag, index, url)
    val subtitleKey = if (localList) "$progressKey-subt" else "$sourceKey-$vodId-$flag-$index-$episodeName-subt"

    // 旧任务键沿用低字节 MD5，预热和正式播放都要核对原字段。仅在 IO 调用。
    fun localTask(getTask: (String) -> DownloadTaskEntity? = { AppDataManager.get().downloadTaskDao.getById(it) }): DownloadTaskEntity? {
        if (sourceKey.isEmpty() || vodId.isNullOrEmpty()) return null
        return getTask(OfflineDownloadManager.buildTaskId(sourceKey, vodId, flag, index))?.takeIf {
            it.sourceKey == sourceKey && it.vodId == vodId && it.playFlag == flag && it.episodeIndex == index
        }
    }

    suspend fun resolve(
        isCurrent: () -> Boolean,
        playLocal: (ResolvedPlayMedia) -> Unit,
        resolveOnline: () -> Unit,
        getTask: (String) -> DownloadTaskEntity? = { AppDataManager.get().downloadTaskDao.getById(it) }
    ) {
        val localUrl = if (sourceKey.isEmpty() || vodId.isNullOrEmpty()) null else withContext(Dispatchers.IO) {
            try {
                val task = localTask(getTask) ?: return@withContext null
                val file = OfflineDownloadManager.localEpisodeFile(task, verifySegments = true) ?: return@withContext null
                URI("file", "", file.absolutePath, null).toASCIIString()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 离线记录或存储不可读不应阻断正常点播。
                null
            }
        }
        if (!isCurrent()) return
        if (localUrl == null) resolveOnline()
        else playLocal(localMedia(localUrl))
    }

    fun localMedia(path: String = url) =
        ResolvedPlayMedia(url = path, progressKey = progressKey, subtitleCacheKey = subtitleKey)

    fun resolveOnline(resolver: PlayUrlResolver) {
        resolver.resolveVodEpisode(sourceKey, flag, url, progressKey, subtitleKey)
    }
}

/** 小窗与独立点播共享相同的请求生命周期；解析中的选集不持有可写进度。 */
internal class VodPlaybackSession(
    private val engine: ExoPlayerEngine,
    private val activity: Activity?,
    private val scope: CoroutineScope,
    private val introSeconds: () -> Int
) {
    var showParseSelector by mutableStateOf(false)
        private set
    var currentParse by mutableStateOf<ParseBean?>(null)
        private set
    var externalSubtitleUrl by mutableStateOf("")
    var subtitleCacheKey by mutableStateOf("")
        private set
    private var playingVod: VodInfo? = null
    private var episodeLookup: Job? = null
    private var preload: Job? = null
    private var outro: () -> Int = { 0 }
    private var localFallback: EpisodeRequest? = null

    private fun cancelEpisode() {
        preload?.cancel()
        preload = null
        episodeLookup?.cancel()
        episodeLookup = null
        localFallback = null
    }

    private val resolver = PlayUrlResolver(
        hostActivityProvider = { activity },
        onStatus = { tip, isError ->
            if (engine.ownsPlayback(this)) {
                if (isError) engine.setErrorStatus(tip) else engine.setResolvingStatus(tip)
            }
        },
        onResolved = ::onResolved
    )

    fun bind(outroSeconds: () -> Int, onCompletion: () -> Unit) {
        outro = outroSeconds
        engine.bindPlayback(
            owner = this,
            onReplaced = {
                cancelEpisode()
                resolver.cancelPending(stopP2P = true)
            },
            onErrorRetry = {
                // 校验后仍可能被用户删掉；本地读取失败只重试一次原在线地址。
                val fallback = localFallback
                if (fallback != null) {
                    localFallback = null
                    engine.stop()
                    fallback.resolveOnline(resolver)
                    true
                } else resolver.tryNextQueuedVideo {
                    engine.stop()
                    engine.setResolvingStatus("正在尝试备用地址...")
                }
            },
            outroSeconds = {
                val info = playingVod
                // 直链和最后一集没有下一集，不在片尾反复触发切集或提前退出全屏。
                if (info == null) 0 else {
                    val next = info.getplayIndex() + if (info.reverseSort) -1 else 1
                    val list = info.seriesMap?.get(info.playFlag).orEmpty()
                    if (next in list.indices) outroSeconds() else 0
                }
            },
            onCompletion = onCompletion
        )
    }

    private fun onResolved(media: ResolvedPlayMedia) {
        if (!engine.ownsPlayback(this)) return
        showParseSelector = media.showParseSelector
        currentParse = media.currentParse
        if (media.subtitleUrl.isNotEmpty()) externalSubtitleUrl = media.subtitleUrl
        val playerType = Hawk.get(HawkConfig.PLAY_TYPE, 2)
        if (playerType >= 10 && activity != null) {
            engine.stop()
            val launched = PlayUrlResolver.launchExternalPlayer(
                activity, playerType, media.url, engine.uiState.value.title, externalSubtitleUrl, media.headers
            )
            if (!launched) engine.setErrorStatus("无法启动外部播放器")
        } else {
            playInternal(media)
        }
    }

    private fun playInternal(media: ResolvedPlayMedia) {
        preload?.cancel()
        engine.playResolved(this, media, introSeconds()) {
            (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false ||
                Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 1
        }
        val info = playingVod ?: return
        val host = activity ?: return
        if (host !is LifecycleOwner) return
        preload = scope.launch {
            preloadNextEpisode(engine, this@VodPlaybackSession, host.applicationContext, host.lifecycle, info, media, outro)
        }
    }

    /** 校验期间保留正在播放的文件，用户点选优先于恰好到达的片尾连播。 */
    fun selectOffline(
        playlist: OfflinePlaylist, position: Int, step: Int, automatic: Boolean, onUnavailable: () -> Unit
    ) {
        if (!engine.ownsPlayback(this) || (automatic && episodeLookup?.isActive == true)) return
        cancelEpisode()
        val generation = engine.uiState.value.mediaGeneration
        episodeLookup = scope.launch {
            val target = playlist.playablePosition(position, step)
            if (!engine.ownsPlayback(this@VodPlaybackSession) || engine.uiState.value.mediaGeneration != generation) return@launch
            episodeLookup = null
            if (target == null) {
                if (!automatic) onUnavailable()
                return@launch
            }
            playlist.select(target)
            playEpisode("", playlist, playlist.playFlag, target, resetProgress = false)
        }
    }

    fun playEpisode(sourceKey: String, info: VodInfo, flag: String, index: Int, resetProgress: Boolean) {
        if (!engine.ownsPlayback(this)) return
        val ep = info.seriesMap?.get(flag)?.getOrNull(index) ?: return
        val request = EpisodeRequest(sourceKey, info.id, flag, index, ep.url.orEmpty(), ep.name)
        cancelEpisode()
        // 等待 Room 期间也要立即撤销上一集的嗅探、备用地址和回调，不改写全局代理。
        resolver.cancelPending(stopP2P = false)
        engine.stop()
        val generation = engine.uiState.value.mediaGeneration
        if (resetProgress) engine.clearProgress(request.progressKey)
        playingVod = info
        showParseSelector = false
        currentParse = null
        externalSubtitleUrl = ""
        subtitleCacheKey = request.subtitleKey
        val name = ep.name ?: "第${index + 1}集"
        engine.setResolvingStatus("正在解析 $name...", "${info.name} : $name")
        if (info is OfflinePlaylist) {
            // 下载页入口及每次切集都已在 IO 校验，不送往在线解析或第三方播放器。
            playInternal(request.localMedia())
            return
        }
        episodeLookup = scope.launch {
            request.resolve(
                isCurrent = { engine.ownsPlayback(this@VodPlaybackSession) && engine.uiState.value.mediaGeneration == generation },
                playLocal = { media ->
                    localFallback = request
                    // 应用私有目录的 file:// 不能直接交给第三方播放器。
                    playInternal(media)
                },
                resolveOnline = { request.resolveOnline(resolver) }
            )
        }
    }

    fun playDirect(url: String, title: String?, headers: Map<String, String>?, subtitle: String, resetProgress: Boolean = false) {
        if (!engine.ownsPlayback(this)) return
        cancelEpisode()
        playingVod = null
        val key = "direct_" + MD5.string2MD5(url)
        engine.stop()
        if (resetProgress) engine.clearProgress(key)
        externalSubtitleUrl = subtitle
        engine.setResolvingStatus("正在连接媒体流...", title ?: url.substringAfterLast('/'))
        resolver.resolveDirectUrl(url, headers, subtitle, key)
    }

    fun switchParse(parse: ParseBean) {
        if (!engine.ownsPlayback(this) || !showParseSelector) return
        cancelEpisode()
        engine.stop()
        resolver.switchParseBean(parse)
    }

    fun stop() {
        cancelEpisode()
        if (!engine.ownsPlayback(this)) return
        engine.stop()
        resolver.cancelPending(stopP2P = true)
        playingVod = null
        showParseSelector = false
        currentParse = null
        externalSubtitleUrl = ""
        subtitleCacheKey = ""
    }

    fun release() {
        cancelEpisode()
        resolver.release(stopP2P = engine.unbindPlayback(this))
    }
}

/**
 * 独立全屏点播播放页（用于关闭「窗口预览」时的选集播放、远程直链推送播放、网盘音视频播放）：
 * 与 DetailScreen 全屏态复用同一套 ExoPlayerEngine + PlayUrlResolver + FullscreenVodPlayerContainer。
 */
@Composable
fun VodPlayScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val engine = remember { ExoPlayerEngine.getShared(context) }

    val sessionVod = remember { NavSessionStore.activeVodInfo }
    val sessionSourceKey = remember { NavSessionStore.activeSourceKey }
    val directUrl = remember { NavSessionStore.directPlayUrl }
    val directTitle = remember { NavSessionStore.directPlayTitle }
    val directHeaders = remember { NavSessionStore.directPlayHeaders }
    val directSubtitle = remember { NavSessionStore.directPlaySubtitle }

    var skipIntroSec by remember {
        val st = try { JSONObject(sessionVod?.playerCfg.orEmpty()).optInt("st", 0) } catch (_: Throwable) { 0 }
        mutableIntStateOf(st)
    }
    var skipOutroSec by remember {
        val et = try { JSONObject(sessionVod?.playerCfg.orEmpty()).optInt("et", 0) } catch (_: Throwable) { 0 }
        mutableIntStateOf(et)
    }

    val playback = remember(engine, activity) { VodPlaybackSession(engine, activity, scope) { skipIntroSec } }

    fun playCurrentSessionEpisode(resetProgress: Boolean = false) {
        val info = sessionVod ?: return
        val flag = info.playFlag ?: info.seriesFlags?.firstOrNull()?.name.orEmpty()
        val list = info.seriesMap?.get(flag).orEmpty()
        val globalIdx = if (info is OfflinePlaylist) info.getplayIndex()
            else info.getplayIndex().coerceIn(0, (list.size - 1).coerceAtLeast(0))
        val ep = list.getOrNull(globalIdx) ?: return

        info.playFlag = flag
        info.playNote = ep.name ?: "第${globalIdx + 1}集"
        if (sessionSourceKey.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                RoomDataManger.insertVodRecord(sessionSourceKey, info)
            }
        }

        playback.playEpisode(sessionSourceKey, info, flag, globalIdx, resetProgress)
    }

    fun stepEpisode(step: Int, automatic: Boolean = false) {
        val info = sessionVod ?: return
        if (info is OfflinePlaylist) {
            playback.selectOffline(info, info.getplayIndex(), step, automatic) {
                Toast.makeText(context, if (step > 0) "没有可播放的下一集" else "没有可播放的上一集", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val delta = if (info.reverseSort) -step else step
        val flag = info.playFlag.orEmpty()
        val list = info.seriesMap?.get(flag).orEmpty()
        val next = info.getplayIndex() + delta
        if (next !in list.indices) {
            Toast.makeText(context, if (delta > 0) "已经是最后一集了" else "已经是第一集了", Toast.LENGTH_SHORT).show()
            return
        }
        info.playGroupCount = 20
        info.playGroup = next / 20
        info.playIndex = next % 20
        playCurrentSessionEpisode()
    }

    DisposableEffect(activity) {
        MainActivity.setLandscapeFullscreen(activity, true)
        onDispose {
            MainActivity.setLandscapeFullscreen(activity, false)
        }
    }

    DisposableEffect(playback) {
        playback.bind(outroSeconds = { skipOutroSec }) {
            stepEpisode(1, automatic = true)
        }
        onDispose { playback.release() }
    }

    LaunchedEffect(playback) {
        if (!directUrl.isNullOrEmpty()) {
            playback.playDirect(directUrl, directTitle, directHeaders, directSubtitle.orEmpty())
        } else if (sessionVod != null) {
            playCurrentSessionEpisode()
        }
    }

    FullscreenVodPlayerContainer(
        engine = engine,
        vodInfo = sessionVod,
        offlinePlaylist = sessionVod is OfflinePlaylist,
        downloads = rememberEpisodeDownloads(sessionSourceKey, sessionVod?.id),
        showParseSelector = playback.showParseSelector,
        currentParse = playback.currentParse,
        externalSubtitlePath = playback.externalSubtitleUrl,
        subtitleCacheKey = playback.subtitleCacheKey,
        skipIntroSec = skipIntroSec,
        skipOutroSec = skipOutroSec,
        onSelectEpisode = { flag, globalIdx ->
            if (sessionVod is OfflinePlaylist) {
                playback.selectOffline(sessionVod, globalIdx, step = 0, automatic = false) {
                    Toast.makeText(context, "本集缓存不完整，请重新下载", Toast.LENGTH_SHORT).show()
                }
            } else sessionVod?.let { info ->
                info.playFlag = flag
                info.playGroupCount = 20
                info.playGroup = globalIdx / 20
                info.playIndex = globalIdx % 20
                playCurrentSessionEpisode()
            }
        },
        onReverseOrder = { reverse ->
            sessionVod?.let { info ->
                info.reverseSort = reverse
                if (sessionSourceKey.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) { RoomDataManger.insertVodRecord(sessionSourceKey, info) }
                }
            }
        },
        onPlayNext = { stepEpisode(1) },
        onPlayPrev = { stepEpisode(-1) },
        onReplay = {
            if (!directUrl.isNullOrEmpty()) {
                playback.playDirect(directUrl, directTitle, directHeaders, playback.externalSubtitleUrl, resetProgress = true)
            } else {
                playCurrentSessionEpisode(resetProgress = true)
            }
        },
        onSwitchParse = playback::switchParse,
        onExternalSubtitleSelected = { path -> playback.externalSubtitleUrl = path },
        onUpdateSkipConfig = { intro, outro ->
            skipIntroSec = intro
            skipOutroSec = outro
            sessionVod?.let { info ->
                val cfg = try { JSONObject(info.playerCfg) } catch (_: Throwable) { JSONObject() }
                cfg.put("st", intro)
                cfg.put("et", outro)
                info.playerCfg = cfg.toString()
                if (sessionSourceKey.isNotEmpty()) {
                    scope.launch(Dispatchers.IO) {
                        RoomDataManger.insertVodRecord(sessionSourceKey, info)
                    }
                }
            }
        },
        onExitFullscreen = onBack
    )
}
