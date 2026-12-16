package com.quick.tvbox.player.compose

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.C
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.ParseBean
import com.quick.tvbox.bean.SubtitleBean
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.dialogs.ComposeFileChooserDialog
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.SubtitleHelper
import com.quick.tvbox.viewmodel.SubtitleViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val SCALE_NAMES = listOf("默认适应", "16:9", "4:3", "填充拉伸", "原始尺寸", "居中裁剪")
private val SPEED_OPTIONS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

private enum class VodSubDialog {
    NONE, EPISODES, PARSE_LIST, AUDIO_TRACKS, SUBTITLE_SETTINGS, SUBTITLE_ONLINE_SEARCH, SUBTITLE_LOCAL_FILE, DANMU_SETTINGS, SKIP_INTRO_OUTRO, EXTERNAL_PLAYERS
}

/**
 * 完整点播全屏播控层（Detail 小窗展开全屏 与 VodPlayScreen 独立全屏共用）：
 * - 遥控器：确定键播放/暂停、左右键快进快退、上下/菜单键呼出控制栏与选集、返回键先收起菜单/控制栏再退出全屏；
 * - 触屏：单击显隐 OSD、进度条拖拽、全功能按钮栏与弹窗；
 * - 支持：选集/换线路、切换解析接口、倍速、6种画面比例、Exo解码渲染器切换、多音轨、内嵌/本地/在线搜索字幕及字号颜色延时、弹幕开关及参数、片头片尾时间记忆跳过、画中画与外部播放器拉起。
 */
