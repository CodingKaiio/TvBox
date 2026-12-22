package com.quick.tvbox.player.compose

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.text.Html
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.base.App
import com.quick.tvbox.cache.CacheManager
import com.quick.tvbox.player.danmu.Parser
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.subtitle.SubtitleFinder
import com.quick.tvbox.subtitle.SubtitleLoadSuccessResult
import com.quick.tvbox.subtitle.SubtitleLoader
import com.quick.tvbox.subtitle.model.Subtitle
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.FileUtils
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.MD5
import com.quick.tvbox.util.SubtitleHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import master.flame.danmaku.danmaku.model.BaseDanmaku
import master.flame.danmaku.danmaku.model.IDisplayer
import master.flame.danmaku.danmaku.model.android.DanmakuContext
import master.flame.danmaku.ui.widget.DanmakuView
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class GestureHudMode {
    NONE, BRIGHTNESS, VOLUME, SEEK, BOOST_2X
}

/**
 * 纯 Compose 双模视频渲染容器：
 * 1. 支持 SurfaceView / TextureView 渲染切换，以及 6 种画面缩放模式（默认适应、16:9、4:3、填充拉伸、原始、居中裁剪）；
 * 2. 支持详情页小窗与全屏无缝挂载同一个 ExoPlayerEngine 实例（零黑屏、零重新缓冲）；
 * 3. 内置纯 Compose 外挂/内嵌字幕渲染层（SRT/ASS/SSA/VTT，10 套配色阴影、字号与毫秒时间偏移）；
 * 4. 内置 DanmakuFlameMaster 弹幕层联动；
 * 5. 点播左右分区跳转/长按变速、左亮度右音量、横滑预览；直播保留自己的点击和长按行为。
 */
