package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.MainActivity
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.api.SubscriptionLoader
import com.quick.tvbox.bean.LiveChannelGroup
import com.quick.tvbox.bean.LiveChannelItem
import com.quick.tvbox.player.compose.ComposeVideoPlayer
import com.quick.tvbox.player.compose.OsdAction
import com.quick.tvbox.player.compose.PlayerUnlockOverlay
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.LiveQuality
import com.quick.tvbox.player.engine.LiveVideoTrack
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.EpgUtil
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import com.quick.tvbox.util.live.CctvProgramme
import com.quick.tvbox.util.live.CctvSchedule
import com.quick.tvbox.util.live.LiveChannelGuide
import com.quick.tvbox.util.live.LiveInfoAction
import com.quick.tvbox.util.live.LiveNumberEntry
import com.quick.tvbox.util.live.LiveStation
import com.quick.tvbox.util.live.TxtSubscribe
import com.quick.tvbox.util.live.liveChannelStep
import com.quick.tvbox.util.live.liveInfoAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class LiveEpgEntry(
    val start: String,
    val end: String,
    val title: String
)

private val LIVE_SCALE_NAMES = listOf("默认适应", "16:9", "4:3", "填充拉伸", "原始尺寸", "居中裁剪")
private val TIMEOUT_SEC_OPTIONS = listOf(5, 8, 10, 15, 20, 30)

/**
 * 电视直播全屏页（全量替代原 LivePlayActivity）：
 * - 内置、点播和独立订阅共用一张频道表；分组仅用于核验密码。
 * - 右侧直播设置抽屉：清晰度、备用线路、画面比例、换台方向等。
 * - 电视确定先看频道信息、再按打开台表，INFO 刷新信息；上下换台、左右切源、菜单设置、数字直达。
 */