@Composable
fun FullscreenVodPlayerContainer(
    engine: ExoPlayerEngine,
    vodInfo: VodInfo?,
    showParseSelector: Boolean,
    currentParse: ParseBean?,
    externalSubtitlePath: String,
    subtitleCacheKey: String,
    skipIntroSec: Int,
    skipOutroSec: Int,
    isEmbeddedInDetail: Boolean,
    onSelectEpisode: (flag: String, globalIndex: Int) -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrev: () -> Unit,
    onReplay: () -> Unit,
    onSwitchParse: (ParseBean) -> Unit,
    onExternalSubtitleSelected: (String) -> Unit,
    onUpdateSkipConfig: (introSec: Int, outroSec: Int) -> Unit,
    onExitFullscreen: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    val uiState by engine.uiState.collectAsState()

    var osdVisible by remember { mutableStateOf(true) }
    var osdInteractTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeDialog by remember { mutableStateOf(VodSubDialog.NONE) }

    var subtitleSizeSp by remember { mutableIntStateOf(Hawk.get(HawkConfig.SUBTITLE_TEXT_SIZE, 28)) }
    var subtitleStyleIdx by remember { mutableIntStateOf(SubtitleHelper.getTextStyle()) }
    var subtitleDelayMs by remember { mutableIntStateOf(SubtitleHelper.getTimeDelay()) }
    var danmuReloadTick by remember { mutableIntStateOf(0) }

    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderFraction by remember { mutableFloatStateOf(0f) }
    var clockText by remember { mutableStateOf("") }

    val rootFocusRequester = remember { FocusRequester() }

    fun bumpOsd() {
        osdVisible = true
        osdInteractTick = System.currentTimeMillis()
    }

    // 自动隐藏 OSD（5 秒无操作且无弹窗打开时自动收起）
    LaunchedEffect(osdVisible, osdInteractTick, activeDialog, uiState.isPlaying) {
        if (osdVisible && activeDialog == VodSubDialog.NONE && uiState.isPlaying && !isDraggingSlider) {
            delay(5000L)
            osdVisible = false
        }
    }

    // 局部刷新进度条与片尾自动跳下一集检测（500ms 一次）
    LaunchedEffect(engine, skipOutroSec) {
        val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (isActive) {
            currentPosMs = engine.getCurrentPosition()
            durationMs = engine.getDuration()
            if (!isDraggingSlider && durationMs > 0) {
                sliderFraction = (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            }
            clockText = sdf.format(Date())

            if (skipOutroSec > 0 && durationMs > 30_000L && uiState.isPlaying) {
                val remainMs = durationMs - currentPosMs
                if (remainMs in 1..(skipOutroSec * 1000L)) {
                    onPlayNext()
                    delay(2000L)
                }
            }
            delay(500L)
        }
    }

    LaunchedEffect(Unit) {
        try {
            rootFocusRequester.requestFocus()
        } catch (_: Throwable) {
        }
    }

    BackHandler {
        when {
            activeDialog != VodSubDialog.NONE -> activeDialog = VodSubDialog.NONE
            osdVisible -> osdVisible = false
            else -> onExitFullscreen()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = ev.nativeKeyEvent.keyCode
                if (activeDialog != VodSubDialog.NONE) return@onPreviewKeyEvent false

                if (!osdVisible) {
                    val stepMs = (Hawk.get(HawkConfig.PLAY_TIME_STEP, 10).coerceAtLeast(5)) * 1000L
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            engine.togglePlayPause()
                            bumpOsd()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                            engine.seekTo((engine.getCurrentPosition() - stepMs).coerceAtLeast(0L))
                            bumpOsd()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                            engine.seekTo(engine.getCurrentPosition() + stepMs)
                            bumpOsd()
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_UP,
                        KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_MENU -> {
                            bumpOsd()
                            if (code == KeyEvent.KEYCODE_MENU && vodInfo != null) {
                                activeDialog = VodSubDialog.EPISODES
                            }
                            true
                        }
                        else -> false
                    }
                } else {
                    bumpOsd()
                    if (code == KeyEvent.KEYCODE_MENU) {
                        activeDialog = if (vodInfo != null) VodSubDialog.EPISODES else VodSubDialog.SUBTITLE_SETTINGS
                        true
                    } else {
                        false
                    }
                }
            }
    ) {
        ComposeVideoPlayer(
            engine = engine,
            modifier = Modifier.fillMaxSize(),
            enableTouchGestures = true,
            externalSubtitlePath = externalSubtitlePath,
            subtitleCacheKey = subtitleCacheKey,
            subtitleTextSizeSp = subtitleSizeSp,
            subtitleStyleIndex = subtitleStyleIdx,
            subtitleDelayMs = subtitleDelayMs,
            danmuReloadVersion = danmuReloadTick,
            onSingleTap = {
                if (osdVisible) osdVisible = false else bumpOsd()
            },
            onDoubleTap = {
                engine.togglePlayPause()
                bumpOsd()
            }
        )

        // 顶部与底部 OSD 控制栏（参考云视听极光 / 腾讯视频全屏播控层：左主控选集、右视听偏好、清晰的遥控器按键提示）
        AnimatedVisibility(
            visible = osdVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 顶部标题栏
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xE0000000), Color.Transparent)
                            )
                        )
                        .padding(horizontal = 24.dp, vertical = 16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isMobile || isEmbeddedInDetail) {
                            TvActionButton(
                                text = if (isEmbeddedInDetail && !isMobile) "小窗" else "返回",
                                icon = if (isEmbeddedInDetail && !isMobile) Icons.Default.FullscreenExit else Icons.AutoMirrored.Filled.ArrowBack,
                                compact = true,
                                onClick = onExitFullscreen
                            )
                        }
                        Text(
                            text = uiState.title.ifBlank { vodInfo?.name ?: "正在播放" },
                            color = Color.White,
                            fontSize = if (isMobile) 17.sp else 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (uiState.hasDanmu) {
                            val danmuOpen = HawkUtils.getDanmuOpen()
                            TvActionButton(
                                text = if (danmuOpen) "弹幕:开" else "弹幕:关",
                                compact = true,
                                selected = danmuOpen,
                                onClick = {
                                    HawkUtils.setDanmuOpen(!danmuOpen)
                                    danmuReloadTick++
                                }
                            )
                            TvActionButton(
                                text = "弹幕设置",
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.DANMU_SETTINGS }
                            )
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && context is Activity) {
                            TvActionButton(
                                text = "画中画",
                                icon = Icons.Default.PictureInPictureAlt,
                                compact = true,
                                onClick = {
                                    try {
                                        val params = PictureInPictureParams.Builder()
                                            .setAspectRatio(Rational(16, 9))
                                            .build()
                                        context.enterPictureInPictureMode(params)
                                    } catch (_: Throwable) {
                                    }
                                }
                            )
                        }
                        Text(
                            text = clockText,
                            color = Color(0xEBFFFFFF),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // 底部进度条与分组播控按钮栏
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xEB000000))
                            )
                        )
                        .padding(horizontal = 24.dp, vertical = 14.dp)
                ) {
                    if (!isMobile) {
                        Text(
                            text = "按【左右键】快进快退  ·  按【确定键】播放/暂停  ·  按【菜单键】快速选集换源",
                            color = Color(0x99FFFFFF),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = formatDurationMs(
                                if (isDraggingSlider) (sliderFraction * durationMs).toLong() else currentPosMs
                            ),
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Slider(
                            value = sliderFraction,
                            onValueChange = { frac ->
                                isDraggingSlider = true
                                sliderFraction = frac
                                bumpOsd()
                            },
                            onValueChangeFinished = {
                                if (durationMs > 0) {
                                    engine.seekTo((sliderFraction * durationMs).toLong())
                                }
                                isDraggingSlider = false
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = Color(0x55FFFFFF)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = formatDurationMs(durationMs),
                            color = Color(0xCCFFFFFF),
                            fontSize = 13.5.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // 按腾讯视频/云视听极光用户习惯排布：左侧核心播控与选集线路，右侧倍速/比例/音轨/字幕/片头尾/更多
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        TvActionButton(
                            text = if (uiState.isPlaying) "暂停" else "播放",
                            icon = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            compact = true,
                            isPrimaryHero = true,
                            onClick = {
                                engine.togglePlayPause()
                                bumpOsd()
                            }
                        )
                        if (vodInfo != null && !vodInfo.isSeriesEmpty) {
                            TvActionButton(
                                text = "下一集",
                                icon = Icons.Default.SkipNext,
                                compact = true,
                                onClick = {
                                    onPlayNext()
                                    bumpOsd()
                                }
                            )
                            TvActionButton(
                                text = "选集 / 线路",
                                icon = Icons.AutoMirrored.Filled.FormatListBulleted,
                                selected = true,
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.EPISODES }
                            )
                            TvActionButton(
                                text = "上一集",
                                icon = Icons.Default.SkipPrevious,
                                compact = true,
                                onClick = {
                                    onPlayPrev()
                                    bumpOsd()
                                }
                            )
                        }
                        if (showParseSelector) {
                            TvActionButton(
                                text = "解析:${currentParse?.name ?: "默认"}",
                                selected = true,
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.PARSE_LIST }
                            )
                        }
                        TvActionButton(
                            text = "倍速 ${String.format(Locale.US, "%.2fx", uiState.speed).trimEnd('0').trimEnd('.')}",
                            compact = true,
                            onClick = {
                                val nextIdx = (SPEED_OPTIONS.indexOfFirst { kotlin.math.abs(it - uiState.speed) < 0.05f } + 1) % SPEED_OPTIONS.size
                                engine.setSpeed(SPEED_OPTIONS[nextIdx])
                                bumpOsd()
                            }
                        )
                        TvActionButton(
                            text = "画面:${SCALE_NAMES.getOrElse(uiState.scaleMode) { "默认" }}",
                            compact = true,
                            onClick = {
                                engine.setScaleMode((uiState.scaleMode + 1) % SCALE_NAMES.size)
                                bumpOsd()
                            }
                        )
                        if (uiState.audioTracks.isNotEmpty()) {
                            TvActionButton(
                                text = "音轨(${uiState.audioTracks.size})",
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.AUDIO_TRACKS }
                            )
                        }
                        TvActionButton(
                            text = "字幕",
                            icon = Icons.Default.ClosedCaption,
                            compact = true,
                            onClick = { activeDialog = VodSubDialog.SUBTITLE_SETTINGS }
                        )
                        if (vodInfo != null) {
                            TvActionButton(
                                text = "跳过片头尾",
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.SKIP_INTRO_OUTRO }
                            )
                        }
                        TvActionButton(
                            text = "解码:${HawkUtils.getExoRendererDesc()}",
                            icon = Icons.Default.Settings,
                            compact = true,
                            onClick = {
                                engine.cycleRendererAndReload()
                                bumpOsd()
                            }
                        )
                        TvActionButton(
                            text = "重播",
                            icon = Icons.Default.Refresh,
                            compact = true,
                            onClick = {
                                onReplay()
                                bumpOsd()
                            }
                        )
                        if (uiState.currentUrl.isNotEmpty()) {
                            TvActionButton(
                                text = "外部播放",
                                icon = Icons.Default.OpenInNew,
                                compact = true,
                                onClick = { activeDialog = VodSubDialog.EXTERNAL_PLAYERS }
                            )
                        }
                    }
                }
            }
        }

        // ====== 二级弹窗集 ======
        when (activeDialog) {
            VodSubDialog.EPISODES -> {
                if (vodInfo != null) {
                    EpisodePickerDialog(
                        vodInfo = vodInfo,
                        onSelect = { flag, idx ->
                            activeDialog = VodSubDialog.NONE
                            onSelectEpisode(flag, idx)
                        },
                        onDismiss = { activeDialog = VodSubDialog.NONE }
                    )
                }
            }
            VodSubDialog.PARSE_LIST -> {
                val parses = remember { ApiConfig.get().parseBeanList ?: emptyList() }
                TvAdaptiveDialog(
                    title = "切换解析接口",
                    width = 560.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(260.dp)
                    ) {
                        itemsIndexed(parses) { _, pb ->
                            TvActionButton(
                                text = pb.name ?: "解析",
                                selected = pb.name == currentParse?.name,
                                onClick = {
                                    ApiConfig.get().setDefaultParse(pb)
                                    activeDialog = VodSubDialog.NONE
                                    onSwitchParse(pb)
                                }
                            )
                        }
                    }
                }
            }
            VodSubDialog.AUDIO_TRACKS -> {
                TvAdaptiveDialog(
                    title = "选择音轨",
                    width = 500.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.height(240.dp)
                    ) {
                        items(uiState.audioTracks, key = { it.id }) { track ->
                            TvActionButton(
                                text = track.label,
                                selected = track.selected,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    engine.selectTrack(track, C.TRACK_TYPE_AUDIO)
                                    activeDialog = VodSubDialog.NONE
                                }
                            )
                        }
                    }
                }
            }
            VodSubDialog.SUBTITLE_SETTINGS -> {
                TvAdaptiveDialog(
                    title = "字幕设置与加载",
                    width = 600.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvActionButton(
                                text = "在线搜索字幕",
                                onClick = { activeDialog = VodSubDialog.SUBTITLE_ONLINE_SEARCH }
                            )
                            TvActionButton(
                                text = "加载本地字幕",
                                onClick = { activeDialog = VodSubDialog.SUBTITLE_LOCAL_FILE }
                            )
                            TvActionButton(
                                text = "关闭字幕",
                                onClick = {
                                    onExternalSubtitleSelected("")
                                    engine.disableTextTracks()
                                    activeDialog = VodSubDialog.NONE
                                }
                            )
                        }

                        if (uiState.textTracks.isNotEmpty()) {
                            Text("内置字幕轨道：", color = Color(0xBBFFFFFF), fontSize = 13.sp)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(uiState.textTracks, key = { it.id }) { t ->
                                    TvFilterChip(
                                        text = t.label,
                                        selected = t.selected,
                                        onClick = {
                                            onExternalSubtitleSelected("")
                                            engine.selectTrack(t, C.TRACK_TYPE_TEXT)
                                        }
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("字幕字号: ${subtitleSizeSp}sp", color = Color.White, fontSize = 14.sp, modifier = Modifier.width(120.dp))
                            TvActionButton(text = "-", compact = true, onClick = {
                                subtitleSizeSp = (subtitleSizeSp - 2).coerceAtLeast(14)
                                SubtitleHelper.setTextSize(subtitleSizeSp)
                            })
                            TvActionButton(text = "+", compact = true, onClick = {
                                subtitleSizeSp = (subtitleSizeSp + 2).coerceAtMost(60)
                                SubtitleHelper.setTextSize(subtitleSizeSp)
                            })
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("颜色样式: #${subtitleStyleIdx + 1}", color = Color.White, fontSize = 14.sp)
                            TvActionButton(text = "切换样式", compact = true, onClick = {
                                val count = SubtitleHelper.getTextStyleSize().coerceAtLeast(1)
                                subtitleStyleIdx = (subtitleStyleIdx + 1) % count
                                Hawk.put(HawkConfig.SUBTITLE_TEXT_STYLE, subtitleStyleIdx)
                            })
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("时间偏移: ${subtitleDelayMs / 1000f} 秒", color = Color.White, fontSize = 14.sp, modifier = Modifier.width(150.dp))
                            TvActionButton(text = "-0.5s", compact = true, onClick = {
                                subtitleDelayMs -= 500
                                SubtitleHelper.setTimeDelay(subtitleDelayMs)
                            })
                            TvActionButton(text = "+0.5s", compact = true, onClick = {
                                subtitleDelayMs += 500
                                SubtitleHelper.setTimeDelay(subtitleDelayMs)
                            })
                            TvActionButton(text = "归零", compact = true, onClick = {
                                subtitleDelayMs = 0
                                SubtitleHelper.setTimeDelay(0)
                            })
                        }
                    }
                }
            }
            VodSubDialog.SUBTITLE_LOCAL_FILE -> {
                ComposeFileChooserDialog(
                    title = "选择本地外挂字幕文件",
                    selectDirectoryOnly = false,
                    allowedExtensions = setOf("srt", "ass", "ssa", "vtt", "scc", "stl", "ttml", "lrc"),
                    onSelected = { file ->
                        onExternalSubtitleSelected(file.absolutePath)
                        activeDialog = VodSubDialog.NONE
                    },
                    onDismiss = { activeDialog = VodSubDialog.SUBTITLE_SETTINGS }
                )
            }
            VodSubDialog.SUBTITLE_ONLINE_SEARCH -> {
                OnlineSubtitleSearchDialog(
                    initialQuery = vodInfo?.name.orEmpty(),
                    onSubtitleUrlReady = { url ->
                        onExternalSubtitleSelected(url)
                        activeDialog = VodSubDialog.NONE
                    },
                    onDismiss = { activeDialog = VodSubDialog.SUBTITLE_SETTINGS }
                )
            }
            VodSubDialog.DANMU_SETTINGS -> {
                var speed by remember { mutableFloatStateOf(HawkUtils.getDanmuSpeed()) }
                var alpha by remember { mutableFloatStateOf(HawkUtils.getDanmuAlpha()) }
                var scale by remember { mutableFloatStateOf(HawkUtils.getDanmuSizeScale()) }
                var maxLines by remember { mutableIntStateOf(HawkUtils.getDanmuMaxLine()) }

                TvAdaptiveDialog(
                    title = "弹幕参数调节",
                    width = 520.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("显示行数: $maxLines 行", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "-", compact = true, onClick = {
                                maxLines = (maxLines - 1).coerceAtLeast(1)
                                HawkUtils.setDanmuMaxLine(maxLines)
                                danmuReloadTick++
                            })
                            TvActionButton(text = "+", compact = true, onClick = {
                                maxLines = (maxLines + 1).coerceAtMost(12)
                                HawkUtils.setDanmuMaxLine(maxLines)
                                danmuReloadTick++
                            })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("字号缩放: ${String.format(Locale.US, "%.1f", scale)}", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "-", compact = true, onClick = {
                                scale = (scale - 0.1f).coerceAtLeast(0.4f)
                                HawkUtils.setDanmuSizeScale(scale)
                                danmuReloadTick++
                            })
                            TvActionButton(text = "+", compact = true, onClick = {
                                scale = (scale + 0.1f).coerceAtMost(2.0f)
                                HawkUtils.setDanmuSizeScale(scale)
                                danmuReloadTick++
                            })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("透明度: ${(alpha * 100).toInt()}%", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "-10%", compact = true, onClick = {
                                alpha = (alpha - 0.1f).coerceAtLeast(0.2f)
                                HawkUtils.setDanmuAlpha(alpha)
                                danmuReloadTick++
                            })
                            TvActionButton(text = "+10%", compact = true, onClick = {
                                alpha = (alpha + 0.1f).coerceAtMost(1.0f)
                                HawkUtils.setDanmuAlpha(alpha)
                                danmuReloadTick++
                            })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("滚动速度: ${String.format(Locale.US, "%.1f", speed)}", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "更快", compact = true, onClick = {
                                speed = (speed - 0.2f).coerceAtLeast(0.6f)
                                HawkUtils.setDanmuSpeed(speed)
                                danmuReloadTick++
                            })
                            TvActionButton(text = "更慢", compact = true, onClick = {
                                speed = (speed + 0.2f).coerceAtMost(3.0f)
                                HawkUtils.setDanmuSpeed(speed)
                                danmuReloadTick++
                            })
                        }
                    }
                }
            }
            VodSubDialog.SKIP_INTRO_OUTRO -> {
                var intro by remember { mutableIntStateOf(skipIntroSec) }
                var outro by remember { mutableIntStateOf(skipOutroSec) }
                TvAdaptiveDialog(
                    title = "跳过片头 / 片尾设置",
                    width = 520.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("跳过片头: ${formatDurationMs(intro * 1000L)}", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "-5s", compact = true, onClick = {
                                intro = (intro - 5).coerceAtLeast(0)
                                onUpdateSkipConfig(intro, outro)
                            })
                            TvActionButton(text = "+5s", compact = true, onClick = {
                                intro = (intro + 5).coerceAtMost(600)
                                onUpdateSkipConfig(intro, outro)
                            })
                            TvActionButton(text = "设为当前进度", compact = true, onClick = {
                                intro = (engine.getCurrentPosition() / 1000L).toInt().coerceIn(0, 600)
                                onUpdateSkipConfig(intro, outro)
                            })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("跳过片尾: ${formatDurationMs(outro * 1000L)}", color = Color.White, modifier = Modifier.width(140.dp))
                            TvActionButton(text = "-5s", compact = true, onClick = {
                                outro = (outro - 5).coerceAtLeast(0)
                                onUpdateSkipConfig(intro, outro)
                            })
                            TvActionButton(text = "+5s", compact = true, onClick = {
                                outro = (outro + 5).coerceAtMost(600)
                                onUpdateSkipConfig(intro, outro)
                            })
                            TvActionButton(text = "设为剩余时间", compact = true, onClick = {
                                val rem = ((engine.getDuration() - engine.getCurrentPosition()) / 1000L).toInt()
                                if (rem in 1..600) {
                                    outro = rem
                                    onUpdateSkipConfig(intro, outro)
                                }
                            })
                        }
                    }
                }
            }
            VodSubDialog.EXTERNAL_PLAYERS -> {
                val act = context as? Activity
                TvAdaptiveDialog(
                    title = "调用外部播放器",
                    width = 480.dp,
                    onDismiss = { activeDialog = VodSubDialog.NONE }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(
                            99 to "系统应用选择器 (所有视频播放器)",
                            10 to "MX Player",
                            11 to "Reex Player",
                            12 to "Kodi"
                        ).forEach { (type, name) ->
                            TvActionButton(
                                text = name,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    if (act != null && uiState.currentUrl.isNotEmpty()) {
                                        engine.pause()
                                        PlayUrlResolver.launchExternalPlayer(
                                            activity = act,
                                            playerType = type,
                                            url = uiState.currentUrl,
                                            title = uiState.title,
                                            subtitleUrl = externalSubtitlePath,
                                            headers = emptyMap()
                                        )
                                    }
                                    activeDialog = VodSubDialog.NONE
                                }
                            )
                        }
                    }
                }
            }
            VodSubDialog.NONE -> {}
        }
    }
}

