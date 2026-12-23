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
import com.quick.tvbox.cache.CacheManager
import com.quick.tvbox.download.PlaybackPriority
import com.quick.tvbox.download.playbackBudget
import com.quick.tvbox.download.watchedKey
import com.quick.tvbox.player.exo.ExoTrackNameProvider
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.LOG
import com.quick.tvbox.util.MD5
import com.quick.tvbox.util.PlayerHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val mediaGeneration: Long = 0L,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isPrepared: Boolean = false,
    val isEnded: Boolean = false,
    val errorMsg: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val liveQuality: LiveQuality? = null,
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

    private class PlaybackBinding(
        val owner: Any,
        val onErrorRetry: () -> Boolean,
        val onReplaced: (() -> Unit)?,
        val outroSeconds: () -> Int,
        val onCompletion: (() -> Unit)?
    )

    private var binding: PlaybackBinding? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // 进度快照在播放器线程采集，Room 读、写、清除串行执行，快速切回同集也按提交顺序续播。
    private val progressIo = Dispatchers.IO.limitedParallelism(1)
    private var pendingLoad: Job? = null
    private var progressTicker: Job? = null
    private var installedProgressKey: String? = null
    private var completionDelivered = false
    var isSeekingByUser = false

    init {
        // 共享引擎覆盖小窗、全屏、后台播放和直播。仅播放时轮询缓冲，所有播放器读操作留在主线程。
        scope.launch {
            uiState.collectLatest { state ->
                val local = state.currentUrl.takeIf { it.startsWith("file:") || it.startsWith('/') }
                do {
                    val buffered = getBufferedPosition()
                    val duration = getDuration()
                    val mode = playbackBudget(
                        busy = state.isResolving || state.isBuffering,
                        playing = state.isPlaying,
                        local = local != null,
                        fullyBuffered = duration > 0L && buffered >= duration,
                        bufferedMs = buffered - getCurrentPosition(), speed = state.speed,
                        previous = PlaybackPriority.budget.value
                    )
                    PlaybackPriority.update(mode, local)
                    if (!state.isPlaying || local != null) break
                    delay(1000L)
                } while (isActive)
            }
        }
    }

    fun ownsPlayback(owner: Any): Boolean = binding?.owner === owner

    fun bindPlayback(
        owner: Any,
        onErrorRetry: () -> Boolean,
        onReplaced: (() -> Unit)? = null,
        outroSeconds: () -> Int = { 0 },
        onCompletion: (() -> Unit)? = null
    ) {
        if (!ownsPlayback(owner)) {
            stop()
            // 导航动画可能使旧页稍后才 dispose，不能让其解析结果更新全局代理。
            binding?.onReplaced?.invoke()
        }
        binding = PlaybackBinding(owner, onErrorRetry, onReplaced, outroSeconds, onCompletion)
    }

    /** 只允许所有者解绑；返回是否应同时停止该页使用的全局 P2P 资源。 */
    fun unbindPlayback(owner: Any): Boolean {
        if (!ownsPlayback(owner)) return false
        binding = null
        if (Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 1 &&
            exoPlayer?.playWhenReady == true && (uiState.value.isPrepared || uiState.value.isBuffering) &&
            !uiState.value.isEnded && uiState.value.errorMsg == null
        ) {
            saveProgress()
            return false
        }
        stop()
        return true
    }

    fun playResolved(owner: Any, media: ResolvedPlayMedia, introSeconds: Int, canAutoPlay: () -> Boolean) {
        if (!ownsPlayback(owner)) return
        pendingLoad?.cancel()
        val key = MD5.string2MD5(media.progressKey)
        pendingLoad = scope.launch {
            val saved = withContext(progressIo) {
                runCatching { CacheManager.getCache(key) as? Long }.onFailure { LOG.e(it) }.getOrNull() ?: 0L
            }
            if (!ownsPlayback(owner) || !isActive) return@launch
            setDanmaku(media.danmakuUrl)
            playMedia(
                url = media.url,
                headers = media.headers,
                startPositionMs = maxOf(saved, introSeconds * 1000L),
                progressKey = key,
                autoPlay = canAutoPlay()
            )
        }
    }

    private fun writeProgress(key: String, position: Long?, completed: Boolean = false) {
        scope.launch(progressIo) {
            runCatching {
                if (position == null) CacheManager.delete(key, 0L) else CacheManager.save(key, position)
                if (completed) CacheManager.save(watchedKey(key), true)
            }.onFailure { LOG.e(it) }
        }
    }

    fun clearProgress(key: String) = writeProgress(MD5.string2MD5(key), null)

    private fun saveProgress() {
        val key = installedProgressKey ?: return
        val state = uiState.value
        if (!state.isPrepared || !appliedInitialSeek || state.isEnded || completionDelivered || state.errorMsg != null) return
        val position = getCurrentPosition()
        if (position > 2000L && getDuration() > 5000L) writeProgress(key, position)
    }

    private fun completePlayback() {
        val key = installedProgressKey ?: return
        if (completionDelivered) return
        completionDelivered = true
        writeProgress(key, null, completed = true)
        binding?.onCompletion?.invoke()
    }

    private fun startProgressTicker() {
        progressTicker?.cancel()
        val key = installedProgressKey ?: return
        progressTicker = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(500L)
                if (key != installedProgressKey || completionDelivered || exoPlayer?.isPlaying != true) break
                val outroMs = (binding?.outroSeconds?.invoke() ?: 0) * 1000L
                val duration = getDuration()
                if (duration > 30_000L && outroMs in 1L until duration && duration - getCurrentPosition() in 1L..outroMs) {
                    completePlayback()
                    break
                }
                if (++ticks % 6 == 0) saveProgress()
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (exoPlayer?.isPlaying != isPlaying) return
            _uiState.update { it.copy(isPlaying = isPlaying) }
            if (isPlaying) startProgressTicker() else {
                progressTicker?.cancel()
                saveProgress()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = exoPlayer ?: return
            if (p.playbackState != playbackState || p.currentMediaItem == null) return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    _uiState.update { it.copy(isBuffering = true, errorMsg = null) }
                }
                Player.STATE_READY -> {
                    if (uiState.value.isEnded) completionDelivered = false
                    if (!appliedInitialSeek && initialSeekPositionMs > 0) {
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
                            isPlaying = p.isPlaying
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    _uiState.update { it.copy(isBuffering = false, isPlaying = false, isEnded = true) }
                    completePlayback()
                }
                Player.STATE_IDLE -> {
                    _uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (exoPlayer?.videoSize == videoSize && videoSize.width > 0 && videoSize.height > 0) {
                _uiState.update {
                    it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height)
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val player = exoPlayer ?: return
            if (player.currentTracks == tracks) refreshTracks(player, tracks)
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.firstOrNull()?.text?.toString().orEmpty()
            _uiState.update { it.copy(internalCueText = text) }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (exoPlayer?.playerError !== error || exoPlayer?.currentMediaItem == null) return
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
        pendingLoad?.cancel()
        progressTicker?.cancel()
        _uiState.update {
            it.copy(
                isResolving = false,
                isBuffering = false,
                isPrepared = false,
                isPlaying = false,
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
        useCache: Boolean = HawkUtils.getIJKCache(),
        progressKey: String? = null,
        autoPlay: Boolean = true,
        live: Boolean = false
    ) {
        saveProgress()
        progressTicker?.cancel()
        installedProgressKey = null
        completionDelivered = false
        val player = getOrCreatePlayer()
        currentHeaders = headers
        retriedCount = 0
        initialSeekPositionMs = startPositionMs.coerceAtLeast(0L)
        appliedInitialSeek = initialSeekPositionMs == 0L
        savedNormalSpeed = speed

        val previousLive = uiState.value.liveQuality != null
        val quality = if (live) LiveQuality(Hawk.get(HawkConfig.LIVE_PREFER_HIGHEST, true)) else null
        _uiState.update {
            it.copy(
                mediaGeneration = it.mediaGeneration + 1,
                currentUrl = url,
                videoWidth = 0,
                videoHeight = 0,
                liveQuality = quality,
                isPlaying = false,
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

        player.stop()
        player.clearMediaItems()
        if (previousLive) applyVideoOverride(player, null)
        try {
            val source = MediaCacheManager.createMediaSource(
                context = appContext,
                rawUrl = url,
                headers = headers,
                useCache = useCache
            )
            player.playbackParameters = PlaybackParameters(speed)
            player.setMediaSource(source)
            // 只有实际装入媒体后才允许此键生效；保存还需等待 READY 和首次定位完成。
            installedProgressKey = progressKey
            player.playWhenReady = autoPlay
            player.prepare()
        } catch (e: Exception) {
            installedProgressKey = null
            setErrorStatus("播放出错：${PlayerHelper.getRootCauseMessage(e)}")
        }
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val url = _uiState.value.currentUrl
        if (url.isEmpty()) {
            setErrorStatus(PlayerHelper.getRootCauseMessage(error))
            return
        }
        val player = exoPlayer ?: return

        // 内核重试不能把重置后的 0 位置当作进度，已播到的位置要随新媒体源重新定位。
        saveProgress()
        progressTicker?.cancel()
        if (installedProgressKey != null && uiState.value.isPrepared) {
            initialSeekPositionMs = getCurrentPosition()
        }
        appliedInitialSeek = initialSeekPositionMs == 0L
        setTempSpeedBoost(false)
        // 最高档或手选档可能临时不可用。仅本次重试退回自适应，不改下一台的偏好。
        val quality = uiState.value.liveQuality
        val retryQuality = if (quality?.overrideTrack != null) LiveQuality(preferHighest = false) else quality
        _uiState.update {
            it.copy(mediaGeneration = it.mediaGeneration + 1, isPrepared = false, isPlaying = false,
                isBuffering = true, liveQuality = retryQuality, videoWidth = 0, videoHeight = 0)
        }
        if (quality != null) applyVideoOverride(player, null)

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
                return
            }
        } else {
            val proxies = proxyConfig.split(Regex("[\\s,;，]+")).filter { it.contains(":") }
            if (retriedCount < proxies.size) {
                val parts = proxies[retriedCount].split(":")
                val host = parts[0]
                val port = parts.getOrNull(1)?.toIntOrNull()
                retriedCount++
                if (host.isNotEmpty() && port != null && port in 1..65535) {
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
                    return
                }
            }
        }

        val rootMsg = PlayerHelper.getRootCauseMessage(error)
        val handledByResolver = binding?.onErrorRetry?.invoke() == true
        if (!handledByResolver) {
            setErrorStatus("播放出错：$rootMsg")
        }
    }

    private fun refreshTracks(player: ExoPlayer, tracks: Tracks) {
        val provider = trackNameProvider ?: ExoTrackNameProvider(appContext.resources).also {
            trackNameProvider = it
        }
        val audios = mutableListOf<ExoTrackOption>()
        val texts = mutableListOf<ExoTrackOption>()
        val quality = uiState.value.liveQuality
        val videos = mutableListOf<LiveVideoTrack>()

        tracks.groups.forEachIndexed { groupIdx, group ->
            for (trackIdx in 0 until group.length) {
                val format = group.getTrackFormat(trackIdx)
                val selected = group.isTrackSelected(trackIdx)
                when (group.type) {
                    C.TRACK_TYPE_VIDEO -> if (quality != null && group.isTrackSupported(trackIdx) &&
                        format.roleFlags and C.ROLE_FLAG_TRICK_PLAY == 0) {
                        videos += LiveVideoTrack(groupIdx, trackIdx, format.width, format.height, format.bitrate)
                    }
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
        val updated = quality?.withTracks(videos)
        _uiState.update { it.copy(audioTracks = audios, textTracks = texts, liveQuality = updated) }
        if (updated != null) applyVideoOverride(player, updated.overrideTrack)
    }

    /** 只覆盖视频轨，保留音轨、字幕和播放器的其他设置。自动模式交还 Media3 自适应。 */
    private fun applyVideoOverride(player: ExoPlayer, track: LiveVideoTrack?) {
        val params = player.trackSelectionParameters
        val current = params.overrides.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
        val wanted = track?.let {
            val group = player.currentTracks.groups.getOrNull(it.groupIndex) ?: return
            if (group.type != C.TRACK_TYPE_VIDEO || it.trackIndex !in 0 until group.length ||
                !group.isTrackSupported(it.trackIndex)) return
            TrackSelectionOverride(group.mediaTrackGroup, it.trackIndex)
        }
        if (current == wanted) return
        val builder = params.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (wanted != null) builder.setOverrideForType(wanted)
        player.trackSelectionParameters = builder.build()
    }

    fun selectLiveQuality(owner: Any, generation: Long, preferHighest: Boolean, fixed: LiveVideoTrack? = null) {
        val player = exoPlayer ?: return
        val state = uiState.value
        val quality = state.liveQuality ?: return
        if (!ownsPlayback(owner) || generation != state.mediaGeneration ||
            (fixed != null && fixed !in quality.tracks)) return
        if (fixed == null) Hawk.put(HawkConfig.LIVE_PREFER_HIGHEST, preferHighest)
        val updated = quality.copy(preferHighest = preferHighest, fixed = fixed)
        _uiState.update { it.copy(liveQuality = updated) }
        applyVideoOverride(player, updated.overrideTrack)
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

    fun setTempSpeedBoost(enabled: Boolean, multiplier: Int = 2) {
        if (!enabled && !uiState.value.isTempBoostSpeed) return
        val target = if (enabled) multiplier.coerceIn(2, 8).toFloat() else savedNormalSpeed
        exoPlayer?.playbackParameters = PlaybackParameters(target)
        _uiState.update { it.copy(speed = target, isTempBoostSpeed = enabled) }
    }

    fun setScaleMode(mode: Int) {
        val validMode = mode.coerceIn(0, 5)
        Hawk.put(HawkConfig.PLAY_SCALE, validMode)
        _uiState.update { it.copy(scaleMode = validMode) }
    }

    fun cycleRendererAndReload() {
        val pos = if (appliedInitialSeek) getCurrentPosition() else initialSeekPositionMs
        val url = _uiState.value.currentUrl
        HawkUtils.nextExoRenderer()
        if (url.isNotEmpty()) {
            playMedia(url, currentHeaders, startPositionMs = pos, speed = savedNormalSpeed,
                progressKey = installedProgressKey, live = uiState.value.liveQuality != null)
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
        pendingLoad?.cancel()
        pendingLoad = null
        progressTicker?.cancel()
        progressTicker = null
        saveProgress()
        installedProgressKey = null
        currentHeaders = null
        val wasLive = uiState.value.liveQuality != null
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        if (wasLive) exoPlayer?.let { applyVideoOverride(it, null) }
        _uiState.update {
            it.copy(
                mediaGeneration = it.mediaGeneration + 1,
                videoWidth = 0,
                videoHeight = 0,
                liveQuality = null,
                speed = savedNormalSpeed,
                isTempBoostSpeed = false,
                isPlaying = false,
                isBuffering = false,
                isPrepared = false,
                isEnded = false,
                isResolving = false,
                statusTip = null,
                errorMsg = null,
                currentUrl = "",
                internalCueText = "",
                hasDanmu = false,
                danmuUrl = ""
            )
        }
    }

    fun release() {
        binding?.onReplaced?.invoke()
        binding = null
        stop()
        exoPlayer?.removeListener(listener)
        exoPlayer?.release()
        exoPlayer = null
        trackSelector = null
        activeRendererConfig = null
    }
}