@Composable
fun LivePlayScreen(
    config: ApiConfig,
    onConfigure: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val isMobile = LocalIsMobile.current

    DisposableEffect(activity) {
        MainActivity.setLandscapeFullscreen(activity, true)
        onDispose {
            MainActivity.setLandscapeFullscreen(activity, false)
        }
    }
    val engine = remember { ExoPlayerEngine.getShared(context) }
    val uiState by engine.uiState.collectAsState()
    val rootFocusRequester = remember { FocusRequester() }

    val standalone = remember { Hawk.get(HawkConfig.LIVE_URL, "") }
    var guide by remember { mutableStateOf(LiveChannelGuide(emptyList())) }
    var listError by remember { mutableStateOf<String?>(null) }
    var loadingLists by remember { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(config, retry) {
        listError = null
        loadingLists = true
        val groups = mutableListOf<LiveChannelGroup>()
        val urls = (listOf(standalone) + config.liveUrls).filter { it.isNotBlank() }.distinct()
        suspend fun load(address: String?): List<LiveChannelGroup>? = try {
            val loader = SubscriptionLoader()
            if (address == null) loader.loadBuiltInLive() else loader.loadLive(address)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

        val base = load(null)
        groups.addAll(base.orEmpty())
        groups.addAll(config.channelGroupList)
        // 内置台先可选。外部请求按配置顺序合并，不按网络返回顺序编号，也不读取历史订阅。
        if (guide.all.isEmpty() && groups.isNotEmpty() && urls.isNotEmpty()) {
            guide = withContext(Dispatchers.Default) { LiveChannelGuide(groups) }
        }
        var failed = if (base == null) 1 else 0
        for (batch in urls.chunked(3)) {
            val results = batch.map { async { load(it) } }.awaitAll()
            for (result in results) if (result == null) failed++ else groups.addAll(result)
        }
        guide = withContext(Dispatchers.Default) { LiveChannelGuide(groups) }
        loadingLists = false
        listError = when {
            guide.all.isEmpty() -> "暂无可用频道，请检查直播配置"
            failed > 0 -> "$failed 份频道数据加载失败，其他频道仍可使用"
            else -> null
        }
    }
    if (guide.all.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (listError == null) CircularProgressIndicator()
                Text(listError ?: "正在加载直播频道", color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (listError != null) TvActionButton("配置直播订阅", onClick = onConfigure)
                    TvActionButton("返回", onClick = onBack)
                    if (listError != null) TvActionButton("重试", onClick = { retry++ })
                }
            }
        }
        return
    }
    val skipPassword = remember { Hawk.get(HawkConfig.LIVE_SKIP_PASSWORD, false) }
    var unlockedGroups by remember { mutableStateOf(emptySet<LiveChannelGroup>()) }
    fun isLocked(group: LiveChannelGroup) = !skipPassword && group !in unlockedGroups && !group.groupPassword.isNullOrEmpty()
    val available = remember(guide, unlockedGroups) { guide.all.filterNot { isLocked(it.group) } }
    val playbackOwner = remember { Any() }
    var channelAttempt by remember { mutableIntStateOf(0) }
    var restricted by remember { mutableStateOf(false) }
    val resolver = remember(playbackOwner) {
        PlayUrlResolver(
            hostActivityProvider = { activity },
            onStatus = { tip, error ->
                if (engine.ownsPlayback(playbackOwner)) {
                    if (error) engine.setErrorStatus(tip) else engine.setResolvingStatus(tip)
                }
            },
            onResolved = { media ->
                if (engine.ownsPlayback(playbackOwner)) {
                    engine.playMedia(media.url, headers = media.headers, useCache = false, live = true)
                }
            }
        )
    }

    var playing by remember { mutableStateOf<LiveStation?>(null) }
    var previousNumber by remember { mutableIntStateOf(0) }

    var showLeftChannelDrawer by remember { mutableStateOf(false) }
    var showRightSettingsDrawer by remember { mutableStateOf(false) }
    var showQuality by remember(uiState.mediaGeneration) { mutableStateOf(false) }
    var showSchedule by remember { mutableStateOf(false) }
    val resolution = if (uiState.videoWidth > 0 && uiState.videoHeight > 0 && uiState.liveQuality != null) {
        "${uiState.videoWidth} × ${uiState.videoHeight}"
    } else null
    // 手机沿用播放时触发的横幅；电视的 INFO / 确定单独计时，不改变播放代次。
    var showInfoBanner by remember { mutableStateOf(true) }
    var bannerTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var tvInfoRequest by remember { mutableStateOf<Any?>(null) }
    fun showTvInfo() { if (playing != null) tvInfoRequest = Any() }
    var touchLocked by remember(uiState.mediaGeneration) { mutableStateOf(false) }

    var pendingUnlock by remember { mutableStateOf<LiveStation?>(null) }
    var passwordInput by remember { mutableStateOf("") }

    var numberEntry by remember { mutableStateOf<LiveNumberEntry?>(null) }
    var showTouchPad by remember { mutableStateOf(false) }

    fun lockTouch() {
        showRightSettingsDrawer = false
        showInfoBanner = false
        numberEntry = null
        touchLocked = true
    }

    LifecycleStartEffect(uiState.mediaGeneration) {
        onStopOrDispose { touchLocked = false }
    }
    LaunchedEffect(uiState.errorMsg) {
        if (!uiState.errorMsg.isNullOrEmpty()) {
            touchLocked = false
            if (!isMobile) showTvInfo()
        }
    }

    var channelReverse by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false)) }
    var showNetSpeed by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_SHOW_NET_SPEED, true)) }
    var showClock by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_SHOW_TIME, true)) }
    var timeoutIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2).coerceIn(0, TIMEOUT_SEC_OPTIONS.lastIndex)) }

    var clockText by remember { mutableStateOf("") }
    var netSpeedText by remember { mutableStateOf("0 KB/s") }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun currentChannel(): LiveChannelItem? = playing?.channel

    fun buildLiveHeaders(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            val arr = ApiConfig.get().livePlayHeaders
            if (arr != null) {
                for (el in arr) {
                    val obj = el.asJsonObject
                    val k = obj.get("key")?.asString
                    val v = obj.get("value")?.asString
                    if (!k.isNullOrEmpty() && v != null) map[k] = v
                }
            }
        } catch (_: Throwable) {
        }
        return map
    }

    fun playChannel(station: LiveStation) {
        if (!engine.ownsPlayback(playbackOwner)) return
        val grp = station.group
        if (isLocked(station.group)) {
            pendingUnlock = station
            passwordInput = ""
            return
        }
        val ch = station.channel
        channelAttempt++
        restricted = false
        playing?.let { if (it.number != station.number) previousNumber = it.number }
        playing = station

        HawkUtils.setLastLiveChannelGroup(grp.groupName.orEmpty())
        HawkUtils.setLastLiveChannel(ch.channelName.orEmpty())

        val rawUrl = DefaultConfig.checkReplaceProxy(ch.url.orEmpty())
        val title = "${ch.channelNum}. ${ch.channelName}  [${ch.sourceIndex + 1}/${ch.sourceNum.coerceAtLeast(1)}]"
        engine.setTitle(title)
        if (isMobile) {
            showInfoBanner = true
            bannerTick = System.currentTimeMillis()
        } else {
            showTvInfo()
        }
        val page = TxtSubscribe.livePage(rawUrl)
        if (page != null) {
            engine.stop()
            val attempt = channelAttempt
            resolver.resolveLivePage(page) {
                if (engine.ownsPlayback(playbackOwner) && attempt == channelAttempt) {
                    engine.stop()
                    restricted = true
                    tvInfoRequest = null // 电视常驻限播卡已展示时段，不重复叠加自动横幅。
                }
            }
            return
        }
        resolver.cancelPending()
        if (rawUrl.isNotEmpty() && !rawUrl.startsWith("web+", ignoreCase = true)) {
            engine.playMedia(url = rawUrl, headers = buildLiveHeaders(), live = true)
        } else {
            engine.stop()
            engine.setErrorStatus("该频道暂无可用播放源")
        }
    }

    // 仅电视重复选到本台时只显示信息。手机重选、手动重试、切源及节目交接仍走 playChannel。
    fun selectChannel(station: LiveStation) {
        if (!isMobile && station == playing && !isLocked(station.group)) showTvInfo() else playChannel(station)
    }

    fun confirmNumber() {
        val digits = numberEntry?.digits.orEmpty()
        numberEntry = null
        if (digits.isEmpty()) return
        val station = guide.byNumber(digits)
        if (station == null) {
            Toast.makeText(context, "没有该台号，请输入 1–${guide.all.size}", Toast.LENGTH_SHORT).show()
        } else {
            showTouchPad = false
            selectChannel(station)
        }
    }

    fun stepSource(next: Boolean) {
        val station = playing ?: return
        val ch = station.channel
        if (ch.sourceNum <= 1) {
            Toast.makeText(context, "当前频道仅有 1 条线路", Toast.LENGTH_SHORT).show()
            return
        }
        if (next) ch.nextSource() else ch.preSource()
        playChannel(station)
    }

    // 先绑定再起播，旧页面退出时不得清掉新页面的回调或媒体。
    DisposableEffect(playbackOwner) {
        engine.bindPlayback(playbackOwner, onReplaced = { resolver.cancelPending() }, onErrorRetry = {
            val ch = currentChannel()
            if (ch != null && ch.sourceNum > 1 && ch.sourceIndex < ch.sourceNum - 1) {
                stepSource(next = true)
                true
            } else {
                false
            }
        })
        onDispose {
            resolver.release(stopP2P = false)
            engine.unbindPlayback(playbackOwner)
        }
    }

    // 后到的订阅只补充线路和台号，不抢走已经在播的台。
    LaunchedEffect(guide, loadingLists) {
        val active = playing
        if (active != null) {
            val replacement = available.firstOrNull { it.channel.channelName == active.channel.channelName &&
                active.channel.url in it.channel.channelUrls }
            if (replacement != null) {
                replacement.channel.sourceIndex = replacement.channel.channelUrls.indexOf(active.channel.url)
                playing = replacement
            } else if (!loadingLists) available.firstOrNull()?.let(::playChannel)
            return@LaunchedEffect
        }
        val lastGroup = HawkUtils.getLastLiveChannelGroup()
        val lastCh = HawkUtils.getLastLiveChannel().ifEmpty { Hawk.get(HawkConfig.BUILTIN_LIVE_CHANNEL, "") }
        val previous = available.firstOrNull { it.channel.channelName == lastCh && it.group.groupName == lastGroup }
            ?: available.firstOrNull { it.channel.channelName == lastCh }
        if (previous == null && lastCh.isNotBlank() && loadingLists) {
            delay(1800L)
            if (playing != null) return@LaunchedEffect
        }
        if (pendingUnlock == null) playChannel(previous ?: available.firstOrNull() ?: guide.all.first())
    }

    // 同一频道切换备用线路也要重新计时。
    LaunchedEffect(uiState.isBuffering, channelAttempt, timeoutIdx) {
        if (uiState.isBuffering && !restricted) {
            val attempt = channelAttempt
            val sec = TIMEOUT_SEC_OPTIONS.getOrElse(timeoutIdx) { 10 }
            delay(sec * 1000L)
            if (!restricted && engine.ownsPlayback(playbackOwner) && attempt == channelAttempt &&
                engine.uiState.value.isBuffering && !engine.uiState.value.isPlaying
            ) {
                val ch = currentChannel()
                if (ch != null && ch.sourceNum > 1) {
                    Toast.makeText(context, "连接超时，自动切换备用源", Toast.LENGTH_SHORT).show()
                    stepSource(next = true)
                }
            }
        }
    }

    if (isMobile) {
        LaunchedEffect(showInfoBanner, bannerTick) {
            if (showInfoBanner) {
                delay(4000L)
                showInfoBanner = false
            }
        }
    } else {
        LaunchedEffect(tvInfoRequest) {
            val request = tvInfoRequest ?: return@LaunchedEffect
            delay(4000L)
            if (request === tvInfoRequest) tvInfoRequest = null
        }
    }

    // 遥控输入不切换焦点。新数字、退格、取消或手动换台都会撤销旧计时。
    LaunchedEffect(numberEntry, showTouchPad) {
        val entered = numberEntry ?: return@LaunchedEffect
        if (showTouchPad) return@LaunchedEffect
        delay(entered.timeoutMs)
        if (numberEntry === entered && !showTouchPad) confirmNumber()
    }

    // 实时时钟与网速浮层
    LaunchedEffect(Unit) {
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        while (isActive) {
            now = System.currentTimeMillis()
            clockText = sdf.format(Date(now))
            if (showNetSpeed) netSpeedText = engine.sampleNetSpeedText()
            delay(1000L)
        }
    }

    // 节目时段跟随实际频道，而不是台表焦点。央视节目表以北京时间为准。
    val activeChName = currentChannel()?.channelName.orEmpty()
    val cctvId = remember(playing) {
        currentChannel()?.channelUrls?.firstNotNullOfOrNull { CctvSchedule.channel(TxtSubscribe.livePage(it)) }
    }
    val day = remember(now / 60_000) { CctvSchedule.date(now) }
    var programmes by remember(activeChName, cctvId) { mutableStateOf(emptyList<CctvProgramme>()) }
    var epgItems by remember(activeChName, cctvId) { mutableStateOf(emptyList<LiveEpgEntry>()) }
    var epgLoading by remember(activeChName, cctvId) { mutableStateOf(true) }
    LaunchedEffect(activeChName, cctvId, day, channelAttempt) {
        if (activeChName.isBlank()) return@LaunchedEffect
        epgLoading = true
        delay(250) // 连续换台时不为每个过路频道发送请求。
        val at = System.currentTimeMillis()
        if (cctvId != null) {
            val schedule = withContext(Dispatchers.IO) { CctvSchedule.load(cctvId, at) }
            programmes = schedule
            epgItems = schedule.map { LiveEpgEntry(CctvSchedule.time(it.start), CctvSchedule.time(it.end), it.title) }
        } else {
            epgItems = withContext(Dispatchers.IO) { fetchChannelEpg(activeChName) }
        }
        epgLoading = false
    }
    val currentProgram = programmes.firstOrNull { it.contains(now) }
    val nextProgram = programmes.firstOrNull { it.start > now }
    val time = clockText.take(5)
    val otherProgram = if (cctvId == null && time.isNotEmpty()) epgItems.firstOrNull {
        val start = it.start.take(5)
        val end = it.end.take(5)
        start.length == 5 && end.length == 5 && (if (end < start) time >= start || time < end else time >= start && time < end)
    } else null
    val programmeLabel = remember(currentProgram, otherProgram) {
        currentProgram?.let { "${it.slot}  ${it.title}" } ?: otherProgram?.let { "${it.start}–${it.end}  ${it.title}" }
    }
    val nextLabel = if (isMobile) {
        // 手机仅限播卡展示央视下一档，原底部横幅只显示当前节目。
        nextProgram?.takeIf { restricted }?.let { "${it.slot}  ${it.title}" }
    } else remember(nextProgram, cctvId, epgItems, time) {
        if (cctvId != null) nextProgram?.let { "${it.slot}  ${it.title}" }
        else if (time.isBlank()) null
        else epgItems.firstOrNull { it != otherProgram && it.title.isNotBlank() && it.start.length >= 5 && it.start.take(5) > time }
            ?.let { "${it.start}  ${it.title}" }
    }

    // 节目结束只代表可以再检查一次，不保证下一档可以网络播放。切台即取消。
    LaunchedEffect(restricted, channelAttempt, programmes) {
        if (!restricted || cctvId == null) return@LaunchedEffect
        val boundary = currentProgram?.end ?: nextProgram?.start ?: return@LaunchedEffect
        val attempt = channelAttempt
        delay((boundary - System.currentTimeMillis()).coerceAtLeast(0L) + 1500L)
        if (restricted && channelAttempt == attempt && engine.ownsPlayback(playbackOwner)) playing?.let(::playChannel)
    }

    fun openChannels() {
        numberEntry = null
        tvInfoRequest = null
        showLeftChannelDrawer = true
    }

    fun openTouchPad() {
        showLeftChannelDrawer = false
        showRightSettingsDrawer = false
        showTouchPad = true
    }

    fun handleNumberKey(event: KeyEvent): Boolean {
        val next = guide.numberKey(event.keyCode, numberEntry) ?: return false
        if (event.repeatCount == 0) {
            showLeftChannelDrawer = false
            showRightSettingsDrawer = false
            showTouchPad = false
            tvInfoRequest = null
            numberEntry = next
        }
        return true
    }

    LaunchedEffect(showLeftChannelDrawer, showRightSettingsDrawer, pendingUnlock, showTouchPad) {
        if (!showLeftChannelDrawer && !showRightSettingsDrawer && pendingUnlock == null && !showTouchPad) {
            rootFocusRequester.requestFocus()
        }
    }

    BackHandler {
        when {
            pendingUnlock != null -> pendingUnlock = null
            numberEntry != null -> numberEntry = null
            showLeftChannelDrawer -> showLeftChannelDrawer = false
            showRightSettingsDrawer -> showRightSettingsDrawer = false
            touchLocked -> touchLocked = false
            !isMobile && tvInfoRequest != null -> tvInfoRequest = null
            else -> onBack()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(rootFocusRequester)
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = ev.nativeKeyEvent.keyCode
                if (pendingUnlock != null || touchLocked || showTouchPad || showQuality || showSchedule) {
                    return@onPreviewKeyEvent false
                }
                if (handleNumberKey(ev.nativeKeyEvent)) return@onPreviewKeyEvent true
                if (code == KeyEvent.KEYCODE_LAST_CHANNEL) {
                    if (ev.nativeKeyEvent.repeatCount == 0) {
                        numberEntry = null
                        showLeftChannelDrawer = false
                        showRightSettingsDrawer = false
                        guide.byNumber(previousNumber.toString())?.let(::selectChannel)
                    }
                    return@onPreviewKeyEvent true
                }
                // 频道键始终按台号增减，方向键在抽屉内仅移动焦点。
                val channelKey = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN ||
                    code == KeyEvent.KEYCODE_PAGE_UP || code == KeyEvent.KEYCODE_PAGE_DOWN
                if ((showLeftChannelDrawer || showRightSettingsDrawer) && !channelKey) return@onPreviewKeyEvent false
                val delta = liveChannelStep(code, channelReverse)
                if (delta != null) {
                    numberEntry = null
                    showLeftChannelDrawer = false
                    showRightSettingsDrawer = false
                    guide.step(playing, delta, available)?.let(::selectChannel)
                    return@onPreviewKeyEvent true
                }
                if (isMobile) {
                    // 手机外接按键仍直接选台，不接管 INFO。
                    if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                        if (ev.nativeKeyEvent.repeatCount == 0) {
                            if (numberEntry != null) confirmNumber() else openChannels()
                        }
                        return@onPreviewKeyEvent true
                    }
                } else {
                    // 错误和限播提示已在屏幕上，确定可直接换台；INFO 仍能查看节目时段。
                    val action = liveInfoAction(
                        code, enteringNumber = numberEntry != null,
                        detailsVisible = playing == null || tvInfoRequest != null || restricted || !uiState.errorMsg.isNullOrEmpty()
                    )
                    if (action != null) {
                        if (ev.nativeKeyEvent.repeatCount == 0) {
                            when (action) {
                                LiveInfoAction.CONFIRM_NUMBER -> confirmNumber()
                                LiveInfoAction.SHOW_INFO -> showTvInfo()
                                LiveInfoAction.OPEN_CHANNELS -> openChannels()
                            }
                        }
                        return@onPreviewKeyEvent true
                    }
                }
                when (code) {
                    KeyEvent.KEYCODE_DEL -> numberEntry = numberEntry?.backspace()
                    KeyEvent.KEYCODE_MENU -> {
                        numberEntry = null
                        tvInfoRequest = null
                        showRightSettingsDrawer = true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        numberEntry = null
                        stepSource(next = code == KeyEvent.KEYCODE_DPAD_RIGHT)
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .focusable()
    ) {
        ComposeVideoPlayer(
            engine = engine,
            enableTouchGestures = !touchLocked && !showLeftChannelDrawer && !showRightSettingsDrawer,
            onSingleTap = {
                if (showLeftChannelDrawer || showRightSettingsDrawer) {
                    showLeftChannelDrawer = false
                    showRightSettingsDrawer = false
                } else {
                    openChannels()
                }
            },
            onDoubleTap = { numberEntry = null; showRightSettingsDrawer = !showRightSettingsDrawer },
            modifier = Modifier.fillMaxSize()
        )

        val infoVisible = if (isMobile) {
            !restricted && (showInfoBanner || uiState.errorMsg != null) && !touchLocked && !showLeftChannelDrawer && !showRightSettingsDrawer
        } else {
            tvInfoRequest != null && !touchLocked && !showLeftChannelDrawer && !showRightSettingsDrawer &&
                !showTouchPad && pendingUnlock == null && numberEntry == null
        }
        if (restricted) {
            Column(Modifier.align(Alignment.Center).width(560.dp).padding(bottom = if (infoVisible) 140.dp else 0.dp).padding(20.dp)
                .background(Color(0xF2151925), RoundedCornerShape(16.dp)).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text("${playing?.number}   $activeChName", color = Color(0xFFFFCA28), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("当前时段暂不支持网络播放", color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                val zone = if (cctvId != null) "（北京时间）" else ""
                Text(programmeLabel?.let { "本档$zone  $it" } ?: if (epgLoading) "正在查询节目时段…" else "暂未获取到本档节目时段",
                    color = Color.White, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                nextLabel?.let {
                    Text("下档  $it", color = Color(0xFFCED5E3), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(if (currentProgram != null || nextProgram != null) "恢复时间未公布，节目交接时自动重试。" else "恢复时间未公布，可在菜单里重试。",
                    color = Color(0xFFACB4C4), fontSize = 13.sp)
                Text(if (isMobile) "单击选台 · 双击设置" else "确定打开频道表 · 上下换台 · 菜单重试", color = Color(0xFFACB4C4), fontSize = 13.sp)
            }
        } else if (playing == null && loadingLists) {
            Text("正在载入上次观看的频道…", Modifier.align(Alignment.Center), color = Color.White)
        }

        // 右上角只回显正在输入的台号，时钟、网速暂时让位，不遮挡画面中央。
        Box(Modifier.align(Alignment.TopEnd).padding(20.dp)) {
            val entry = numberEntry
            if (entry != null && !showTouchPad) {
                Text(
                    text = entry.display,
                    maxLines = 1,
                    color = Color(0xFFFFD54F),
                    fontSize = 38.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color(0x99000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 3.dp)
                )
            } else if (showNetSpeed || showClock) {
                Text(
                    text = listOfNotNull(
                        netSpeedText.takeIf { showNetSpeed },
                        clockText.takeIf { showClock }
                    ).joinToString("  |  "),
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .background(Color(0x99000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // 底部频道信息横幅
        AnimatedVisibility(
            visible = infoVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (isMobile) 28.dp else 18.dp)
        ) {
            val ch = currentChannel() ?: return@AnimatedVisibility
            val programme = programmeLabel ?: if (epgLoading) "正在查询节目单…" else "暂无当前节目信息"
            if (!isMobile) {
                TvLiveInfoBanner(ch, programme, nextLabel, resolution)
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .width(560.dp)
                        .background(Color(0xD9141722), RoundedCornerShape(14.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${ch.channelNum}   ${ch.channelName}",
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = programme,
                            color = Color(0xBBFFFFFF),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = listOfNotNull(resolution, "源 ${ch.sourceIndex + 1}/${ch.sourceNum.coerceAtLeast(1)}").joinToString(" · "),
                            color = Color(0xFFFFCA28),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "单击选台 · 双击设置",
                            color = Color(0x88FFFFFF),
                            fontSize = 11.sp
                        )
                    }
                    if (uiState.errorMsg.isNullOrEmpty()) {
                        OsdAction("锁屏", Icons.Default.Lock, onClick = ::lockTouch)
                    }
                }
            }
        }

        // 单列频道表。节目单是当前台的信息，不再作为另一列参与遥控导航。
        if (showLeftChannelDrawer) {
            val startIndex = (playing?.number ?: 1) - 1
            val channelListState = rememberLazyListState((startIndex - 1).coerceAtLeast(0))
            var focusOnOpen by remember { mutableStateOf(!isMobile) }
            val rowFocus = remember { FocusRequester() }

            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(320.dp)
                    .fillMaxHeight()
                    .background(Color(0xE60E1018))
                    .padding(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("频道表 · ${guide.all.size}", Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    if (isMobile) TvActionButton("数字选台", ::openTouchPad, compact = true)
                    TvActionButton("设置", { showLeftChannelDrawer = false; showRightSettingsDrawer = true }, compact = true)
                }
                if (loadingLists || listError != null) {
                    Text(listError ?: "正在加入订阅频道…", color = Color(0xFFFFCA28), fontSize = 12.sp)
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    state = channelListState,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().weight(1f)
                ) {
                    itemsIndexed(guide.all, key = { _, station -> station.number }) { index, station ->
                        val target = index == startIndex
                        if (focusOnOpen && target) {
                            LaunchedEffect(Unit) {
                                rowFocus.requestFocus()
                                focusOnOpen = false
                            }
                        }
                        TvFocusableSurface(
                            onClick = {
                                selectChannel(station)
                                showLeftChannelDrawer = false
                            },
                            selected = station == playing,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth().then(if (target) Modifier.focusRequester(rowFocus) else Modifier)
                        ) {
                            Text(
                                text = "${station.number.toString().padStart(3, '0')}    " + if (isLocked(station.group)) "加密频道" else station.channel.channelName,
                                color = Color.White,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

            }
        }

        // ====== 右侧直播设置抽屉 ======
        if (showRightSettingsDrawer) {
            val ch = currentChannel()
            val quality = uiState.liveQuality
            val qualityFocus = remember { FocusRequester() }
            LaunchedEffect(showQuality) { if (!isMobile && !showQuality) qualityFocus.requestFocus() }
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(300.dp)
                    .fillMaxHeight()
                    .background(Color(0xEE12151F))
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Text("直播播放设置", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)

                TvActionButton(
                    text = "清晰度：${quality?.modeName ?: "等待读取"}",
                    modifier = Modifier.fillMaxWidth().focusRequester(qualityFocus),
                    onClick = {
                        if (quality != null) showQuality = true
                        else Toast.makeText(context, "请等待频道加载后再选择清晰度", Toast.LENGTH_SHORT).show()
                    }
                )
                if (resolution != null) {
                    val hint = if (quality?.tracks?.size == 1) " · 当前线路仅一档" else ""
                    Text("正在播放：$resolution$hint", color = Color(0xCCFFFFFF), fontSize = 13.sp)
                }
                if (showQuality && quality != null) {
                    val generation = uiState.mediaGeneration
                    LiveQualityDialog(quality, resolution, isMobile, onDismiss = { showQuality = false }) { highest, fixed ->
                        engine.selectLiveQuality(playbackOwner, generation, highest, fixed)
                        showQuality = false
                    }
                }
                if (isMobile) TvActionButton("按台号选台", ::openTouchPad, Modifier.fillMaxWidth())
                TvActionButton("当前频道节目单", { showSchedule = true }, Modifier.fillMaxWidth())
                if (listError != null) TvActionButton("重新加载直播订阅", { retry++ }, Modifier.fillMaxWidth())
                TvActionButton("重新获取当前频道", { showRightSettingsDrawer = false; playing?.let(::playChannel) }, Modifier.fillMaxWidth())
                TvActionButton("配置直播订阅", onConfigure, Modifier.fillMaxWidth())
                if (isMobile && uiState.errorMsg.isNullOrEmpty()) {
                    TvActionButton("锁屏", onClick = ::lockTouch, icon = Icons.Default.Lock, modifier = Modifier.fillMaxWidth())
                }
                if (ch != null && ch.sourceNum > 1) {
                    TvActionButton(
                        text = "切换线路 (${ch.sourceIndex + 1}/${ch.sourceNum})",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { stepSource(next = true) }
                    )
                }
                TvActionButton(
                    text = "画面比例：${LIVE_SCALE_NAMES.getOrElse(uiState.scaleMode) { "默认" }}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { engine.setScaleMode((uiState.scaleMode + 1) % LIVE_SCALE_NAMES.size) }
                )
                TvActionButton(
                    text = "Exo渲染器：${HawkUtils.getExoRendererDesc()}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { engine.cycleRendererAndReload() }
                )
                TvActionButton(
                    text = "上下键换台：${if (channelReverse) "上减下加" else "上加下减"}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        channelReverse = !channelReverse
                        Hawk.put(HawkConfig.LIVE_CHANNEL_REVERSE, channelReverse)
                    }
                )
                TvActionButton(
                    text = "超时切源：${TIMEOUT_SEC_OPTIONS[timeoutIdx]} 秒",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        timeoutIdx = (timeoutIdx + 1) % TIMEOUT_SEC_OPTIONS.size
                        Hawk.put(HawkConfig.LIVE_CONNECT_TIMEOUT, timeoutIdx)
                    }
                )
                TvActionButton(
                    text = "右上角网速：${if (showNetSpeed) "显示" else "隐藏"}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showNetSpeed = !showNetSpeed
                        Hawk.put(HawkConfig.LIVE_SHOW_NET_SPEED, showNetSpeed)
                    }
                )
                TvActionButton(
                    text = "右上角时间：${if (showClock) "显示" else "隐藏"}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        showClock = !showClock
                        Hawk.put(HawkConfig.LIVE_SHOW_TIME, showClock)
                    }
                )
                TvActionButton(
                    text = "退出直播",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onBack
                )
            }
        }
        if (touchLocked) PlayerUnlockOverlay { touchLocked = false }
    }

    if (showSchedule) {
        TvAdaptiveDialog("$activeChName · 节目单", onDismiss = { showSchedule = false }, width = 390.dp, playerPanel = true) {
            val selected = if (cctvId != null) programmes.indexOfFirst { it == currentProgram } else epgItems.indexOfFirst { it == otherProgram }
            val focus = remember { FocusRequester() }
            val list = rememberLazyListState(selected.coerceAtLeast(0))
            LaunchedEffect(epgItems) {
                if (selected >= 0) list.scrollToItem(selected)
                if (!isMobile) focus.requestFocus()
            }
            LazyColumn(Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val delta = when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> -1
                    KeyEvent.KEYCODE_DPAD_DOWN -> 1
                    else -> return@onPreviewKeyEvent false
                }
                val step = list.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: return@onPreviewKeyEvent false
                list.dispatchRawDelta(delta * step.toFloat()) != 0f
            }.focusRequester(focus).focusable(), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (epgItems.isEmpty()) item { Text(if (epgLoading) "正在加载…" else "暂无节目单数据", color = Color.White) }
                itemsIndexed(epgItems) { index, entry ->
                    Text("${entry.start}–${entry.end}   ${entry.title}", fontSize = 14.sp,
                        color = if (index == selected) Color(0xFFFFCA28) else Color.White)
                }
            }
        }
    }
    // 仅手机主动点击入口时提供触控输入。遥控按键不会打开此弹窗。
    if (isMobile && showTouchPad) {
        TvAdaptiveDialog("按台号选台", onDismiss = { showTouchPad = false; numberEntry = null }, width = 340.dp) {
            Column(Modifier.onPreviewKeyEvent { event ->
                event.type == KeyEventType.KeyDown && handleNumberKey(event.nativeKeyEvent)
            }.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val digits = numberEntry?.digits.orEmpty()
                val station = guide.byNumber(digits)
                val preview = when {
                    digits.isEmpty() -> "请输入台号 1–${guide.all.size}"
                    station == null -> digits
                    isLocked(station.group) -> "$digits  加密频道"
                    else -> "$digits  ${station.channel.channelName}"
                }
                Text(preview, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                for (row in listOf("123", "456", "789", "←0✓")) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (key in row) {
                            val label = when (key) { '←' -> "退格"; '✓' -> "跳转"; else -> key.toString() }
                            TvActionButton(label, {
                                when (key) {
                                    '←' -> numberEntry = numberEntry?.backspace()
                                    '✓' -> confirmNumber()
                                    else -> numberEntry = guide.appendDigit(numberEntry, key.digitToInt())
                                }
                            }, Modifier.weight(1f), selected = key == '✓', compact = true)
                        }
                    }
                }
            }
        }
    }

    // 从台号跳转时，解锁后仍播放用户指定的频道，而非分组首台。
    pendingUnlock?.let { request ->
        val targetGrp = request.group
        TvAdaptiveDialog(
            title = "分组「${targetGrp.groupName}」已加密",
            width = 440.dp,
            onDismiss = { pendingUnlock = null }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = passwordInput,
                    onValueChange = { passwordInput = it },
                    singleLine = true,
                    label = { Text("请输入分组密码") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TvActionButton(
                        text = "解锁进入",
                        selected = true,
                        onClick = {
                            if (passwordInput == targetGrp.groupPassword) {
                                unlockedGroups = unlockedGroups + request.group
                                pendingUnlock = null
                                playChannel(request)
                            } else {
                                Toast.makeText(context, "密码错误", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

/** 非交互式电视信息栏，焦点一直留在播放器。只展示实际视频尺寸，不拿可选档位充当画质。 */
@Composable
private fun TvLiveInfoBanner(ch: LiveChannelItem, programme: String, next: String?, resolution: String?) {
    Column(
        Modifier.fillMaxWidth(0.9f).background(Color(0xED0C1421), RoundedCornerShape(14.dp))
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(ch.channelNum.toString().padStart(3, '0'), color = Color(0xFFFFD54F), fontSize = 32.sp,
                fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text(ch.channelName.orEmpty(), Modifier.weight(1f), color = Color.White, fontSize = 26.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (resolution != null) Text(resolution, color = Color(0xFFFFD54F), fontSize = 19.sp, fontWeight = FontWeight.Bold)
            if (ch.sourceNum > 1) Text("线路 ${ch.sourceIndex + 1}/${ch.sourceNum}", color = Color.White, fontSize = 17.sp)
        }
        Text("本档   $programme", color = Color.White, fontSize = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (next != null) Text("下档   $next", color = Color(0xFFDFE8F5), fontSize = 19.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("确定打开频道表   ·   返回收起   ·   上下换台   ·   菜单设置", color = Color(0xFFC5D2E6), fontSize = 16.sp)
    }
}

@Composable
private fun LiveQualityDialog(
    quality: LiveQuality,
    resolution: String?,
    isMobile: Boolean,
    onDismiss: () -> Unit,
    onSelect: (Boolean, LiveVideoTrack?) -> Unit
) {
    TvAdaptiveDialog("直播清晰度", onDismiss = onDismiss, width = 380.dp, playerPanel = true) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { if (!isMobile) focus.requestFocus() }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(resolution?.let { "正在播放：$it" } ?: "尚未获取画面尺寸", color = Color.White, fontSize = 14.sp)
            val highest = quality.fixed == null && quality.preferHighest
            val auto = quality.fixed == null && !quality.preferHighest
            fun option(selected: Boolean) = Modifier.fillMaxWidth().then(if (selected) Modifier.focusRequester(focus) else Modifier)
            TvActionButton("最高优先", { onSelect(true, null) }, option(highest), selected = highest)
            TvActionButton("自动 · 根据网速调整", { onSelect(false, null) }, option(auto), selected = auto)
            val hint = when (quality.tracks.size) {
                0 -> "当前没有可选的视频档位。"
                1 -> "当前线路仅一档可用。若有其他线路，可切换后再试。"
                else -> "手动选择仅对当前线路生效。若播放卡顿，可改用自动。"
            }
            Text(hint, color = Color(0xCCFFFFFF), fontSize = 13.sp)
            if (quality.tracks.size > 1) {
                quality.tracks.forEach { track ->
                    TvActionButton(track.label, { onSelect(quality.preferHighest, track) },
                        option(track == quality.fixed), selected = track == quality.fixed)
                }
            }
        }
    }
}

private fun fetchChannelEpg(channelName: String): List<LiveEpgEntry> {
    return try {
        val configuredEpg = Hawk.get(HawkConfig.EPG_URL, "").trim()
        val epgMeta = EpgUtil.getEpgInfo(channelName)
        val chParam = epgMeta?.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: channelName
        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val baseUrl = if (configuredEpg.isNotEmpty()) configuredEpg else "https://epg.112114.xyz/"
        val reqUrl = if (baseUrl.contains("?")) {
            "$baseUrl&ch=$chParam&date=$dateStr"
        } else {
            "${baseUrl.trimEnd('/')}/?ch=$chParam&date=$dateStr"
        }
        val resp = OkGo.get<String>(reqUrl).execute()
        val body = resp.body()?.string().orEmpty()
        if (body.isEmpty()) return emptyList()
        val json = Gson().fromJson(body, JsonObject::class.java)
        val arr = json?.getAsJsonArray("epg_data") ?: return emptyList()
        val list = ArrayList<LiveEpgEntry>()
        arr.forEach { el ->
            val obj = el.asJsonObject
            val title = obj.get("title")?.asString.orEmpty()
            val start = obj.get("start")?.asString.orEmpty()
            val end = obj.get("end")?.asString.orEmpty()
            list.add(LiveEpgEntry(start = start, end = end, title = title))
        }
        list
    } catch (_: Throwable) {
        emptyList()
    }
}
