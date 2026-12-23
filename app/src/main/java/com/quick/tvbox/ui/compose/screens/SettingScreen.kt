package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.SingletonImageLoader
import com.hjq.permissions.XXPermissions
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.BuildConfig
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.api.SubscriptionLoader
import com.quick.tvbox.viewmodel.SubscriptionViewModel
import com.quick.tvbox.bean.Doh
import com.quick.tvbox.catvod.net.OkHttp
import com.quick.tvbox.data.LocalBackup
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.dialogs.ComposeFileChooserDialog
import com.quick.tvbox.player.compose.HOLD_SPEEDS
import com.quick.tvbox.player.compose.SEEK_STEPS
import com.quick.tvbox.ui.compose.dialogs.UrlInputWithQrDialog
import com.quick.tvbox.ui.compose.dialogs.sourceLabel
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.ui.compose.theme.LocalLowMemoryMode
import com.quick.tvbox.ui.compose.theme.LocalSetLowMemoryMode
import com.quick.tvbox.ui.compose.theme.TvBoxPalettes
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.FileUtils
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.HistoryHelper
import com.quick.tvbox.util.LocaleHelper
import com.quick.tvbox.util.OkGoHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class SettingCategory(val label: String, val shortLabel: String) {
    SOURCE("数据源与接口", "订阅"),
    PLAYER("播放与解码", "播放"),
    PERSONAL("界面与个性化", "界面"),
    NETWORK("网络与嗅探", "网络"),
    SYSTEM("备份与系统", "系统")
}

private enum class SettingModal {
    NONE,
    LIVE_CONFIG,
    EPG_CONFIG,
    PROXY_CONFIG,
    HOME_SOURCE_PICKER,
    PARSE_PICKER,
    THEME_PICKER,
    WALLPAPER_PICKER,
    BACKUP_RESTORE,
    CONFIRM_RESET,
    ABOUT
}

private val SCALE_LABELS = listOf("默认适应", "16:9", "4:3", "填充拉伸", "原始尺寸", "居中裁剪")
private val BG_PLAY_LABELS = listOf("关闭后台播放", "开启后台音频服务", "退后台自动画中画 (PiP)")
private val PLAY_TYPE_OPTIONS = listOf(
    2 to "内置 Media3 ExoPlayer (推荐)",
    10 to "外部 MX Player",
    11 to "外部 Reex Player",
    12 to "外部 Kodi"
)

/**
 * 系统全局设置中心（全量替代原 SettingActivity + ModelSettingFragment + 15+ 设置弹窗）：
 * 按左侧五大分组（数据源、播放器、界面个性化、网络嗅探、备份系统）清晰排布，兼顾遥控器方向键切换与手机触屏点击。
 */