@Composable
private fun EpisodePickerDialog(
    vodInfo: VodInfo,
    onSelect: (flag: String, globalIndex: Int) -> Unit,
    onDismiss: () -> Unit
) {
    val flags = remember(vodInfo) { vodInfo.seriesFlags?.map { it.name }.orEmpty() }
    var selectedFlag by remember(vodInfo) {
        mutableStateOf(vodInfo.playFlag ?: flags.firstOrNull().orEmpty())
    }
    val episodes = remember(vodInfo, selectedFlag) {
        vodInfo.seriesMap?.get(selectedFlag).orEmpty()
    }
    val groupSize = 20
    val groupCount = ((episodes.size + groupSize - 1) / groupSize).coerceAtLeast(1)
    var selectedGroup by remember(selectedFlag, episodes.size) {
        val currentIdx = if (selectedFlag == vodInfo.playFlag) vodInfo.getplayIndex() else 0
        mutableIntStateOf((currentIdx / groupSize).coerceIn(0, groupCount - 1))
    }

    TvAdaptiveDialog(
        title = "选集与播放线路",
        width = 660.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (flags.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(flags) { flag ->
                        TvFilterChip(
                            text = flag,
                            selected = flag == selectedFlag,
                            onClick = { selectedFlag = flag }
                        )
                    }
                }
            }
            if (groupCount > 1) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(groupCount) { g ->
                        val start = g * groupSize + 1
                        val end = minOf((g + 1) * groupSize, episodes.size)
                        TvFilterChip(
                            text = "$start-$end",
                            selected = g == selectedGroup,
                            onClick = { selectedGroup = g }
                        )
                    }
                }
            }
            val startIdx = selectedGroup * groupSize
            val endIdx = minOf(startIdx + groupSize, episodes.size)
            val slice = if (startIdx < endIdx) episodes.subList(startIdx, endIdx) else emptyList()
            val isLongLabel = remember(episodes) {
                episodes.take(12).any { (it.name?.trim()?.length ?: 0) > 7 }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isLongLabel) 3 else 5),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(260.dp)
            ) {
                itemsIndexed(slice) { localIdx, ep ->
                    val globalIdx = startIdx + localIdx
                    val isCurrent = selectedFlag == vodInfo.playFlag && globalIdx == vodInfo.getplayIndex()
                    TvActionButton(
                        text = ep.name ?: "第${globalIdx + 1}集",
                        selected = isCurrent,
                        compact = true,
                        onClick = { onSelect(selectedFlag, globalIdx) }
                    )
                }
            }
        }
    }
}

