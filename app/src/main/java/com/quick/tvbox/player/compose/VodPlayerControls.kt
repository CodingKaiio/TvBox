package com.quick.tvbox.player.compose

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun PreviewVodPlayer(
    engine: ExoPlayerEngine, externalSubtitlePath: String, subtitleCacheKey: String,
    modifier: Modifier, onBack: () -> Unit, onFullscreen: () -> Unit,
    onEpisodes: (() -> Unit)?, episodesOpen: Boolean
) {
    VodPlayerControls(engine, onBack, modifier, onFullscreen, onEpisodes, episodesOpen) { transport, toggleControls ->
        ComposeVideoPlayer(
            engine = engine, modifier = Modifier.fillMaxSize(), transport = transport, preview = true,
            externalSubtitlePath = externalSubtitlePath, subtitleCacheKey = subtitleCacheKey,
            onSingleTap = toggleControls
        )
    }
}

/** 小窗与全屏固定显示选集和倍速；仅全屏展开字幕、解析等次级操作。 */
@Composable
internal fun VodPlayerControls(
    engine: ExoPlayerEngine,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onFullscreen: (() -> Unit)? = null,
    onEpisodes: (() -> Unit)? = null,
    episodesOpen: Boolean = false,
    dialogOpen: Boolean = false,
    onMenu: (() -> Unit)? = null,
    onOfflineNext: (() -> Unit)? = null,
    onOfflinePrevious: (() -> Unit)? = null,
    header: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    video: @Composable (VodTransport, () -> Unit) -> Unit
) {
    val preview = onFullscreen != null
    val mobile = LocalIsMobile.current
    val state by engine.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val transport = remember(engine, state.mediaGeneration) { VodTransport(engine, state.mediaGeneration, scope) }
    val surface = remember { FocusRequester() }
    val episodeButton = remember { FocusRequester() }
    val speedButton = remember { FocusRequester() }
    val backButton = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var surfaceFocused by remember { mutableStateOf(false) }
    var headerFocused by remember { mutableStateOf(false) }
    var speedDialog by remember { mutableStateOf(false) }
    var pendingFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val mounted = remember { mutableStateOf(false) }
    val modal = dialogOpen || speedDialog || episodesOpen
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val scanning = transport.direction != null
    val interacting = scanning || transport.scrubPosition != null || transport.draggingVideo
    DisposableEffect(engine, interacting) {
        engine.isSeekingByUser = interacting
        onDispose { engine.isSeekingByUser = false }
    }

    fun hide() {
        if (focused && !surfaceFocused) surface.requestFocus()
        transport.visible = false
    }

    fun unlock() {
        transport.touchLocked = false
        transport.show()
    }

    fun focusAction(target: FocusRequester) {
        if (mounted.value) target.requestFocus() else pendingFocus = target
    }

    LifecycleStartEffect(transport) {
        onStopOrDispose {
            transport.finish()
            transport.touchLocked = false
        }
    }
    LaunchedEffect(windowFocused, modal, state.isEnded, state.errorMsg) {
        if (!windowFocused || modal || state.isEnded) transport.finish()
        if (transport.touchLocked && !state.errorMsg.isNullOrEmpty()) unlock()
        if (state.isEnded) transport.show()
    }
    LaunchedEffect(Unit) { if (!preview || !mobile) surface.requestFocus() }
    LaunchedEffect(episodesOpen) {
        if (episodesOpen && (!mobile || !preview)) surface.requestFocus()
    }
    LaunchedEffect(transport, transport.visible, transport.interaction, state.isPlaying, modal, interacting) {
        if (transport.visible && state.isPlaying && !modal && !interacting) {
            delay(5000)
            hide()
        }
    }
    BackHandler(enabled = !modal && (!preview || (focused && !surfaceFocused) || scanning)) {
        when {
            transport.touchLocked -> unlock()
            scanning -> transport.finish()
            preview -> surface.requestFocus()
            transport.visible -> hide()
            else -> onBack()
        }
    }

    val shape = RoundedCornerShape(if (preview && !mobile) 14.dp else 0.dp)
    Box(modifier.clip(shape)
        .then(if (preview && focused && !mobile) Modifier.border(2.dp, Color.White, shape) else Modifier)
        .onFocusChanged {
            if (it.hasFocus && !focused) transport.show()
            if (!it.hasFocus) transport.finish()
            focused = it.hasFocus
        }
        .onPreviewKeyEvent { key ->
            if (modal) return@onPreviewKeyEvent false
            val event = key.nativeKeyEvent
            val code = event.keyCode
            if (code == KeyEvent.KEYCODE_BACK || transport.touchLocked) return@onPreviewKeyEvent false
            val down = event.action == KeyEvent.ACTION_DOWN
            val side = when (code) {
                KeyEvent.KEYCODE_MEDIA_REWIND -> SeekDirection.BACK
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> SeekDirection.FORWARD
                KeyEvent.KEYCODE_DPAD_LEFT -> if (surfaceFocused || !down) SeekDirection.BACK else null
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (surfaceFocused || !down) SeekDirection.FORWARD else null
                else -> null
            }
            if (side != null) {
                transport.seekKey(event, side)
                return@onPreviewKeyEvent true
            }
            if (!down) return@onPreviewKeyEvent false
            transport.show()
            if (transport.direction != null) {
                val index = HOLD_SPEEDS.indexOf(transport.rate)
                if (code == KeyEvent.KEYCODE_DPAD_UP) transport.changeRate(index + 1)
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) transport.changeRate(index - 1)
                return@onPreviewKeyEvent true
            }
            when {
                code == KeyEvent.KEYCODE_MEDIA_NEXT && onOfflineNext != null -> {
                    if (event.repeatCount == 0) onOfflineNext()
                    true
                }
                code == KeyEvent.KEYCODE_MEDIA_PREVIOUS && onOfflinePrevious != null -> {
                    if (event.repeatCount == 0) onOfflinePrevious()
                    true
                }
                code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || (surfaceFocused &&
                    (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) -> {
                    if (event.repeatCount == 0) transport.toggle()
                    true
                }
                code == KeyEvent.KEYCODE_MENU -> {
                    if (event.repeatCount == 0) (onEpisodes ?: onMenu)?.invoke() ?: run { speedDialog = true }
                    true
                }
                surfaceFocused && code == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    focusAction(if (onEpisodes != null) episodeButton else speedButton)
                    true
                }
                surfaceFocused && !preview && code == KeyEvent.KEYCODE_DPAD_UP -> {
                    focusAction(backButton)
                    true
                }
                (headerFocused && code == KeyEvent.KEYCODE_DPAD_DOWN) ||
                    (!surfaceFocused && !headerFocused && code == KeyEvent.KEYCODE_DPAD_UP) -> {
                    surface.requestFocus()
                    true
                }
                else -> false
            }
        }.focusGroup()
    ) {
        Box(Modifier.fillMaxSize().focusRequester(surface).onFocusChanged { surfaceFocused = it.isFocused }.focusable()) {
            video(transport) { if (transport.visible) hide() else transport.show() }
        }
        if (transport.touchLocked) {
            PlayerUnlockOverlay(::unlock)
        } else AnimatedVisibility(
            visible = transport.visible && !episodesOpen,
            modifier = Modifier.fillMaxSize(), enter = fadeIn(), exit = fadeOut()
        ) {
            // 保持长按按钮挂载，不能因显示扫片 HUD 而取消正在进行的指针事件。
            BoxWithConstraints(Modifier.fillMaxSize().alpha(if (transport.draggingVideo) 0f else 1f)) {
                val compact = maxWidth < 480.dp
                val showHoldHint = !mobile && maxWidth >= 720.dp
                val inset = if (preview || compact) 8.dp else 22.dp
                val center = Modifier.align(Alignment.Center).offset(y = if (!preview && maxHeight < 310.dp) (-16).dp else 0.dp)
                val shade = Color(0xD0000000)
                Row(
                    Modifier.fillMaxWidth().align(Alignment.TopCenter)
                        .onFocusChanged { headerFocused = it.hasFocus }.focusGroup()
                        .background(Brush.verticalGradient(listOf(shade, Color.Transparent)))
                        .padding(start = inset, end = inset, top = if (preview) 2.dp else 8.dp, bottom = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!preview || mobile) {
                        OsdAction("返回", Icons.AutoMirrored.Filled.ArrowBack, Modifier.focusRequester(backButton), onBack)
                    }
                    Text(state.title, modifier = Modifier.weight(1f).padding(start = 4.dp), color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = if (preview) 14.sp else 18.sp,
                        fontWeight = FontWeight.SemiBold)
                    if (!preview) {
                        if (mobile && !interacting && state.errorMsg.isNullOrEmpty()) {
                            OsdAction("锁屏", Icons.Default.Lock) {
                                transport.finish()
                                hide()
                                transport.touchLocked = true
                            }
                        }
                        header()
                        if (!compact) OsdClock()
                    } else if (!mobile) {
                        Text(if (onEpisodes != null) "↓ 选集" else "↓ 操作栏", color = Color.White,
                            fontSize = 12.sp, modifier = Modifier.padding(10.dp))
                    }
                }

                val busy = state.isResolving || state.isBuffering || state.errorMsg != null
                if (!busy || scanning) {
                    TransportButtons(transport, preview || compact, state.isPlaying, state.isEnded, !mobile && surfaceFocused,
                        center.alpha(if (scanning) 0f else 1f))
                }
                if (scanning) ScanFeedback(transport, center)

                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, shade)))
                    .padding(horizontal = inset, vertical = if (preview) 2.dp else 8.dp)) {
                    val quickActions: @Composable () -> Unit = {
                        if (onEpisodes != null) {
                            OsdAction("选集", modifier = Modifier.focusRequester(episodeButton), onClick = onEpisodes)
                        }
                        OsdAction(if (state.speed == 1f) "倍速" else speedText(state.speed),
                            modifier = Modifier.focusRequester(speedButton), onClick = { speedDialog = true })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Timeline(transport, Modifier.weight(1f))
                        if (onFullscreen != null) {
                            quickActions()
                            OsdAction("全屏播放", Icons.Default.Fullscreen, onClick = onFullscreen)
                        }
                    }
                    if (!preview) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            // 窄屏与折叠屏始终保留选集、倍速，次级操作区独立滚动。
                            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 6.dp)) {
                                actions()
                            }
                            if (showHoldHint) {
                                Text("长按左右键 ${transport.holdSpeed}× 快退 / 快进", color = Color(0xDDFFFFFF), fontSize = 13.sp)
                            }
                            quickActions()
                        }
                    }
                    DisposableEffect(Unit) {
                        mounted.value = true
                        onDispose { mounted.value = false }
                    }
                    LaunchedEffect(pendingFocus) {
                        pendingFocus?.let {
                            it.requestFocus()
                            pendingFocus = null
                        }
                    }
                }
            }
        }
    }
    if (speedDialog) SpeedDialog(transport, state.speed) { speedDialog = false }
}