@Composable
fun SettingScreen(
    subscriptions: SubscriptionViewModel,
    configureLive: Boolean = false,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isMobile = LocalIsMobile.current
    val lowMemoryMode = LocalLowMemoryMode.current
    val setLowMemoryMode = LocalSetLowMemoryMode.current
    val scope = rememberCoroutineScope()

    var selectedCat by rememberSaveable { mutableStateOf(SettingCategory.SOURCE) }
    // 保留每组独立的可保存列表状态，切换分组不会销毁旧组的位置。
    val listStates = SettingCategory.entries.associateWith { category ->
        key(category.name) { rememberLazyListState() }
    }
    var activeModal by remember { mutableStateOf(if (configureLive) SettingModal.LIVE_CONFIG else SettingModal.NONE) }

    // 响应式本地配置快照
    val apiUrl = subscriptions.address
    val config = subscriptions.config
    var liveUrl by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_URL, "")) }
    var liveRequest by remember { mutableStateOf<String?>(null) }
    var liveDraft by remember { mutableStateOf(liveUrl) }
    var liveFailure by remember { mutableStateOf<String?>(null) }
    var epgUrl by remember(config) { mutableStateOf(Hawk.get(HawkConfig.EPG_URL, "")) }
    var proxyServer by remember { mutableStateOf(Hawk.get(HawkConfig.PROXY_SERVER, "")) }
    val homeSourceName = subscriptions.home.name ?: "未选择"
    var defaultParseName by remember(config) { mutableStateOf(config.defaultParse?.name ?: "未配置") }

    var playType by remember { mutableIntStateOf(Hawk.get(HawkConfig.PLAY_TYPE, 2).let { if (it < 10) 2 else it }) }
    var exoRendererDesc by remember { mutableStateOf(HawkUtils.getExoRendererDesc()) }
    var exoModeDesc by remember { mutableStateOf(HawkUtils.getExoRendererModeDesc()) }
    var playRender by remember { mutableIntStateOf(Hawk.get(HawkConfig.PLAY_RENDER, 0)) }
    var playScale by remember { mutableIntStateOf(Hawk.get(HawkConfig.PLAY_SCALE, 0)) }
    var playTimeStep by remember { mutableIntStateOf(Hawk.get(HawkConfig.PLAY_TIME_STEP, 10)) }
    var holdSpeed by remember { mutableIntStateOf(Hawk.get(HawkConfig.PLAY_HOLD_SPEED, 2)) }
    var showPreview by remember { mutableStateOf(Hawk.get(HawkConfig.SHOW_PREVIEW, true)) }
    var bgPlayType by remember { mutableIntStateOf(Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0)) }
    var videoPurify by remember { mutableStateOf(Hawk.get(HawkConfig.VIDEO_PURIFY, true)) }
    var videoCache by remember { mutableStateOf(HawkUtils.getIJKCache()) }

    var homeRec by remember { mutableIntStateOf(Hawk.get(HawkConfig.HOME_REC, 1)) }
    var homeRecGrid by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_REC_STYLE, true)) }
    var homeNumIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.HOME_NUM, 4)) }
    var showSourceHeader by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_SHOW_SOURCE, true)) }
    var searchInTop by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false)) }
    var menuInTop by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_MENU_POSITION, true)) }
    var defaultEnterLive by remember { mutableStateOf(Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false)) }
    var fastSearchMode by remember { mutableStateOf(Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) }
    var themeIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.THEME_SELECT, 0)) }
    var localeIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.HOME_LOCALE, 0)) }

    val dohList = remember { Doh.get(context) }
    var dohIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.DOH_URL, 0).coerceIn(0, (dohList.size - 1).coerceAtLeast(0))) }
    var useSysWebView by remember { mutableStateOf(Hawk.get(HawkConfig.PARSE_WEBVIEW, true)) }
    var debugOpen by remember { mutableStateOf(Hawk.get(HawkConfig.DEBUG_OPEN, false)) }

    // 同步扫码远控推送过来的 URL 更新
    LaunchedEffect(Unit) {
        AppEventBus.events.collect { ev ->
            if (ev is AppEvent.Refresh) {
                when (ev.type) {
                    RefreshEvent.TYPE_LIVE_URL_CHANGE -> {
                        val u = (ev.obj as? String)?.trim().orEmpty()
                        if (u.isNotEmpty()) {
                            activeModal = SettingModal.LIVE_CONFIG
                            liveRequest = u
                        }
                    }
                    RefreshEvent.TYPE_EPG_URL_CHANGE -> {
                        val u = (ev.obj as? String)?.trim().orEmpty()
                        if (u.isNotEmpty()) {
                            epgUrl = u
                            saveUrlWithHistory(HawkConfig.EPG_URL, HawkConfig.EPG_HISTORY, u)
                        }
                    }
                    RefreshEvent.TYPE_PROXYS_CHANGE -> {
                        val p = (ev.obj as? String)?.trim().orEmpty()
                        proxyServer = p
                        Hawk.put(HawkConfig.PROXY_SERVER, p)
                    }
                }
            }
        }
    }

    val settingsListContent: @Composable (Modifier) -> Unit = { listMod ->
        LazyColumn(
            state = listStates.getValue(selectedCat),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            modifier = listMod
                .background(Color(0x66161924), RoundedCornerShape(12.dp))
                .padding(if (isMobile) 10.dp else 14.dp)
        ) {
            when (selectedCat) {
                SettingCategory.SOURCE -> {
                    item {
                        SettingRowItem(
                            title = "点播订阅",
                            value = subscriptions.progress ?: sourceLabel(apiUrl).ifBlank { "输入地址、选择本地文件或扫码推送" },
                            onClick = { subscriptions.edit() }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "首页站点",
                            value = if (config.loadedApiUrl.isBlank()) "请先配置订阅" else "$homeSourceName · ${config.sourceBeanList.count { it.hide == 0 }} 个站点",
                            onClick = {
                                if (config.loadedApiUrl.isBlank()) subscriptions.edit()
                                else activeModal = SettingModal.HOME_SOURCE_PICKER
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "订阅历史",
                            value = "切换或删除历史订阅",
                            onClick = { subscriptions.edit(history = true) }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "默认 VIP 解析接口",
                            value = defaultParseName,
                            onClick = { activeModal = SettingModal.PARSE_PICKER }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "直播订阅",
                            value = sourceLabel(liveUrl).ifEmpty { "内置频道与点播订阅合并选台" },
                            onClick = {
                                liveDraft = liveUrl
                                liveFailure = null
                                activeModal = SettingModal.LIVE_CONFIG
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "自定义 EPG 节目单地址",
                            value = epgUrl.ifEmpty { "默认 https://epg.112114.xyz/" },
                            onClick = { activeModal = SettingModal.EPG_CONFIG }
                        )
                    }
                }

                SettingCategory.PLAYER -> {
                    item {
                        val label = PLAY_TYPE_OPTIONS.firstOrNull { it.first == playType }?.second ?: PLAY_TYPE_OPTIONS[0].second
                        SettingRowItem(
                            title = "默认播放方式",
                            value = label,
                            onClick = {
                                val curIdx = PLAY_TYPE_OPTIONS.indexOfFirst { it.first == playType }.coerceAtLeast(0)
                                val next = PLAY_TYPE_OPTIONS[(curIdx + 1) % PLAY_TYPE_OPTIONS.size]
                                playType = next.first
                                Hawk.put(HawkConfig.PLAY_TYPE, playType)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "ExoPlayer 解码渲染引擎",
                            value = "$exoRendererDesc (含 NextLib FFmpeg 多格式音轨软解)",
                            onClick = {
                                HawkUtils.nextExoRenderer()
                                exoRendererDesc = HawkUtils.getExoRendererDesc()
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "扩展软解优先级模式",
                            value = exoModeDesc,
                            onClick = {
                                HawkUtils.nextExoRendererMode()
                                exoModeDesc = HawkUtils.getExoRendererModeDesc()
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "视频画面渲染视图",
                            value = if (playRender == 0) "TextureView (兼容性与动画更好)" else "SurfaceView (低功耗与 HDR 更好)",
                            onClick = {
                                playRender = if (playRender == 0) 1 else 0
                                Hawk.put(HawkConfig.PLAY_RENDER, playRender)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "默认画面缩放比例",
                            value = SCALE_LABELS.getOrElse(playScale) { "默认适应" },
                            onClick = {
                                playScale = (playScale + 1) % SCALE_LABELS.size
                                Hawk.put(HawkConfig.PLAY_SCALE, playScale)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "详情页小窗预览播放",
                            value = if (showPreview) "开启 (无缝展开全屏零黑屏)" else "关闭 (点击选集进独立播放页)",
                            onClick = {
                                showPreview = !showPreview
                                Hawk.put(HawkConfig.SHOW_PREVIEW, showPreview)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "后台播放 / 画中画策略",
                            value = BG_PLAY_LABELS.getOrElse(bgPlayType) { BG_PLAY_LABELS[0] },
                            onClick = {
                                bgPlayType = (bgPlayType + 1) % BG_PLAY_LABELS.size
                                Hawk.put(HawkConfig.BACKGROUND_PLAY_TYPE, bgPlayType)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "快进 / 快退步长",
                            value = "${playTimeStep} 秒",
                            onClick = {
                                playTimeStep = SEEK_STEPS[(SEEK_STEPS.indexOf(playTimeStep) + 1) % SEEK_STEPS.size]
                                Hawk.put(HawkConfig.PLAY_TIME_STEP, playTimeStep)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "长按快退 / 快进倍速",
                            value = "${holdSpeed}×",
                            onClick = {
                                holdSpeed = HOLD_SPEEDS[(HOLD_SPEEDS.indexOf(holdSpeed) + 1) % HOLD_SPEEDS.size]
                                Hawk.put(HawkConfig.PLAY_HOLD_SPEED, holdSpeed)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "M3U8 智能切片去插播广告",
                            value = if (videoPurify) "开启" else "关闭",
                            onClick = {
                                videoPurify = !videoPurify
                                Hawk.put(HawkConfig.VIDEO_PURIFY, videoPurify)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "边播边存媒体磁盘缓存 (512MB)",
                            value = if (videoCache) "开启" else "关闭",
                            onClick = {
                                HawkUtils.nextIJKCache()
                                videoCache = HawkUtils.getIJKCache()
                            }
                        )
                    }
                }

                SettingCategory.PERSONAL -> {
                    if (!isMobile) {
                        item {
                            SettingRowItem(
                                title = "低配置模式",
                                value = if (lowMemoryMode) "已开启 · 关闭缩放和壁纸，使用小海报" else "已关闭 · 适用于低内存电视和机顶盒",
                                onClick = {
                                    val enabled = !lowMemoryMode
                                    if (Hawk.put(HawkConfig.TV_LOW_MEMORY_MODE, enabled)) {
                                        setLowMemoryMode(enabled)
                                        if (enabled) SingletonImageLoader.get(context).memoryCache?.clear()
                                    } else {
                                        Toast.makeText(context, "低配置模式保存失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                    item {
                        val themeName = TvBoxPalettes.getOrElse(themeIdx) { TvBoxPalettes[0] }.name
                        SettingRowItem(
                            title = "主题配色皮肤 (7 套实时切换)",
                            value = themeName,
                            onClick = { activeModal = SettingModal.THEME_PICKER }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "自定义全局壁纸",
                            value = if (lowMemoryMode) "已暂停显示，关闭低配置模式后恢复" else "选择本地图片或恢复默认壁纸",
                            enabled = !lowMemoryMode,
                            onClick = { activeModal = SettingModal.WALLPAPER_PICKER }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = if (isMobile) "首页推荐内容来源" else "点播默认栏目",
                            value = HistoryHelper.getHomeRecName(homeRec),
                            onClick = {
                                homeRec = (homeRec + 1) % 3
                                Hawk.put(HawkConfig.HOME_REC, homeRec)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = if (isMobile) "首页推荐排版样式" else "点播推荐排版样式",
                            value = if (homeRecGrid) "${if (isMobile) 3 else 4} 列海报网格" else "单行横向海报流",
                            onClick = {
                                homeRecGrid = !homeRecGrid
                                Hawk.put(HawkConfig.HOME_REC_STYLE, homeRecGrid)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "历史记录保留上限",
                            value = "${HistoryHelper.getHisNum(homeNumIdx)} 条",
                            onClick = {
                                homeNumIdx = (homeNumIdx + 1) % 5
                                Hawk.put(HawkConfig.HOME_NUM, homeNumIdx)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "启动应用后直接进入电视直播",
                            value = if (defaultEnterLive) "开启" else "关闭",
                            onClick = {
                                defaultEnterLive = !defaultEnterLive
                                Hawk.put(HawkConfig.HOME_DEFAULT_SHOW, defaultEnterLive)
                            }
                        )
                    }
                    if (!isMobile) {
                        item {
                            SettingRowItem(
                                title = "点播顶栏显示当前站点名称",
                                value = if (showSourceHeader) "显示" else "隐藏",
                                onClick = {
                                    showSourceHeader = !showSourceHeader
                                    Hawk.put(HawkConfig.HOME_SHOW_SOURCE, showSourceHeader)
                                }
                            )
                        }
                        item {
                            SettingRowItem(
                                    title = "首页搜索入口位置",
                                    value = if (searchInTop) "顶栏" else "功能栏",
                                    onClick = {
                                        searchInTop = !searchInTop
                                        Hawk.put(HawkConfig.HOME_SEARCH_POSITION, searchInTop)
                                    }
                                )
                            }
                            item {
                                SettingRowItem(
                                    title = "首页设置入口位置",
                                    value = if (menuInTop) "顶栏" else "功能栏",
                                    onClick = {
                                        menuInTop = !menuInTop
                                        Hawk.put(HawkConfig.HOME_MENU_POSITION, menuInTop)
                                }
                            )
                        }
                    }
                    item {
                        SettingRowItem(
                            title = "点击热播无 ID 卡片默认搜索模式",
                            value = if (fastSearchMode) "快速聚搜分栏页" else "标准聚合搜索页",
                            onClick = {
                                fastSearchMode = !fastSearchMode
                                Hawk.put(HawkConfig.FAST_SEARCH_MODE, fastSearchMode)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "界面语言 (Language)",
                            value = if (localeIdx == 0) "简体中文" else "English",
                            onClick = {
                                localeIdx = if (localeIdx == 0) 1 else 0
                                Hawk.put(HawkConfig.HOME_LOCALE, localeIdx)
                                LocaleHelper.setLocale(context, if (localeIdx == 0) "zh" else "")
                                AppEventBus.post(AppEvent.LocaleChanged(localeIdx))
                                Toast.makeText(context, "语言已切换", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }

                SettingCategory.NETWORK -> {
                    item {
                        val curDoh = dohList.getOrNull(dohIdx)
                        SettingRowItem(
                            title = "安全 DNS (DoH 防劫持)",
                            value = curDoh?.name ?: "关闭",
                            onClick = {
                                if (dohList.isNotEmpty()) {
                                    dohIdx = (dohIdx + 1) % dohList.size
                                    Hawk.put(HawkConfig.DOH_URL, dohIdx)
                                    OkGoHelper.init()
                                    dohList.getOrNull(dohIdx)?.let { OkHttp.get().setDoh(it) }
                                }
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "网页视频嗅探内核",
                            value = if (useSysWebView) "系统自带 WebView (推荐)" else "XWalkView 独立内核",
                            onClick = {
                                useSysWebView = !useSysWebView
                                Hawk.put(HawkConfig.PARSE_WEBVIEW, useSysWebView)
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "SOCKS5 代理服务器 (播放失败回退)",
                            value = proxyServer.ifEmpty { "未配置" },
                            onClick = { activeModal = SettingModal.PROXY_CONFIG }
                        )
                    }
                    item {
                        DownloadThreadSettings { label, onClick ->
                            SettingRowItem("每个视频的下载线程数", label, onClick = onClick)
                        }
                    }
                    item {
                        SettingRowItem(
                            title = "嗅探调试悬浮窗 (Debug 模式)",
                            value = if (debugOpen) "开启" else "关闭",
                            onClick = {
                                debugOpen = !debugOpen
                                Hawk.put(HawkConfig.DEBUG_OPEN, debugOpen)
                            }
                        )
                    }
                }

                SettingCategory.SYSTEM -> {
                    item {
                        SettingRowItem(
                            title = "数据备份与恢复",
                            value = "备份或还原订阅配置、观看历史、收藏夹至 /sdcard/tvbox_backup",
                            onClick = { activeModal = SettingModal.BACKUP_RESTORE }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "清理图片与播放器临时缓存",
                            value = "立即释放本地缓存空间（不影响已下载的离线剧集）",
                            onClick = {
                                scope.launch {
                                    val message = try {
                                        withContext(Dispatchers.IO) { FileUtils.cleanTemporaryCache() }
                                        "缓存已清理完毕"
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        "部分缓存暂时无法清理"
                                    }
                                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "恢复出厂设置 (重置应用)",
                            value = "清除所有配置、数据库并重启应用",
                            onClick = { activeModal = SettingModal.CONFIRM_RESET }
                        )
                    }
                    item {
                        SettingRowItem(
                            title = "关于 TVBox",
                            value = "版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})",
                            onClick = { activeModal = SettingModal.ABOUT }
                        )
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isMobile) 14.dp else 24.dp,
                vertical = if (isMobile) 10.dp else 16.dp
            )
    ) {
        val remoteAddrText = remember { ControlManager.get().getAddress(false).orEmpty() }
        if (isMobile) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    text = "返回",
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    compact = true,
                    onClick = {
                        AppEventBus.postRefresh(RefreshEvent.TYPE_REFRESH)
                        onBack()
                    }
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text("系统设置", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (remoteAddrText.isNotEmpty()) {
                        Text(
                            text = "局域网远控：$remoteAddrText",
                            color = Color(0x99FFFFFF),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SettingCategory.entries.forEach { cat ->
                    TvFilterChip(
                        text = cat.shortLabel,
                        modifier = Modifier.weight(1f).height(38.dp),
                        selected = selectedCat == cat,
                        onClick = { selectedCat = cat }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            settingsListContent(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        text = "返回",
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        compact = true,
                        onClick = {
                            AppEventBus.postRefresh(RefreshEvent.TYPE_REFRESH)
                            onBack()
                        }
                    )
                    Text("系统设置", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    text = "远程配置地址：$remoteAddrText",
                    color = Color(0xAAFFFFFF),
                    fontSize = 13.sp
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // 左栏设置分类菜单
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .width(210.dp)
                        .fillMaxHeight()
                        .background(Color(0x88161924), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    SettingCategory.entries.forEach { cat ->
                        TvFocusableSurface(
                            onClick = { selectedCat = cat },
                            selected = selectedCat == cat,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = cat.label,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = if (selectedCat == cat) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }

                // 右栏设置项列表
                settingsListContent(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }

    // ====== 设置弹窗集 ======
    when (activeModal) {
        SettingModal.LIVE_CONFIG -> {
            val newUrl = liveRequest
            if (newUrl != null) {
                val loader = remember(newUrl) { SubscriptionLoader() }
                LaunchedEffect(newUrl) {
                    liveDraft = newUrl
                    try {
                        val groups = if (newUrl.isBlank()) emptyList() else loader.loadLive(newUrl)
                        if (liveRequest != newUrl) return@LaunchedEffect
                        liveUrl = newUrl
                        saveUrlWithHistory(HawkConfig.LIVE_URL, HawkConfig.LIVE_HISTORY, newUrl)
                        activeModal = SettingModal.NONE
                        val label = if (groups.isEmpty()) "已移除独立直播订阅" else "已读取 ${groups.sumOf { it.liveChannels.size }} 个频道，将合并到频道表"
                        Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                        if (configureLive) onBack()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (liveRequest != newUrl) return@LaunchedEffect
                        liveFailure = (e as? SubscriptionLoader.Failure)?.message ?: "无法加载直播列表，请检查地址或文件授权"
                    }
                    liveRequest = null
                }
                TvAdaptiveDialog("正在加载直播列表", onDismiss = { liveRequest = null; loader.cancel() }, dismissLabel = "取消") {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else {
                UrlInputWithQrDialog(
                    title = "直播订阅", initialValue = liveDraft, hint = "支持 TXT、M3U 和含 lives 的 JSON。自动并入同一频道表，留空只移除这份订阅。",
                    extensions = setOf("txt", "m3u", "m3u8", "json"), error = liveFailure,
                    onDraftChange = { liveFailure = null },
                    onConfirm = { liveRequest = it },
                    onDismiss = { if (configureLive) onBack() else activeModal = SettingModal.NONE }
                )
            }
        }
        SettingModal.EPG_CONFIG -> {
            UrlInputWithQrDialog(
                title = "配置 EPG 电子节目单地址",
                initialValue = epgUrl,
                hint = "例如 https://epg.112114.xyz/",
                onConfirm = { newUrl ->
                    epgUrl = newUrl
                    saveUrlWithHistory(HawkConfig.EPG_URL, HawkConfig.EPG_HISTORY, newUrl)
                    ApiConfig.putEPGHistory(newUrl)
                    activeModal = SettingModal.NONE
                },
                onDismiss = { activeModal = SettingModal.NONE }
            )
        }
        SettingModal.PROXY_CONFIG -> {
            UrlInputWithQrDialog(
                title = "配置 SOCKS5 代理服务器",
                initialValue = proxyServer,
                hint = "格式 host:port，多个用逗号分隔",
                onConfirm = { newProxy ->
                    proxyServer = newProxy
                    Hawk.put(HawkConfig.PROXY_SERVER, newProxy)
                    OkHttp.get().setProxy(newProxy)
                    activeModal = SettingModal.NONE
                },
                onDismiss = { activeModal = SettingModal.NONE }
            )
        }
        SettingModal.HOME_SOURCE_PICKER -> SourcePickerDialog(
            currentKey = subscriptions.home.key.orEmpty(),
            onSelect = { subscriptions.selectSite(it); activeModal = SettingModal.NONE },
            onEditSubscription = { activeModal = SettingModal.NONE; subscriptions.edit() },
            onDismiss = { activeModal = SettingModal.NONE }
        )
        SettingModal.PARSE_PICKER -> {
            val parses = remember(config) { config.parseBeanList.orEmpty() }
            TvAdaptiveDialog(
                title = "选择默认 VIP 解析接口",
                width = 580.dp,
                onDismiss = { activeModal = SettingModal.NONE }
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isMobile) 2 else 3),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(260.dp)
                ) {
                    if (parses.isEmpty()) item { Text("当前订阅没有解析接口", color = Color.LightGray) }
                    items(parses.size) { idx ->
                        val pb = parses[idx]
                        TvActionButton(
                            text = pb.name ?: "解析",
                            selected = pb.name == defaultParseName,
                            compact = true,
                            onClick = {
                                ApiConfig.get().setDefaultParse(pb)
                                defaultParseName = pb.name ?: "默认"
                                activeModal = SettingModal.NONE
                            }
                        )
                    }
                }
            }
        }
        SettingModal.THEME_PICKER -> {
            TvAdaptiveDialog(
                title = "选择主题配色 (即时生效)",
                width = 560.dp,
                onDismiss = { activeModal = SettingModal.NONE }
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isMobile) 2 else 3),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.height(220.dp)
                ) {
                    items(TvBoxPalettes.size) { idx ->
                        val pal = TvBoxPalettes[idx]
                        TvFocusableSurface(
                            onClick = {
                                themeIdx = idx
                                Hawk.put(HawkConfig.THEME_SELECT, idx)
                                AppEventBus.post(AppEvent.ThemeChanged(idx))
                                activeModal = SettingModal.NONE
                            },
                            selected = idx == themeIdx,
                            contentPadding = PaddingValues(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Spacer(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(pal.primary)
                                )
                                Text(pal.name, color = Color.White, fontSize = 14.sp)
                            }
                        }
                    }
                }
            }
        }
        SettingModal.WALLPAPER_PICKER -> {
            var showLocalImgChooser by remember { mutableStateOf(false) }
            if (showLocalImgChooser) {
                ComposeFileChooserDialog(
                    title = "选择本地壁纸图片",
                    selectDirectoryOnly = false,
                    allowedExtensions = setOf("jpg", "jpeg", "png", "webp"),
                    onSelected = { imgFile ->
                        val wpDest = File(context.filesDir, "wp")
                        FileUtils.copyFile(imgFile, wpDest)
                        AppEventBus.post(AppEvent.WallpaperChanged())
                        activeModal = SettingModal.NONE
                        Toast.makeText(context, "自定义壁纸已生效", Toast.LENGTH_SHORT).show()
                    },
                    onDismiss = { showLocalImgChooser = false }
                )
            } else {
                TvAdaptiveDialog(
                    title = "全局壁纸管理",
                    width = 460.dp,
                    onDismiss = { activeModal = SettingModal.NONE }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvActionButton(
                            text = "从本地存储选择图片作为壁纸",
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { showLocalImgChooser = true }
                        )
                        TvActionButton(
                            text = "恢复默认 / 订阅源壁纸",
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                File(context.filesDir, "wp").takeIf { it.exists() }?.delete()
                                AppEventBus.post(AppEvent.WallpaperChanged())
                                activeModal = SettingModal.NONE
                                Toast.makeText(context, "已恢复默认壁纸", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }
            }
        }
        SettingModal.BACKUP_RESTORE -> {
            BackupRestoreComposeDialog(
                activity = activity,
                onDismiss = { activeModal = SettingModal.NONE }
            )
        }
        SettingModal.CONFIRM_RESET -> {
            TvAdaptiveDialog(
                title = "确认重置应用？",
                width = 460.dp,
                onDismiss = { activeModal = SettingModal.NONE }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        text = "此操作将清空所有已配置的接口地址、历史记录、收藏夹和本地缓存，并立即重启应用。",
                        color = Color(0xFFFFCDD2),
                        fontSize = 14.sp
                    )
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TvActionButton(
                            text = "确认清空并重启",
                            selected = true,
                            onClick = { DefaultConfig.resetApp(context) }
                        )
                    }
                }
            }
        }
        SettingModal.ABOUT -> {
            TvAdaptiveDialog(
                title = "关于 TVBox",
                width = 520.dp,
                onDismiss = { activeModal = SettingModal.NONE }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("应用包名：${BuildConfig.APPLICATION_ID}", color = Color.White, fontSize = 14.sp)
                    Text("软件版本：${BuildConfig.VERSION_NAME}", color = Color.White, fontSize = 14.sp)
                    Text("架构特性：Jetpack Compose 单 Activity 双模架构 · 纯 Media3 ExoPlayer (NextLib FFmpeg 16KB 对齐) · QuickJS & CatVod DEX 动态重映射兼容引擎", color = Color(0xBBFFFFFF), fontSize = 13.sp)
                }
            }
        }
        SettingModal.NONE -> {}
    }
}

@Composable
private fun SettingRowItem(
    title: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val isMobile = LocalIsMobile.current
    TvFocusableSurface(
        onClick = onClick,
        enabled = enabled,
        focusScale = 1.015f,
        defaultBg = Color(0x17FFFFFF),
        contentPadding = PaddingValues(
            horizontal = if (isMobile) 14.dp else 16.dp,
            vertical = if (isMobile) 12.dp else 13.dp
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (isMobile) {
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = value,
                    color = Color(0xBBFFFFFF),
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(0.45f)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = value,
                    color = Color(0xCCFFFFFF),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.55f)
                )
            }
        }
    }
}

@Composable
private fun BackupRestoreComposeDialog(
    activity: Activity?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var backups by remember { mutableStateOf(emptyList<String>()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var confirmRestore by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var granted by remember { mutableStateOf(XXPermissions.isGranted(context, DefaultConfig.StoragePermissionGroup())) }

    fun perform(label: String, restart: Boolean = false, action: () -> Unit = {}) {
        if (busy != null) return
        busy = label
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                if (restart) {
                    // singleTask 收到 CLEAR_TOP 后还在旧进程里，立即 kill 会把新页面一并杀掉。
                    runCatching {
                        ApiConfig.resetAfterRestore()
                        OkGoHelper.init()
                        LocaleHelper.setLocale(context, if (Hawk.get(HawkConfig.HOME_LOCALE, 0) == 0) "zh" else "")
                        val host = checkNotNull(activity)
                        host.startActivity(Intent.makeRestartActivityTask(host.componentName))
                        Toast.makeText(context, "恢复成功", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, "数据已恢复，请手动重启应用", Toast.LENGTH_LONG).show()
                    }
                } else {
                    if (label != "读取存档") Toast.makeText(context, "${label}成功", Toast.LENGTH_SHORT).show()
                    busy = "读取存档"
                    backups = withContext(Dispatchers.IO) { LocalBackup.list() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Toast.makeText(context, "${busy}失败：${e.message ?: "请检查存档和存储空间"}", Toast.LENGTH_LONG).show()
            } finally {
                busy = null
            }
        }
    }

    LaunchedEffect(granted) { if (granted) perform("读取存档") }

    val toDelete = confirmDelete
    if (toDelete != null) {
        TvAdaptiveDialog("删除这个存档？", width = 460.dp, dismissLabel = "取消", onDismiss = { confirmDelete = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(toDelete, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TvActionButton("确认删除存档", onClick = {
                    confirmDelete = null
                    perform("删除存档") { LocalBackup.delete(toDelete) }
                })
            }
        }
        return
    }
    val selected = confirmRestore
    if (selected != null) {
        TvAdaptiveDialog(
            title = "确认恢复存档？",
            width = 460.dp,
            dismissLabel = "取消",
            onDismiss = { confirmRestore = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(selected, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "将用存档中的配置、观看历史、收藏、网盘和搜索记录覆盖本机数据，随后重新打开应用。本机缓存和下载任务不变。请先暂停下载，仅恢复可信存档。",
                    color = Color(0xFFFFCDD2), fontSize = 14.sp
                )
                TvActionButton(
                    text = "确认恢复并重启",
                    onClick = {
                        confirmRestore = null
                        perform("恢复存档", restart = true) { LocalBackup.restore(context, selected) }
                    }
                )
            }
        }
        return
    }
    TvAdaptiveDialog(
        title = "数据备份与恢复",
        width = 580.dp,
        onDismiss = { if (busy == null) onDismiss() }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("/sdcard/tvbox_backup", color = Color(0xBBFFFFFF), fontSize = 13.sp)
            if (busy != null) {
                Text("正在${busy}…", color = Color.White, fontSize = 14.sp)
                return@Column
            }
            if (!granted) {
                TvActionButton(
                    text = "授权访问备份目录",
                    selected = true,
                    onClick = {
                        if (activity != null) {
                            XXPermissions.with(activity).permission(DefaultConfig.StoragePermissionGroup()).request { _, all ->
                                granted = all
                                if (!all) Toast.makeText(context, "未获得存储权限", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                )
                return@Column
            }
            TvActionButton(
                text = "立即新建备份",
                selected = true,
                onClick = { perform("新建备份") { LocalBackup.create(context) } }
            )
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
            ) {
                if (backups.isEmpty()) {
                    item { Text("暂无本地备份存档", color = Color(0x88FFFFFF), fontSize = 13.sp) }
                } else {
                    items(backups, key = { it }) { dirName ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TvFocusableSurface(
                                onClick = { if (busy == null) confirmRestore = dirName },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(dirName, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            TvActionButton(
                                text = "删除",
                                icon = Icons.Default.Delete,
                                compact = true,
                                onClick = { if (busy == null) confirmDelete = dirName }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun saveUrlWithHistory(key: String, historyKey: String, url: String) {
    Hawk.put(key, url)
    if (url.isNotEmpty()) {
        val list = Hawk.get<ArrayList<String>>(historyKey, ArrayList())
        list.remove(url)
        list.add(0, url)
        while (list.size > 20) list.removeAt(list.lastIndex)
        Hawk.put(historyKey, list)
    }
}
