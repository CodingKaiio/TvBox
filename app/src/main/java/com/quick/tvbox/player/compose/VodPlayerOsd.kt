package com.quick.tvbox.player.compose

import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.dialogs.ComposeFileChooserDialog
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.SubtitleHelper
import com.quick.tvbox.viewmodel.SubtitleViewModel
import java.util.Locale

private val SCALE_NAMES = listOf("默认适应", "16:9", "4:3", "填充拉伸", "原始尺寸", "居中裁剪")

private enum class VodSubDialog {
    NONE, MORE, EPISODES, PARSE_LIST, AUDIO_TRACKS, SUBTITLE_SETTINGS, SUBTITLE_ONLINE_SEARCH, SUBTITLE_LOCAL_FILE, DANMU_SETTINGS, SKIP_INTRO_OUTRO, EXTERNAL_PLAYERS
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
    downloads: List<DownloadTaskEntity>,
    showParseSelector: Boolean,
    currentParse: ParseBean?,
    externalSubtitlePath: String,
    subtitleCacheKey: String,
    skipIntroSec: Int,
    skipOutroSec: Int,
    onSelectEpisode: (flag: String, globalIndex: Int) -> Unit,
    onReverseOrder: (Boolean) -> Unit,
    onPlayNext: () -> Unit,
    onPlayPrev: () -> Unit,
    onReplay: () -> Unit,
    onSwitchParse: (ParseBean) -> Unit,
    onExternalSubtitleSelected: (String) -> Unit,
    onUpdateSkipConfig: (introSec: Int, outroSec: Int) -> Unit,
    onExitFullscreen: () -> Unit,
    offlinePlaylist: Boolean = false
) {
    val context = LocalContext.current
    val uiState by engine.uiState.collectAsState()

    var activeDialog by remember { mutableStateOf(VodSubDialog.NONE) }

    var subtitleSizeSp by remember { mutableIntStateOf(Hawk.get(HawkConfig.SUBTITLE_TEXT_SIZE, 28)) }
    var subtitleStyleIdx by remember { mutableIntStateOf(SubtitleHelper.getTextStyle()) }
    var subtitleDelayMs by remember { mutableIntStateOf(SubtitleHelper.getTimeDelay()) }
    var danmuReloadTick by remember { mutableIntStateOf(0) }

    val hasEpisodes = vodInfo != null && !vodInfo.isSeriesEmpty
    Box(Modifier.fillMaxSize()) {
        VodPlayerControls(
            engine = engine,
            onBack = onExitFullscreen,
            modifier = Modifier.fillMaxSize(),
            dialogOpen = activeDialog != VodSubDialog.NONE,
            onEpisodes = if (hasEpisodes) ({ activeDialog = VodSubDialog.EPISODES }) else null,
            episodesOpen = activeDialog == VodSubDialog.EPISODES,
            onMenu = { activeDialog = VodSubDialog.MORE },
            onOfflineNext = if (offlinePlaylist) onPlayNext else null,
            onOfflinePrevious = if (offlinePlaylist) onPlayPrev else null,
            header = {
                if (uiState.hasDanmu) {
                    val open = HawkUtils.getDanmuOpen()
                    OsdAction(if (open) "弹幕开" else "弹幕关") {
                        HawkUtils.setDanmuOpen(!open)
                        danmuReloadTick++
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && context is Activity) {
                    OsdAction("画中画", Icons.Default.PictureInPictureAlt) {
                        runCatching {
                            context.enterPictureInPictureMode(PictureInPictureParams.Builder()
                                .setAspectRatio(Rational(16, 9)).build())
                        }
                    }
                }
            },
            actions = {
                if (offlinePlaylist) {
                    OsdAction("上一集", onClick = onPlayPrev)
                    OsdAction("下一集", onClick = onPlayNext)
                } else if (hasEpisodes) {
                    OsdAction("上一集", Icons.Default.SkipPrevious, onClick = onPlayPrev)
                    OsdAction("下一集", Icons.Default.SkipNext, onClick = onPlayNext)
                }
                if (showParseSelector) {
                    OsdAction("解析") { activeDialog = VodSubDialog.PARSE_LIST }
                }
                OsdAction("字幕", Icons.Default.ClosedCaption) { activeDialog = VodSubDialog.SUBTITLE_SETTINGS }
                OsdAction("更多", Icons.Default.Settings) { activeDialog = VodSubDialog.MORE }
            }
        ) { transport, toggleControls ->
            ComposeVideoPlayer(
                engine = engine,
                modifier = Modifier.fillMaxSize(),
                externalSubtitlePath = externalSubtitlePath,
                subtitleCacheKey = subtitleCacheKey,
                subtitleTextSizeSp = subtitleSizeSp,
                subtitleStyleIndex = subtitleStyleIdx,
                subtitleDelayMs = subtitleDelayMs,
                danmuReloadVersion = danmuReloadTick,
                transport = transport,
                onSingleTap = toggleControls
            )
        }

        when (activeDialog) {
            VodSubDialog.MORE -> TvAdaptiveDialog(
                title = "播放设置", width = 480.dp, onDismiss = { activeDialog = VodSubDialog.NONE }
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable fun option(label: String, click: () -> Unit) {
                        TvActionButton(text = label, compact = true, modifier = Modifier.fillMaxWidth(), onClick = click)
                    }
                    option("画面比例 · ${SCALE_NAMES.getOrElse(uiState.scaleMode) { "默认" }}") {
                        engine.setScaleMode((uiState.scaleMode + 1) % SCALE_NAMES.size)
                    }
                    if (uiState.audioTracks.isNotEmpty()) {
                        option("音轨 · ${uiState.audioTracks.size}") { activeDialog = VodSubDialog.AUDIO_TRACKS }
                    }
                    if (uiState.hasDanmu) option("弹幕设置") { activeDialog = VodSubDialog.DANMU_SETTINGS }
                    if (vodInfo != null) option("跳过片头尾") { activeDialog = VodSubDialog.SKIP_INTRO_OUTRO }
                    option("解码 · ${HawkUtils.getExoRendererDesc()}") {
                        activeDialog = VodSubDialog.NONE
                        engine.cycleRendererAndReload()
                    }
                    option("重新播放") {
                        activeDialog = VodSubDialog.NONE
                        onReplay()
                    }
                    if (uiState.currentUrl.isNotEmpty()) {
                        option("外部播放") { activeDialog = VodSubDialog.EXTERNAL_PLAYERS }
                    }
                }
            }
            VodSubDialog.EPISODES -> {
                if (vodInfo != null) {
                    EpisodePickerDialog(
                        vodInfo = vodInfo,
                        downloads = downloads,
                        playingIndex = vodInfo.getplayIndex(),
                        playingFlag = vodInfo.playFlag.orEmpty(),
                        onReverseOrder = onReverseOrder,
                        onSelect = onSelectEpisode,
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
