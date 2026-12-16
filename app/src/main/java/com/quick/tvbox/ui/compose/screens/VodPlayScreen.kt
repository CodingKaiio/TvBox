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
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.MainActivity
import com.quick.tvbox.bean.ParseBean
import com.quick.tvbox.cache.CacheManager
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.player.compose.FullscreenVodPlayerContainer
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.MD5
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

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

    var showParseSelector by remember { mutableStateOf(false) }
    var currentParseBean by remember { mutableStateOf<ParseBean?>(null) }
    var externalSubtitleUrl by remember { mutableStateOf(directSubtitle.orEmpty()) }
    var currentSubtitleCacheKey by remember { mutableStateOf("") }
    var currentProgressKey by remember { mutableStateOf("") }

    var skipIntroSec by remember {
        val st = try { JSONObject(sessionVod?.playerCfg.orEmpty()).optInt("st", 0) } catch (_: Throwable) { 0 }
        mutableIntStateOf(st)
    }
    var skipOutroSec by remember {
        val et = try { JSONObject(sessionVod?.playerCfg.orEmpty()).optInt("et", 0) } catch (_: Throwable) { 0 }
        mutableIntStateOf(et)
    }

    val resolver = remember {
        PlayUrlResolver(
            hostActivityProvider = { activity },
            onStatus = { tip, isErr ->
                if (isErr) engine.setErrorStatus(tip) else engine.setResolvingStatus(tip)
            },
            onResolved = { media ->
                showParseSelector = media.showParseSelector
                currentParseBean = media.currentParse
                if (media.subtitleUrl.isNotEmpty()) externalSubtitleUrl = media.subtitleUrl
                engine.setDanmaku(media.danmakuUrl)

                val savedPos = if (currentProgressKey.isNotEmpty()) {
                    (CacheManager.getCache(MD5.string2MD5(currentProgressKey)) as? Long) ?: 0L
                } else 0L
                val startPos = maxOf(savedPos, skipIntroSec * 1000L)

                val preferredPlayType = Hawk.get(HawkConfig.PLAY_TYPE, 2)
                if (preferredPlayType >= 10 && activity != null) {
                    PlayUrlResolver.launchExternalPlayer(
                        activity = activity,
                        playerType = preferredPlayType,
                        url = media.url,
                        title = engine.uiState.value.title,
                        subtitleUrl = externalSubtitleUrl,
                        headers = media.headers
                    )
                } else {
                    engine.playMedia(
                        url = media.url,
                        headers = media.headers,
                        startPositionMs = startPos
                    )
                }
            }
        )
    }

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

        val pKey = "$sessionSourceKey${info.id}$flag$globalIdx"
        val sKey = "$sessionSourceKey-${info.id}-$flag-$globalIdx-${ep.name}-subt"
        currentProgressKey = pKey
        currentSubtitleCacheKey = sKey
        if (resetProgress) {
            CacheManager.delete(MD5.string2MD5(pKey), 0L)
        }
        val title = "${info.name} : ${ep.name ?: ""}"
        engine.setTitle(title)
        engine.setResolvingStatus("正在解析 ${ep.name ?: ""}...", title)
        resolver.resolveVodEpisode(
            sourceKey = sessionSourceKey,
            playFlag = flag,
            episodeUrl = ep.url.orEmpty(),
            progressKey = pKey,
            subtitleCacheKey = sKey
        )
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

    DisposableEffect(resolver) {
        engine.onErrorRetryCallback = { _, _ -> resolver.tryNextQueuedVideo() }
        engine.onCompletionCallback = {
            if (sessionVod != null) {
                stepEpisode(if (sessionVod.reverseSort) -1 else 1)
            }
        }
        onDispose {
            resolver.release()
            if (Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) != 1) {
                engine.stop()
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!directUrl.isNullOrEmpty()) {
            val pKey = "direct_" + MD5.string2MD5(directUrl)
            currentProgressKey = pKey
            val title = directTitle ?: directUrl.substringAfterLast('/')
            engine.setTitle(title)
            engine.setResolvingStatus("正在连接媒体流...", title)
            resolver.resolveDirectUrl(
                rawUrl = directUrl,
                headers = directHeaders,
                subtitleUrl = directSubtitle.orEmpty()
            )
        } else if (sessionVod != null) {
            playCurrentSessionEpisode()
        }
    }

    LaunchedEffect(currentProgressKey) {
        if (currentProgressKey.isEmpty()) return@LaunchedEffect
        while (isActive) {
            delay(3000L)
            val pos = engine.getCurrentPosition()
            val dur = engine.getDuration()
            if (pos > 2000L && dur > 5000L) {
                CacheManager.save(MD5.string2MD5(currentProgressKey), pos)
            }
        }
    }

    FullscreenVodPlayerContainer(
        engine = engine,
        vodInfo = sessionVod,
        showParseSelector = showParseSelector,
        currentParse = currentParseBean,
        externalSubtitlePath = externalSubtitleUrl,
        subtitleCacheKey = currentSubtitleCacheKey,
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
                CacheManager.delete(MD5.string2MD5(currentProgressKey), 0L)
                resolver.resolveDirectUrl(directUrl, directHeaders, externalSubtitleUrl)
            } else {
                playCurrentSessionEpisode(resetProgress = true)
            }
        },
        onSwitchParse = { pb -> resolver.switchParseBean(pb) },
        onExternalSubtitleSelected = { path -> externalSubtitleUrl = path },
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
