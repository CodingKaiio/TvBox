package com.quick.tvbox.player.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.TrafficStats
import android.os.Looper
import androidx.compose.runtime.Immutable
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.base.App
import com.quick.tvbox.player.exo.ExoTrackNameProvider
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.PlayerHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

@Immutable
data class ExoTrackOption(
    val id: String,
    val label: String,
    val language: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val selected: Boolean
)

@Immutable
data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isPrepared: Boolean = false,
    val isEnded: Boolean = false,
    val errorMsg: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val speed: Float = 1.0f,
    val isTempBoostSpeed: Boolean = false,
    val scaleMode: Int = 0,
    val title: String = "",
    val currentUrl: String = "",
    val statusTip: String? = null,
    val isResolving: Boolean = false,
    val audioTracks: List<ExoTrackOption> = emptyList(),
    val textTracks: List<ExoTrackOption> = emptyList(),
    val internalCueText: String = "",
    val hasDanmu: Boolean = false,
    val danmuUrl: String = ""
)

/**
 * 全局共享的纯 Media3 ExoPlayer 引擎：
 * - 支持详情页小窗与全屏点播页共享同一 ExoPlayer 实例，切换时零黑屏、零重新缓冲；
 * - 内置 NextLib FFmpeg 软解音轨/视频渲染器切换、SOCKS 代理重试、容器格式回退、多音轨/内嵌字幕切换与实时网速统计。
 */
@SuppressLint("UnsafeOptInUsageError")
class ExoPlayerEngine(context: Context) {

    companion object {
        @Volatile
        private var sharedInstance: ExoPlayerEngine? = null

        @JvmStatic
        fun getShared(context: Context = App.getInstance()): ExoPlayerEngine {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: ExoPlayerEngine(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }
    }

    private val appContext = context.applicationContext
    private var exoPlayer: ExoPlayer? = null
    private var trackSelector: DefaultTrackSelector? = null
    private var trackNameProvider: ExoTrackNameProvider? = null

    private var activeRendererConfig: Pair<Int, Int>? = null
    private var currentHeaders: Map<String, String>? = null
    private var retriedCount: Int = 0
    private var savedNormalSpeed: Float = 1.0f
    private var initialSeekPositionMs: Long = 0L
    private var appliedInitialSeek: Boolean = false

    private var lastRxBytes: Long = 0L
    private var lastRxTimestampMs: Long = 0L

    private val _uiState = MutableStateFlow(
        PlayerUiState(scaleMode = Hawk.get(HawkConfig.PLAY_SCALE, 0))
    )
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    var onCompletionCallback: (() -> Unit)? = null
    var onErrorRetryCallback: ((Int, String) -> Boolean)? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _uiState.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { it.copy(isBuffering = true, errorMsg = null) }
                }
                Player.STATE_READY -> {
                    val p = exoPlayer
                    if (!appliedInitialSeek && initialSeekPositionMs > 0 && p != null) {
                        val dur = p.duration
                        if (dur <= 0 || initialSeekPositionMs < dur - 2000L) {
                            p.seekTo(initialSeekPositionMs)
                        }
                        appliedInitialSeek = true
                    } else {
                        appliedInitialSeek = true
                    }
                    _uiState.update {
                        it.copy(
                            isBuffering = false,
                            isPrepared = true,
                            isEnded = false,
                            isResolving = false,
                            statusTip = null,
                            errorMsg = null,
                            isPlaying = p?.playWhenReady == true
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    _uiState.update { it.copy(isBuffering = false, isPlaying = false, isEnded = true) }
                    onCompletionCallback?.invoke()
                }
                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update {
                    it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height)
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshTracks(tracks)
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.firstOrNull()?.text?.toString().orEmpty()
            _uiState.update { it.copy(internalCueText = text) }
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlaybackError(error)
        }
    }

    fun getOrCreatePlayer(): ExoPlayer {
        val desiredConfig = HawkUtils.getExoRenderer() to HawkUtils.getExoRendererMode()
        val existing = exoPlayer
        if (existing != null && activeRendererConfig == desiredConfig) {
            return existing
        }
        existing?.removeListener(listener)
        existing?.release()

        val renderersFactory = HawkUtils.createExoRendererActualValue(appContext).apply {
            setExtensionRendererMode(HawkUtils.getExoRendererModeActualValue())
        }
        val selector = DefaultTrackSelector(appContext).apply {
            parameters = buildUponParameters()
                .setPreferredTextLanguage(Locale.getDefault().isO3Language)
                .setTunnelingEnabled(false)
                .build()
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 60_000, 2_000, 4_000)
            .build()

        val player = ExoPlayer.Builder(appContext)
            .setLooper(Looper.getMainLooper())
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(selector)
            .setLoadControl(loadControl)
            .build()
        player.addListener(listener)

        exoPlayer = player
        trackSelector = selector
        activeRendererConfig = desiredConfig
        if (trackNameProvider == null) {
            trackNameProvider = ExoTrackNameProvider(appContext.resources)
        }
        return player
    }