@Composable
internal fun ComposeVideoPlayer(
    engine: ExoPlayerEngine,
    modifier: Modifier = Modifier,
    enableTouchGestures: Boolean = true,
    preview: Boolean = false,
    externalSubtitlePath: String = "",
    subtitleCacheKey: String = "",
    subtitleTextSizeSp: Int = Hawk.get(HawkConfig.SUBTITLE_TEXT_SIZE, 28),
    subtitleStyleIndex: Int = SubtitleHelper.getTextStyle(),
    subtitleDelayMs: Int = SubtitleHelper.getTimeDelay(),
    danmuReloadVersion: Int = 0,
    transport: VodTransport? = null,
    onSingleTap: () -> Unit = {},
    onDoubleTap: () -> Unit = { engine.togglePlayPause() }
) {
    val context = LocalContext.current
    val uiState by engine.uiState.collectAsState()
    val singleTap by rememberUpdatedState(onSingleTap)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val useTextureView = remember { Hawk.get(HawkConfig.PLAY_RENDER, 0) == 0 }
    val generation = uiState.mediaGeneration
    val touchEnabled = enableTouchGestures && transport?.touchLocked != true && LocalWindowInfo.current.isWindowFocused

    // 触屏手势浮层状态（仅局部重组，不影响视频帧渲染）
    var hudMode by remember(generation, touchEnabled) { mutableStateOf(GestureHudMode.NONE) }
    var hudPercent by remember { mutableFloatStateOf(0f) }
    var hudSeekTargetMs by remember { mutableLongStateOf(0L) }
    var hudSeekDeltaMs by remember { mutableLongStateOf(0L) }

    // 只缩小触摸命中区，不缩放视频。以最初按下位置判定，边缘起手后移入画面也不接管手势。
    val touchInsets = if (LocalIsMobile.current) {
        val edges = WindowInsets.systemGestures
        Modifier.windowInsetsPadding(if (preview) edges.only(WindowInsetsSides.Horizontal) else edges)
    } else Modifier
    val touchLayer: @Composable () -> Unit = {
        if (touchEnabled) {
            DisposableEffect(transport, generation) {
                onDispose { transport?.draggingVideo = false }
            }
            Box(
                modifier = Modifier.fillMaxSize()
                        .then(touchInsets)
                        .then(if (transport != null) Modifier.scanOnHold(transport) else Modifier)
                        .pointerInput(transport, generation) {
                            detectTapGestures(
                                onTap = { singleTap() },
                                onDoubleTap = { point ->
                                    when {
                                        transport == null -> doubleTap()
                                        point.x < size.width * 0.35f -> transport.jump(SeekDirection.BACK)
                                        point.x > size.width * 0.65f -> transport.jump(SeekDirection.FORWARD)
                                        else -> transport.toggle()
                                    }
                                },
                                onLongPress = if (transport != null) null else { _ ->
                                    engine.setTempSpeedBoost(true)
                                    hudMode = GestureHudMode.BOOST_2X
                                },
                                onPress = {
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        if (hudMode == GestureHudMode.BOOST_2X && engine.uiState.value.mediaGeneration == generation) {
                                            engine.setTempSpeedBoost(false)
                                            hudMode = GestureHudMode.NONE
                                        }
                                    }
                                }
                            )
                        }
                        .pointerInput(transport, generation) {
                            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            var dragStartOffset = Offset.Zero
                            var axisLocked = 0 // 0=unlocked, 1=horizontal(seek), 2=vertical(bright/vol)
                            var startBrightness = 0.5f
                            var startVolume = 0f
                            var startPosMs = 0L
                            var totalDx = 0f
                            var totalDy = 0f

                            detectDragGestures(
                                onDragStart = { offset ->
                                    transport?.draggingVideo = true
                                    dragStartOffset = offset
                                    axisLocked = 0
                                    totalDx = 0f
                                    totalDy = 0f
                                    startPosMs = engine.getCurrentPosition()
                                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                                    val act = context as? Activity
                                    val winBright = act?.window?.attributes?.screenBrightness ?: -1f
                                    startBrightness = if (winBright in 0f..1f) winBright else 0.5f
                                },
                                onDragEnd = {
                                    // 拖动只更新 HUD；系统接管、手势取消、切集时均不写入播放器或系统设置。
                                    if (engine.uiState.value.mediaGeneration == generation && transport?.touchLocked != true) {
                                        when (hudMode) {
                                            GestureHudMode.SEEK -> if (engine.getDuration() > 0 && transport?.canSeek != false) {
                                                engine.seekTo(hudSeekTargetMs)
                                                transport?.show()
                                            }
                                            GestureHudMode.BRIGHTNESS -> (context as? Activity)?.window?.let { win ->
                                                win.attributes = win.attributes.apply { screenBrightness = hudPercent }
                                            }
                                            GestureHudMode.VOLUME -> audioManager.setStreamVolume(
                                                AudioManager.STREAM_MUSIC, (hudPercent * maxVol).roundToInt(), 0
                                            )
                                            else -> Unit
                                        }
                                    }
                                    transport?.draggingVideo = false
                                    axisLocked = 0
                                    hudMode = GestureHudMode.NONE
                                },
                                onDragCancel = {
                                    transport?.draggingVideo = false
                                    axisLocked = 0
                                    hudMode = GestureHudMode.NONE
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    totalDx += dragAmount.x
                                    totalDy += dragAmount.y
                                    val w = size.width.coerceAtLeast(1).toFloat()
                                    val h = size.height.coerceAtLeast(1).toFloat()

                                    if (axisLocked == 0) {
                                        if (abs(totalDx) > 24f || abs(totalDy) > 24f) {
                                            axisLocked = if (abs(totalDx) >= abs(totalDy)) 1 else 2
                                        }
                                    }
                                    if (axisLocked == 1) {
                                        val duration = engine.getDuration()
                                        if (duration > 0 && transport?.canSeek != false) {
                                            val maxSeekSpan = minOf(duration, 180_000L).coerceAtLeast(30_000L)
                                            val delta = ((totalDx / w) * maxSeekSpan).toLong()
                                            hudSeekTargetMs = (startPosMs + delta).coerceIn(0L, duration)
                                            hudSeekDeltaMs = hudSeekTargetMs - startPosMs
                                            hudPercent = (hudSeekTargetMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                            hudMode = GestureHudMode.SEEK
                                        }
                                    } else if (axisLocked == 2) {
                                        val ratio = -totalDy / (h * 0.75f)
                                        if (dragStartOffset.x < w * 0.5f) {
                                            hudPercent = (startBrightness + ratio).coerceIn(0.02f, 1.0f)
                                            hudMode = GestureHudMode.BRIGHTNESS
                                        } else {
                                            hudPercent = (startVolume / maxVol + ratio).coerceIn(0f, 1f)
                                            hudMode = GestureHudMode.VOLUME
                                        }
                                    }
                                }
                            )
                        }
            )
        }
    }
    BoxWithConstraints(
        modifier = modifier.background(Color.Black).clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        val containerW = maxWidth
        val containerH = maxHeight
        val (surfaceW, surfaceH) = remember(
            containerW,
            containerH,
            uiState.videoWidth,
            uiState.videoHeight,
            uiState.scaleMode
        ) {
            computeScaledDimensions(
                containerW = containerW,
                containerH = containerH,
                videoW = uiState.videoWidth,
                videoH = uiState.videoHeight,
                scaleMode = uiState.scaleMode
            )
        }

        // 1. 视频渲染层（SurfaceView / TextureView 绑定共享 ExoPlayer）
        // 从播控菜单切换解码器时 URL 不变，但需要把画面重新挂到新内核。
        val exoPlayer = remember(engine, uiState.mediaGeneration) { engine.getOrCreatePlayer() }
        if (useTextureView) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        keepScreenOn = true
                        exoPlayer.setVideoTextureView(this)
                    }
                },
                update = { view ->
                    exoPlayer.setVideoTextureView(view)
                },
                onRelease = { view ->
                    exoPlayer.clearVideoTextureView(view)
                },
                modifier = Modifier.size(surfaceW, surfaceH)
            )
        } else {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        keepScreenOn = true
                        exoPlayer.setVideoSurfaceView(this)
                    }
                },
                update = { view ->
                    exoPlayer.setVideoSurfaceView(view)
                },
                onRelease = { view ->
                    exoPlayer.clearVideoSurfaceView(view)
                },
                modifier = Modifier.size(surfaceW, surfaceH)
            )
        }

        // 2. 弹幕层（仅当有弹幕且开关开启时挂载）
        val danmuOpen = remember(danmuReloadVersion, uiState.danmuUrl) { HawkUtils.getDanmuOpen() }
        if (uiState.hasDanmu && danmuOpen && uiState.danmuUrl.isNotEmpty()) {
            ComposeDanmakuOverlay(
                engine = engine,
                danmuUrl = uiState.danmuUrl,
                isPlaying = uiState.isPlaying,
                reloadVersion = danmuReloadVersion,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 3. 外挂 + 内嵌字幕渲染层
        ComposeSubtitleOverlay(
            engine = engine,
            externalSubtitlePath = externalSubtitlePath,
            subtitleCacheKey = subtitleCacheKey,
            internalCueText = uiState.internalCueText,
            textSizeSp = subtitleTextSizeSp,
            styleIndex = subtitleStyleIndex,
            delayMs = subtitleDelayMs,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 36.dp, vertical = 28.dp)
        )
        touchLayer()

        // 4. 解析中 / 缓冲中 / 错误状态提示浮层
        if (uiState.isResolving || (uiState.isBuffering && transport?.direction == null)) {
            var netSpeed by remember { mutableStateOf("0 KB/s") }
            LaunchedEffect(uiState.isResolving, uiState.isBuffering) {
                while (isActive) {
                    netSpeed = engine.sampleNetSpeedText()
                    delay(1000L)
                }
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .background(Color(0xAA000000), RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(36.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = uiState.statusTip ?: "正在缓冲 ($netSpeed)...",
                    color = Color.White,
                    fontSize = 14.sp
                )
            }
        } else if (!uiState.errorMsg.isNullOrEmpty()) {
            Box(
                modifier = Modifier
                    .background(Color(0xCC1A1A1A), RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                Text(
                    text = uiState.errorMsg.orEmpty(),
                    color = Color(0xFFFF6B6B),
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 5. 触屏手势反馈 HUD（亮度 / 音量 / 拖动进度 / 长按二倍速）
        AnimatedVisibility(
            visible = hudMode != GestureHudMode.NONE,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(if (hudMode == GestureHudMode.BOOST_2X) Alignment.TopCenter else Alignment.Center)
                .padding(top = if (hudMode == GestureHudMode.BOOST_2X) 24.dp else 0.dp)
        ) {
            when (hudMode) {
                GestureHudMode.BOOST_2X -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .background(Color(0xCC000000), RoundedCornerShape(20.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Speed,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("2.0x 倍速快进中", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
                GestureHudMode.BRIGHTNESS, GestureHudMode.VOLUME -> {
                    val isBright = hudMode == GestureHudMode.BRIGHTNESS
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(160.dp)
                            .background(Color(0xCC000000), RoundedCornerShape(12.dp))
                            .padding(16.dp)
                    ) {
                        Icon(
                            imageVector = if (isBright) Icons.Default.BrightnessHigh else Icons.Default.VolumeUp,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "${if (isBright) "亮度" else "音量"} ${(hudPercent * 100).roundToInt()}% · 松手应用",
                            color = Color.White,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { hudPercent },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color(0x44FFFFFF),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                        )
                    }
                }
                GestureHudMode.SEEK -> {
                    val dur = engine.getDuration()
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(200.dp)
                            .background(Color(0xCC000000), RoundedCornerShape(12.dp))
                            .padding(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = if (hudSeekDeltaMs >= 0) Icons.Default.FastForward else Icons.Default.FastRewind,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            val sign = if (hudSeekDeltaMs >= 0) "+" else "-"
                            Text(
                                text = "$sign${formatDurationMs(abs(hudSeekDeltaMs))}",
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${formatDurationMs(hudSeekTargetMs)} / ${formatDurationMs(dur)}",
                            color = Color.White,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { hudPercent },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = Color(0x44FFFFFF),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                        )
                    }
                }
                GestureHudMode.NONE -> {}
            }
        }
    }
}

@Composable
private fun ComposeSubtitleOverlay(
    engine: ExoPlayerEngine,
    externalSubtitlePath: String,
    subtitleCacheKey: String,
    internalCueText: String,
    textSizeSp: Int,
    styleIndex: Int,
    delayMs: Int,
    modifier: Modifier = Modifier
) {
    var parsedSubtitles by remember { mutableStateOf<List<Subtitle>>(emptyList()) }
    var currentExternalLine by remember { mutableStateOf("") }

    // 解析或从缓存恢复外挂字幕
    val effectivePath = remember(externalSubtitlePath, subtitleCacheKey) {
        if (externalSubtitlePath.isNotBlank()) {
            externalSubtitlePath
        } else if (subtitleCacheKey.isNotBlank()) {
            (CacheManager.getCache(MD5.string2MD5(subtitleCacheKey)) as? String).orEmpty()
        } else {
            ""
        }
    }

    LaunchedEffect(effectivePath) {
        parsedSubtitles = emptyList()
        currentExternalLine = ""
        if (effectivePath.isBlank()) return@LaunchedEffect

        SubtitleLoader.loadSubtitle(effectivePath, object : SubtitleLoader.Callback {
            override fun onSuccess(result: SubtitleLoadSuccessResult?) {
                val captions = result?.timedTextObject?.captions ?: return
                parsedSubtitles = ArrayList(captions.values)
                if (subtitleCacheKey.isNotBlank()) {
                    val srcPath = result.subtitlePath.orEmpty()
                    if (srcPath.startsWith("http://") || srcPath.startsWith("https://")) {
                        val dir = File(App.getInstance().cacheDir, "zimu").apply { mkdirs() }
                        val targetFile = File(dir, result.fileName ?: "sub.srt")
                        if (FileUtils.writeSimple(result.content?.toByteArray() ?: ByteArray(0), targetFile)) {
                            CacheManager.save(MD5.string2MD5(subtitleCacheKey), targetFile.absolutePath)
                        }
                    } else {
                        CacheManager.save(MD5.string2MD5(subtitleCacheKey), effectivePath)
                    }
                }
            }

            override fun onError(exception: Exception?) {}
        })
    }

    // 轻量级协程定时二分查找当前时间点的外挂字幕（仅在外挂字幕非空时运行）
    LaunchedEffect(parsedSubtitles, delayMs) {
        if (parsedSubtitles.isEmpty()) {
            currentExternalLine = ""
            return@LaunchedEffect
        }
        while (isActive) {
            val pos = (engine.getCurrentPosition() - delayMs).coerceAtLeast(0L)
            val hit = SubtitleFinder.find(pos, parsedSubtitles)
            currentExternalLine = cleanSubtitleText(hit?.content)
            delay(100L)
        }
    }

    val displayLine = if (parsedSubtitles.isNotEmpty()) {
        currentExternalLine
    } else {
        cleanSubtitleText(internalCueText)
    }

    if (displayLine.isNotEmpty()) {
        val colors = SubtitleHelper.getSubtitleTextColor()
        val fgInt = colors?.getOrNull(0)?.let { arr ->
            arr.getOrElse(styleIndex.coerceIn(0, arr.lastIndex.coerceAtLeast(0))) { android.graphics.Color.WHITE }
        } ?: android.graphics.Color.WHITE
        val shadowInt = colors?.getOrNull(1)?.let { arr ->
            arr.getOrElse(styleIndex.coerceIn(0, arr.lastIndex.coerceAtLeast(0))) { android.graphics.Color.BLACK }
        } ?: android.graphics.Color.BLACK

        Text(
            text = displayLine,
            color = Color(fgInt),
            fontSize = textSizeSp.coerceIn(14, 64).sp,
            textAlign = TextAlign.Center,
            style = TextStyle(
                shadow = Shadow(
                    color = Color(shadowInt),
                    offset = Offset(2f, 2f),
                    blurRadius = 8f
                )
            ),
            modifier = modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ComposeDanmakuOverlay(
    engine: ExoPlayerEngine,
    danmuUrl: String,
    isPlaying: Boolean,
    reloadVersion: Int,
    modifier: Modifier = Modifier
) {
    val danmakuContext = remember { DanmakuContext.create() }
    var danmakuViewRef by remember { mutableStateOf<DanmakuView?>(null) }
    var loadedParser by remember { mutableStateOf<Parser?>(null) }

    LaunchedEffect(reloadVersion, danmuUrl, danmakuViewRef) {
        val dv = danmakuViewRef ?: return@LaunchedEffect
        val maxLine = HawkUtils.getDanmuMaxLine()
        val maxLines = hashMapOf(
            BaseDanmaku.TYPE_FIX_TOP to maxLine,
            BaseDanmaku.TYPE_SCROLL_RL to maxLine,
            BaseDanmaku.TYPE_SCROLL_LR to maxLine,
            BaseDanmaku.TYPE_FIX_BOTTOM to maxLine
        )
        danmakuContext
            .setMaximumLines(maxLines)
            .setScrollSpeedFactor(HawkUtils.getDanmuSpeed())
            .setDanmakuTransparency(HawkUtils.getDanmuAlpha())
            .setScaleTextSize(HawkUtils.getDanmuSizeScale())
            .setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 3f)
            .setDanmakuMargin(8)

        val xmlContent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            Parser.fetchRawXml(danmuUrl)
        }
        if (xmlContent.isBlank()) return@LaunchedEffect
        val parser = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            Parser.fromXmlContent(xmlContent)
        }
        loadedParser = parser
        dv.release()
        dv.prepare(parser, danmakuContext)
    }

    LaunchedEffect(isPlaying, loadedParser) {
        val dv = danmakuViewRef ?: return@LaunchedEffect
        if (dv.isPrepared) {
            if (isPlaying) {
                dv.resume()
                dv.seekTo(engine.getCurrentPosition())
            } else {
                dv.pause()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            danmakuViewRef?.release()
            danmakuViewRef = null
        }
    }

    AndroidView(
        factory = { ctx ->
            DanmakuView(ctx).apply {
                enableDanmakuDrawingCache(true)
                setCallback(object : master.flame.danmaku.controller.DrawHandler.Callback {
                    override fun prepared() {
                        post {
                            start(engine.getCurrentPosition())
                            if (!engine.uiState.value.isPlaying) pause()
                        }
                    }

                    override fun updateTimer(timer: master.flame.danmaku.danmaku.model.DanmakuTimer?) {}
                    override fun danmakuShown(danmaku: BaseDanmaku?) {}
                    override fun drawingFinished() {}
                })
                danmakuViewRef = this
            }
        },
        modifier = modifier
    )
}

private fun cleanSubtitleText(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    if (raw.startsWith("Dialogue:") || raw.startsWith("m ")) return ""
    var txt = raw
        .replace("\r\n", "<br/>")
        .replace("\r", "<br/>")
        .replace("\n", "<br/>")
        .replace("\\N", "<br/>")
        .replace(Regex("\\{[\\s\\S]*?\\}"), "")
        .replace(Regex("^.*?,.*?,.*?,.*?,.*?,.*?,.*?,.*?,.*?,", RegexOption.MULTILINE), "")
    return Html.fromHtml(txt, Html.FROM_HTML_MODE_LEGACY).toString().trim()
}

private fun computeScaledDimensions(
    containerW: Dp,
    containerH: Dp,
    videoW: Int,
    videoH: Int,
    scaleMode: Int
): Pair<Dp, Dp> {
    if (containerW <= 0.dp || containerH <= 0.dp) return containerW to containerH
    // 3 = 填充拉伸
    if (scaleMode == 3) return containerW to containerH

    val aspect = when (scaleMode) {
        1 -> 16f / 9f
        2 -> 4f / 3f
        else -> if (videoW > 0 && videoH > 0) videoW.toFloat() / videoH.toFloat() else 16f / 9f
    }

    val containerAspect = containerW.value / containerH.value
    return when (scaleMode) {
        // 4 = 原始尺寸（不超出容器则按原始比例）
        4 -> {
            if (videoW > 0 && videoH > 0) {
                val fitW = if (aspect >= containerAspect) containerW else containerH * aspect
                val fitH = if (aspect >= containerAspect) containerW / aspect else containerH
                minOf(fitW, videoW.dp) to minOf(fitH, videoH.dp)
            } else {
                containerW to containerH
            }
        }
        // 5 = 居中裁剪 (Zoom Crop)
        5 -> {
            if (aspect > containerAspect) {
                (containerH * aspect) to containerH
            } else {
                containerW to (containerW / aspect)
            }
        }
        // 0 = 默认适应, 1 = 16:9, 2 = 4:3
        else -> {
            if (aspect >= containerAspect) {
                containerW to (containerW / aspect)
            } else {
                (containerH * aspect) to containerH
            }
        }
    }
}

fun formatDurationMs(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0) {
        String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%02d:%02d", m, s)
    }
}