@Composable
private fun OnlineSubtitleSearchDialog(
    initialQuery: String,
    onSubtitleUrlReady: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val subVm: SubtitleViewModel = viewModel()
    var query by remember { mutableStateOf(initialQuery) }
    val subData by subVm.searchResult.observeAsState()
    var isSearching by remember { mutableStateOf(false) }

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) {
            isSearching = true
            subVm.searchResult(initialQuery, 1)
        }
    }
    LaunchedEffect(subData) {
        if (subData != null) isSearching = false
    }

    TvAdaptiveDialog(
        title = "在线字幕搜索 (射手网 Assrt)",
        width = 620.dp,
        onDismiss = onDismiss
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("输入片名搜索字幕...") },
                    modifier = Modifier.weight(1f)
                )
                TvActionButton(
                    text = "搜索",
                    selected = true,
                    onClick = {
                        if (query.isNotBlank()) {
                            isSearching = true
                            subVm.searchResult(query.trim(), 1)
                        }
                    }
                )
            }

            val items = subData?.subtitleList.orEmpty()
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
            ) {
                if (isSearching) {
                    item { Text("正在检索在线字幕库...", color = Color(0xBBFFFFFF), fontSize = 13.sp) }
                } else if (items.isEmpty()) {
                    item { Text("暂无字幕搜索结果", color = Color(0x88FFFFFF), fontSize = 13.sp) }
                } else {
                    items(items) { bean ->
                        TvFocusableSurface(
                            onClick = {
                                if (bean.isZip) {
                                    isSearching = true
                                    subVm.getSearchResultSubtitleUrls(bean)
                                } else {
                                    isSearching = true
                                    subVm.getSubtitleUrl(bean, SubtitleViewModel.SubtitleUrlCallback { resolved ->
                                        val finalUrl = resolved.url.orEmpty()
                                        if (finalUrl.isNotEmpty()) {
                                            App.post {
                                                isSearching = false
                                                onSubtitleUrlReady(finalUrl)
                                            }
                                        }
                                    })
                                }
                            },
                            focusScale = 1.02f,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = (if (bean.isZip) "[字幕包] " else "[字幕文件] ") + (bean.name ?: ""),
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