    val playerOrNull: ExoPlayer?
        get() = exoPlayer

    fun setResolvingStatus(tip: String, title: String? = null) {
        _uiState.update {
            it.copy(
                isResolving = true,
                statusTip = tip,
                errorMsg = null,
                isEnded = false,
                title = title ?: it.title
            )
        }
    }

    fun setErrorStatus(msg: String) {
        _uiState.update {
            it.copy(
                isResolving = false,
                isBuffering = false,
                statusTip = null,
                errorMsg = msg
            )
        }
    }

    fun setTitle(title: String) {
        _uiState.update { it.copy(title = title) }
    }

    fun setDanmaku(danmuUrl: String?) {
        val url = danmuUrl?.trim().orEmpty()
        _uiState.update {
            it.copy(hasDanmu = url.isNotEmpty(), danmuUrl = url)
        }
    }

    fun playMedia(
        url: String,
        headers: Map<String, String>? = null,
        startPositionMs: Long = 0L,
        speed: Float = savedNormalSpeed,
        useCache: Boolean = HawkUtils.getIJKCache()
    ) {
        val player = getOrCreatePlayer()
        currentHeaders = headers
        retriedCount = 0
        initialSeekPositionMs = startPositionMs.coerceAtLeast(0L)
        appliedInitialSeek = initialSeekPositionMs == 0L
        savedNormalSpeed = speed

        _uiState.update {
            it.copy(
                currentUrl = url,
                isBuffering = true,
                isPrepared = false,
                isEnded = false,
                isResolving = false,
                statusTip = null,
                errorMsg = null,
                speed = speed,
                isTempBoostSpeed = false,
                internalCueText = ""
            )
        }

        val source = MediaCacheManager.createMediaSource(
            context = appContext,
            rawUrl = url,
            headers = headers,
            useCache = useCache
        )
        player.stop()
        player.clearMediaItems()
        player.playbackParameters = PlaybackParameters(speed)
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val url = _uiState.value.currentUrl
        if (url.isEmpty()) {
            setErrorStatus(PlayerHelper.getRootCauseMessage(error))
            return
        }
        val player = exoPlayer ?: return

        val proxyConfig = Hawk.get(HawkConfig.PROXY_SERVER, "").trim()
        if (proxyConfig.isEmpty()) {
            if (retriedCount == 0) {
                retriedCount = 1
                val fallbackSource = MediaCacheManager.createMediaSource(
                    context = appContext,
                    rawUrl = url,
                    headers = currentHeaders,
                    useCache = false,
                    lastErrorCode = error.errorCode
                )
                player.setMediaSource(fallbackSource)
                player.prepare()
                player.playWhenReady = true
                return
            }
        } else {
            val proxies = proxyConfig.split(Regex("[\\s,;，]+")).filter { it.contains(":") }
            if (retriedCount < proxies.size) {
                val parts = proxies[retriedCount].split(":")
                val host = parts[0]
                val port = parts.getOrNull(1)?.toIntOrNull()
                retriedCount++
                if (host.isNotEmpty() && port != null) {
                    val proxySource = MediaCacheManager.createMediaSource(
                        context = appContext,
                        rawUrl = url,
                        headers = currentHeaders,
                        useCache = false,
                        socksProxy = host to port,
                        lastErrorCode = error.errorCode
                    )
                    player.setMediaSource(proxySource)
                    player.prepare()
                    player.playWhenReady = true
                    return
                }
            }
        }

        val rootMsg = PlayerHelper.getRootCauseMessage(error)
        val handledByResolver = onErrorRetryCallback?.invoke(error.errorCode, rootMsg) == true
        if (!handledByResolver) {
            setErrorStatus("播放出错：$rootMsg")
        }
    }