/** 点播与直播共用。锁定后轻触只唤出按钮，不能直接恢复播控；系统返回始终可解锁。 */
@Composable
internal fun PlayerUnlockOverlay(onUnlock: () -> Unit) {
    var reveal by remember { mutableIntStateOf(1) }
    LaunchedEffect(reveal) {
        if (reveal > 0) {
            delay(3500)
            reveal = 0
        }
    }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeContent).padding(horizontal = 16.dp)) {
        Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { reveal++ } })
        if (reveal > 0) {
            TvActionButton("解锁", onClick = onUnlock, icon = Icons.Default.LockOpen, isPrimaryHero = true,
                modifier = Modifier.align(Alignment.CenterStart).heightIn(min = 48.dp))
            Text("已锁屏 · 轻触画面显示解锁按钮，或按返回键解锁", color = Color.White, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                    .background(Color(0xB0000000), CircleShape).padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun OsdClock() {
    val time by produceState("") {
        val format = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (isActive) {
            value = format.format(Date())
            delay(1000)
        }
    }
    Text(time, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun OsdAction(
    label: String, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(modifier.onFocusChanged { focused = it.isFocused }.clip(CircleShape)
        .background(if (focused) MaterialTheme.colorScheme.primary else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick).height(46.dp).widthIn(min = 46.dp)
        .padding(horizontal = 9.dp), contentAlignment = Alignment.Center) {
        val color = if (focused) MaterialTheme.colorScheme.onPrimary else Color.White
        if (icon != null) Icon(icon, label, tint = color, modifier = Modifier.size(26.dp))
        else Text(label, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun TransportButtons(
    transport: VodTransport, preview: Boolean, playing: Boolean, ended: Boolean,
    focused: Boolean, modifier: Modifier
) {
    val sideSize = if (preview) 50.dp else 60.dp
    @Composable fun side(direction: SeekDirection) {
        val enabled = transport.canSeek
        val label = "${direction.label} ${transport.step} 秒"
        val input = if (enabled) Modifier.scanOnHold(transport, direction)
            .pointerInput(transport, direction) { detectTapGestures(onTap = { transport.jump(direction) }) }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = label
                onClick { transport.jump(direction); true }
            } else Modifier.alpha(0.38f)
        val highlight = transport.lastJump == direction
        val color = if (highlight) MaterialTheme.colorScheme.onPrimary else Color.White
        val bg = if (highlight) MaterialTheme.colorScheme.primary else Color(0x73000000)
        Column(Modifier.size(sideSize).background(bg, CircleShape).then(input),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(if (direction == SeekDirection.BACK) Icons.Default.FastRewind else Icons.Default.FastForward,
                null, tint = color, modifier = Modifier.size(if (preview) 23.dp else 28.dp))
            Text("${transport.step} 秒", color = color, fontSize = if (preview) 10.sp else 12.sp,
                lineHeight = if (preview) 12.sp else 14.sp, fontWeight = FontWeight.Medium)
        }
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(if (preview) 24.dp else 50.dp),
        verticalAlignment = Alignment.CenterVertically) {
        side(SeekDirection.BACK)
        Box(Modifier.size(if (preview) 58.dp else 74.dp).clip(CircleShape)
            .background(if (focused) MaterialTheme.colorScheme.primary else Color(0xF5FFFFFF))
            .focusProperties { canFocus = false }.clickable(role = Role.Button, onClick = transport::toggle),
            contentAlignment = Alignment.Center) {
            Icon(when { ended -> Icons.Default.Replay; playing -> Icons.Default.Pause; else -> Icons.Default.PlayArrow },
                if (ended) "重播" else if (playing) "暂停" else "播放",
                tint = if (focused) MaterialTheme.colorScheme.onPrimary else Color(0xFF12141A),
                modifier = Modifier.size(if (preview) 34.dp else 44.dp))
        }
        side(SeekDirection.FORWARD)
    }
}

@Composable
private fun ScanFeedback(transport: VodTransport, modifier: Modifier) {
    val direction = transport.direction ?: return
    Column(modifier.background(Color(0xCE10131B), RoundedCornerShape(16.dp)).padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (direction == SeekDirection.BACK) Icons.Default.FastRewind else Icons.Default.FastForward,
                null, tint = Color.White)
            Text("${direction.label} ${transport.rate}×   ${formatDurationMs(transport.target)}", color = Color.White,
                fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }
        Text(if (LocalIsMobile.current) "上下滑动调速 · 松手结束" else "上下键调速 · 松开结束",
            color = Color(0xCCFFFFFF), fontSize = 12.sp)
    }
}

@Composable
private fun Timeline(transport: VodTransport, modifier: Modifier) {
    val engine = transport.engine
    var duration by remember(transport) { mutableLongStateOf(engine.getDuration()) }
    var position by remember(transport) { mutableLongStateOf(engine.getCurrentPosition()) }
    var buffered by remember(transport) { mutableLongStateOf(engine.getBufferedPosition()) }
    LaunchedEffect(transport, transport.interaction) {
        while (isActive) {
            duration = engine.getDuration()
            position = engine.getCurrentPosition()
            buffered = engine.getBufferedPosition()
            delay(350)
        }
    }
    val shown = transport.scrubPosition ?: if (transport.direction != null) transport.target else position
    val accent = MaterialTheme.colorScheme.primary
    val enabled = transport.canSeek
    val input = if (!enabled) Modifier else Modifier.pointerInput(transport, duration) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            fun positionAt(x: Float): Long {
                val fraction = ((x - 8.dp.toPx()) / (size.width - 16.dp.toPx()).coerceAtLeast(1f)).coerceIn(0f, 1f)
                return (fraction * duration).toLong()
            }
            try {
                transport.scrubPosition = positionAt(down.position.x)
                while (true) {
                    val pointer = awaitPointerEvent().changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                    if (pointer.isConsumed) break
                    val released = pointer.changedToUp()
                    pointer.consume()
                    val requested = positionAt(pointer.position.x)
                    transport.scrubPosition = requested
                    if (!pointer.pressed) {
                        if (released && transport.canSeek && transport.direction == null) engine.seekTo(requested)
                        break
                    }
                }
            } finally {
                transport.scrubPosition = null
                transport.show()
            }
        }
    }.semantics {
        contentDescription = "播放进度"
        progressBarRangeInfo = ProgressBarRangeInfo(shown.toFloat(), 0f..duration.toFloat())
        setProgress { value -> engine.seekTo(value.toLong()); transport.show(); true }
    }
    Row(modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(formatDurationMs(shown), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        Canvas(Modifier.weight(1f).height(46.dp).then(input).padding(horizontal = 8.dp)) {
            fun x(value: Long) = size.width * (value.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
            val stroke = if (transport.scrubPosition != null) 5.dp.toPx() else 3.dp.toPx()
            fun track(end: Float, color: Color) = drawLine(color, Offset(0f, center.y), Offset(end, center.y), stroke, StrokeCap.Round)
            track(size.width, Color(0x55FFFFFF))
            track(x(buffered), Color(0x88FFFFFF))
            track(x(shown), accent)
            if (enabled) drawCircle(Color.White, if (transport.scrubPosition != null) 7.dp.toPx() else 5.dp.toPx(), Offset(x(shown), center.y))
        }
        Text(if (duration > 0) formatDurationMs(duration) else "--:--", color = Color(0xDDFFFFFF), fontSize = 12.sp)
    }
}

private fun speedText(speed: Float) = "${speed.toString().removeSuffix(".0")}×"

@Composable
private fun SpeedDialog(transport: VodTransport, normal: Float, dismiss: () -> Unit) {
    TvAdaptiveDialog(title = "倍速与跳转", width = 528.dp, onDismiss = dismiss, dismissLabel = "完成") {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            SpeedOptions("正常播放", listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f), normal, ::speedText, transport.engine::setSpeed)
            SpeedOptions("长按快退 / 快进", HOLD_SPEEDS, transport.holdSpeed, { "$it×" }, transport::selectSpeed)
            SpeedOptions("点按跳转", SEEK_STEPS, transport.step, { "$it 秒" }, transport::selectStep)
            Text(if (LocalIsMobile.current) "长按画面左侧快退、右侧快进，上下滑动临时调速。" else
                "长按左右键快退或快进，上下键临时调速。", fontSize = 12.sp, color = Color(0xBBFFFFFF))
        }
    }
}

@Composable
private fun <T> SpeedOptions(title: String, choices: List<T>, selected: T, label: (T) -> String, select: (T) -> Unit) {
    Text(title, color = Color.White, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 400.dp && choices.size > 5) 4 else choices.size
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in choices.chunked(columns)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in row) {
                        TvFocusableSurface(modifier = Modifier.weight(1f).height(40.dp), selected = selected == value,
                            onClick = { select(value) }) {
                            Text(label(value), color = Color.White, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
