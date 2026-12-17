package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.net.Uri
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
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.player.compose.FullscreenVodPlayerContainer
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.player.engine.ResolvedPlayMedia
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.MD5
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/** 小窗与独立点播共享相同的请求生命周期；解析中的选集不持有可写进度。 */
internal class VodPlaybackSession(
    private val engine: ExoPlayerEngine,
    private val activity: Activity?,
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
        engine.bindPlayback(
            owner = this,
            onReplaced = { resolver.cancelPending(stopP2P = true) },
            onErrorRetry = {
                resolver.tryNextQueuedVideo {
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
            engine.playResolved(this, media, introSeconds()) {
                (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false ||
                    Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 1
            }
        }
    }

    fun playEpisode(sourceKey: String, info: VodInfo, flag: String, index: Int, resetProgress: Boolean) {
        if (!engine.ownsPlayback(this)) return
        val ep = info.seriesMap?.get(flag)?.getOrNull(index) ?: return
        val url = ep.url.orEmpty()
        // 离线列表会因下载、删除而重排；本地媒体按文件本身续播，不复用列表下标。
        val local = sourceKey.isEmpty() && url.isNotBlank()
        val key = if (local) "local_${Uri.encode(url)}" else "$sourceKey${info.id}$flag$index"
        engine.stop()
        if (resetProgress) engine.clearProgress(key)
        playingVod = info
        showParseSelector = false
        currentParse = null
        externalSubtitleUrl = ""
        subtitleCacheKey = if (local) "$key-subt" else "$sourceKey-${info.id}-$flag-$index-${ep.name}-subt"
        val name = ep.name ?: "第${index + 1}集"
        engine.setResolvingStatus("正在解析 $name...", "${info.name} : $name")
        resolver.resolveVodEpisode(sourceKey, flag, url, key, subtitleCacheKey)
    }

    fun playDirect(url: String, title: String?, headers: Map<String, String>?, subtitle: String, resetProgress: Boolean = false) {
        if (!engine.ownsPlayback(this)) return
        val key = "direct_" + MD5.string2MD5(url)
        engine.stop()
        if (resetProgress) engine.clearProgress(key)
        externalSubtitleUrl = subtitle
        engine.setResolvingStatus("正在连接媒体流...", title ?: url.substringAfterLast('/'))
        resolver.resolveDirectUrl(url, headers, subtitle, key)
    }

    fun switchParse(parse: ParseBean) {
        if (!engine.ownsPlayback(this) || !showParseSelector) return
        engine.stop()
        resolver.switchParseBean(parse)
    }

    fun stop() {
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

    val playback = remember(engine, activity) { VodPlaybackSession(engine, activity) { skipIntroSec } }

    fun playCurrentSessionEpisode(resetProgress: Boolean = false) {
        val info = sessionVod ?: return
        val flag = info.playFlag ?: info.seriesFlags?.firstOrNull()?.name.orEmpty()
        val list = info.seriesMap?.get(flag).orEmpty()
        val globalIdx = info.getplayIndex().coerceIn(0, (list.size - 1).coerceAtLeast(0))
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

    fun stepEpisode(delta: Int) {
        val info = sessionVod ?: return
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
            if (sessionVod != null) {
                stepEpisode(if (sessionVod.reverseSort) -1 else 1)
            }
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
        showParseSelector = playback.showParseSelector,
        currentParse = playback.currentParse,
        externalSubtitlePath = playback.externalSubtitleUrl,
        subtitleCacheKey = playback.subtitleCacheKey,
        skipIntroSec = skipIntroSec,
        skipOutroSec = skipOutroSec,
        isEmbeddedInDetail = false,
        onSelectEpisode = { flag, globalIdx ->
            sessionVod?.let { info ->
                info.playFlag = flag
                info.playGroupCount = 20
                info.playGroup = globalIdx / 20
                info.playIndex = globalIdx % 20
                playCurrentSessionEpisode()
            }
        },
        onPlayNext = { stepEpisode(if (sessionVod?.reverseSort == true) -1 else 1) },
        onPlayPrev = { stepEpisode(if (sessionVod?.reverseSort == true) 1 else -1) },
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