    private fun refreshTracks(tracks: Tracks) {
        val provider = trackNameProvider ?: ExoTrackNameProvider(appContext.resources).also {
            trackNameProvider = it
        }
        val audios = mutableListOf<ExoTrackOption>()
        val texts = mutableListOf<ExoTrackOption>()

        tracks.groups.forEachIndexed { groupIdx, group ->
            val mediaTrackGroup = group.mediaTrackGroup
            for (trackIdx in 0 until group.length) {
                val format = group.getTrackFormat(trackIdx)
                val selected = group.isTrackSelected(trackIdx)
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> {
                        val codecSuffix = if (!format.codecs.isNullOrEmpty()) " [${format.codecs}]" else ""
                        val name = "${audios.size + 1}: ${provider.getTrackName(format)}$codecSuffix"
                        audios.add(
                            ExoTrackOption(
                                id = format.id ?: "${groupIdx}_$trackIdx",
                                label = name,
                                language = format.language.orEmpty(),
                                groupIndex = groupIdx,
                                trackIndex = trackIdx,
                                selected = selected
                            )
                        )
                    }
                    C.TRACK_TYPE_TEXT -> {
                        val name = "${texts.size + 1}: ${provider.getTrackName(format)}"
                        texts.add(
                            ExoTrackOption(
                                id = format.id ?: "${groupIdx}_$trackIdx",
                                label = name,
                                language = format.language.orEmpty(),
                                groupIndex = groupIdx,
                                trackIndex = trackIdx,
                                selected = selected
                            )
                        )
                    }
                }
            }
        }
        _uiState.update { it.copy(audioTracks = audios, textTracks = texts) }
    }

    fun selectTrack(option: ExoTrackOption, trackType: Int) {
        val player = exoPlayer ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        val params = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(trackType, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        player.trackSelectionParameters = params
    }

    fun disableTextTracks() {
        val player = exoPlayer ?: return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        _uiState.update { it.copy(internalCueText = "") }
    }

    fun play() {
        exoPlayer?.playWhenReady = true
    }

    fun pause() {
        exoPlayer?.playWhenReady = false
    }

    fun togglePlayPause() {
        val p = exoPlayer ?: return
        if (p.playbackState == Player.STATE_ENDED) {
            p.seekTo(0)
            p.playWhenReady = true
        } else {
            p.playWhenReady = !p.playWhenReady
        }
    }

    fun seekTo(positionMs: Long) {
        val p = exoPlayer ?: return
        val dur = p.duration
        val target = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        p.seekTo(target)
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        savedNormalSpeed = clamped
        exoPlayer?.playbackParameters = PlaybackParameters(clamped)
        _uiState.update { it.copy(speed = clamped, isTempBoostSpeed = false) }
    }

    fun setTempSpeedBoost(enabled: Boolean) {
        val target = if (enabled) 2.0f else savedNormalSpeed
        exoPlayer?.playbackParameters = PlaybackParameters(target)
        _uiState.update { it.copy(speed = target, isTempBoostSpeed = enabled) }
    }

    fun setScaleMode(mode: Int) {
        val validMode = mode.coerceIn(0, 5)
        Hawk.put(HawkConfig.PLAY_SCALE, validMode)
        _uiState.update { it.copy(scaleMode = validMode) }
    }

    fun cycleRendererAndReload() {
        val pos = getCurrentPosition()
        val url = _uiState.value.currentUrl
        HawkUtils.nextExoRenderer()
        if (url.isNotEmpty()) {
            playMedia(url, currentHeaders, startPositionMs = pos, speed = savedNormalSpeed)
        }
    }

    fun getCurrentPosition(): Long = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L

    fun getDuration(): Long = exoPlayer?.duration?.takeIf { it > 0 } ?: 0L

    fun getBufferedPosition(): Long = exoPlayer?.bufferedPosition?.coerceAtLeast(0L) ?: 0L

    fun getBufferedPercentage(): Int = exoPlayer?.bufferedPercentage ?: 0

    fun sampleNetSpeedText(): String {
        val uid = appContext.applicationInfo.uid
        val totalRx = TrafficStats.getUidRxBytes(uid)
        if (totalRx == TrafficStats.UNSUPPORTED.toLong()) return "0 KB/s"
        val now = System.currentTimeMillis()
        val elapsed = now - lastRxTimestampMs
        val speedBytesPerSec = if (lastRxTimestampMs > 0 && elapsed > 200) {
            ((totalRx - lastRxBytes).coerceAtLeast(0L) * 1000L) / elapsed
        } else {
            0L
        }
        lastRxBytes = totalRx
        lastRxTimestampMs = now
        return if (speedBytesPerSec >= 1024L * 1024L) {
            String.format(Locale.US, "%.2f MB/s", speedBytesPerSec / (1024f * 1024f))
        } else {
            String.format(Locale.US, "%d KB/s", speedBytesPerSec / 1024L)
        }
    }

    fun stop() {
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        _uiState.update {
            it.copy(
                isPlaying = false,
                isBuffering = false,
                isPrepared = false,
                currentUrl = "",
                internalCueText = "",
                hasDanmu = false,
                danmuUrl = ""
            )
        }
    }

    fun release() {
        exoPlayer?.removeListener(listener)
        exoPlayer?.release()
        exoPlayer = null
        trackSelector = null
        activeRendererConfig = null
    }
}
