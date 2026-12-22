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
import androidx.compose.runtime.mutableStateListOf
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
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.EpgUtil
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import kotlinx.coroutines.Dispatchers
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
 * - 左侧三栏抽屉：频道分组（支持加密分组密码解锁）+ 频道列表 + 实时 EPG 电子节目单；
 * - 右侧直播设置抽屉：当前频道多源线路切换、画面比例、Exo 渲染器、上下键换台反转、跨分组换台、超时自动切源时间、网速/时间浮层开关；
 * - 遥控器按键：确定键呼出/收起频道表、上下键秒换台、左右键切换同台备用直播源、菜单键打开右侧直播设置、数字键 0-9 直接输入台号换台！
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
    val liveUrl = standalone.ifBlank { config.liveUrl }
    val embedded = config.takeIf { standalone.isBlank() }
    var allGroups by remember(embedded) { mutableStateOf<List<LiveChannelGroup>>(emptyList()) }
    var listError by remember(embedded) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(embedded, retry) {
        listError = null
        try {
            allGroups = if (liveUrl.isNotBlank()) SubscriptionLoader().loadLive(liveUrl)
                else config.channelGroupList.filter { !it.liveChannels.isNullOrEmpty() }
            if (allGroups.isEmpty()) listError = "暂无直播频道，请在设置中添加直播订阅"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            listError = (e as? SubscriptionLoader.Failure)?.message ?: "直播列表加载失败，请检查地址或文件授权"
        }
    }
    if (allGroups.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (listError == null) CircularProgressIndicator()
                Text(listError ?: "正在加载直播频道", color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (listError != null) TvActionButton("配置直播订阅", selected = true, onClick = onConfigure)
                    TvActionButton("返回", onClick = onBack)
                    if (listError != null && liveUrl.isNotEmpty()) TvActionButton("重试", onClick = { retry++ })
                }
            }
        }
        return
    }
    val unlockedGroups = remember { mutableStateListOf<String>() }
    val playbackOwner = remember(allGroups) { Any() }
    var channelAttempt by remember { mutableIntStateOf(0) }

    var playingGroupIdx by remember { mutableIntStateOf(0) }
    var playingChannelIdx by remember { mutableIntStateOf(0) }
    var browseGroupIdx by remember { mutableIntStateOf(0) }

    var showLeftChannelDrawer by remember { mutableStateOf(false) }
    var showRightSettingsDrawer by remember { mutableStateOf(false) }
    var showInfoBanner by remember { mutableStateOf(true) }
    var bannerTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var touchLocked by remember(uiState.mediaGeneration) { mutableStateOf(false) }

    var pendingPasswordGroup by remember { mutableStateOf<LiveChannelGroup?>(null) }
    var passwordInput by remember { mutableStateOf("") }

    var digitBuffer by remember { mutableStateOf("") }
    var digitTick by remember { mutableLongStateOf(0L) }

    fun lockTouch() {
        showRightSettingsDrawer = false
        showInfoBanner = false
        digitBuffer = ""
        touchLocked = true
    }

    LifecycleStartEffect(uiState.mediaGeneration) {
        onStopOrDispose { touchLocked = false }
    }
    LaunchedEffect(uiState.errorMsg) {
        if (!uiState.errorMsg.isNullOrEmpty()) touchLocked = false
    }

    var channelReverse by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_CHANNEL_REVERSE, false)) }
    var crossGroup by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_CROSS_GROUP, true)) }
    var showNetSpeed by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_SHOW_NET_SPEED, true)) }
    var showClock by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_SHOW_TIME, true)) }
    var skipPassword by remember { mutableStateOf(Hawk.get(HawkConfig.LIVE_SKIP_PASSWORD, false)) }
    var timeoutIdx by remember { mutableIntStateOf(Hawk.get(HawkConfig.LIVE_CONNECT_TIMEOUT, 2).coerceIn(0, TIMEOUT_SEC_OPTIONS.lastIndex)) }

    var clockText by remember { mutableStateOf("") }
    var netSpeedText by remember { mutableStateOf("0 KB/s") }
    val epgItems = remember { mutableStateListOf<LiveEpgEntry>() }

    fun currentChannel(): LiveChannelItem? {
        return allGroups.getOrNull(playingGroupIdx)?.liveChannels?.getOrNull(playingChannelIdx)
    }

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

    fun playChannel(groupIndex: Int, channelIndex: Int) {
        if (!engine.ownsPlayback(playbackOwner)) return
        val grp = allGroups.getOrNull(groupIndex) ?: return
        val pwd = grp.groupPassword.orEmpty()
        if (pwd.isNotEmpty() && !skipPassword && !unlockedGroups.contains(grp.groupName)) {
            pendingPasswordGroup = grp
            passwordInput = ""
            return
        }
        val ch = grp.liveChannels?.getOrNull(channelIndex) ?: return
        channelAttempt++
        playingGroupIdx = groupIndex
        playingChannelIdx = channelIndex
        browseGroupIdx = groupIndex

        HawkUtils.setLastLiveChannelGroup(grp.groupName ?: "")
        HawkUtils.setLastLiveChannel(ch.channelName ?: "")

        val rawUrl = DefaultConfig.checkReplaceProxy(ch.url.orEmpty())
        val title = "${ch.channelNum}. ${ch.channelName}  [${ch.sourceIndex + 1}/${ch.sourceNum.coerceAtLeast(1)}]"
        engine.setTitle(title)
        showInfoBanner = true
        bannerTick = System.currentTimeMillis()
        if (rawUrl.isNotEmpty()) {
            engine.playMedia(url = rawUrl, headers = buildLiveHeaders())
        } else {
            engine.stop()
            engine.setErrorStatus("该频道暂无可用播放源")
        }
    }

    fun stepChannel(delta: Int) {
        if (allGroups.isEmpty()) return
        var gIdx = playingGroupIdx
        val curChannels = allGroups.getOrNull(gIdx)?.liveChannels.orEmpty()
        if (curChannels.isEmpty()) return
        var cIdx = playingChannelIdx + delta
        if (cIdx in curChannels.indices) {
            playChannel(gIdx, cIdx)
        } else if (crossGroup) {
            gIdx = (gIdx + if (delta > 0) 1 else -1 + allGroups.size) % allGroups.size
            val nextList = allGroups[gIdx].liveChannels.orEmpty()
            if (nextList.isNotEmpty()) {
                cIdx = if (delta > 0) 0 else nextList.lastIndex
                playChannel(gIdx, cIdx)
            }
        } else {
            cIdx = (cIdx + curChannels.size) % curChannels.size
            playChannel(gIdx, cIdx)
        }
    }

    fun stepSource(next: Boolean) {
        val ch = currentChannel() ?: return
        if (ch.sourceNum <= 1) {
            Toast.makeText(context, "当前频道仅有 1 条线路", Toast.LENGTH_SHORT).show()
            return
        }
        if (next) ch.nextSource() else ch.preSource()
        playChannel(playingGroupIdx, playingChannelIdx)
    }

    // 先绑定再起播，旧页面退出时不得清掉新页面的回调或媒体。
    DisposableEffect(playbackOwner) {
        engine.bindPlayback(playbackOwner, onErrorRetry = {
            val ch = currentChannel()
            if (ch != null && ch.sourceNum > 1 && ch.sourceIndex < ch.sourceNum - 1) {
                ch.nextSource()
                playChannel(playingGroupIdx, playingChannelIdx)
                true
            } else {
                false
            }
        })
        onDispose { engine.unbindPlayback(playbackOwner) }
    }

    // 初始化定位上次观看的直播频道并起播
    LaunchedEffect(allGroups) {
        val lastGroup = HawkUtils.getLastLiveChannelGroup()
        val lastCh = HawkUtils.getLastLiveChannel()
        var initG = 0
        var initC = 0
        allGroups.forEachIndexed { gi, g ->
            if (g.groupName == lastGroup) {
                initG = gi
                g.liveChannels?.forEachIndexed { ci, c ->
                    if (c.channelName == lastCh) initC = ci
                }
            }
        }
        playChannel(initG, initC)
    }

    // 同一频道切换备用线路也要重新计时。
    LaunchedEffect(uiState.isBuffering, channelAttempt, timeoutIdx) {
        if (uiState.isBuffering) {
            val attempt = channelAttempt
            val sec = TIMEOUT_SEC_OPTIONS.getOrElse(timeoutIdx) { 10 }
            delay(sec * 1000L)
            if (engine.ownsPlayback(playbackOwner) && attempt == channelAttempt &&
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

    // 频道台标横幅 4 秒自动淡出
    LaunchedEffect(showInfoBanner, bannerTick) {
        if (showInfoBanner) {
            delay(4000L)
            showInfoBanner = false
        }
    }

    // 数字键换台 1.8 秒确认跳转
    LaunchedEffect(digitBuffer, digitTick) {
        if (digitBuffer.isNotEmpty()) {
            delay(1800L)
            val targetNum = digitBuffer.toIntOrNull()
            digitBuffer = ""
            if (targetNum != null) {
                outer@ for (gi in allGroups.indices) {
                    val chs = allGroups[gi].liveChannels.orEmpty()
                    for (ci in chs.indices) {
                        if (chs[ci].channelNum == targetNum) {
                            playChannel(gi, ci)
                            break@outer
                        }
                    }
                }
            }
        }
    }

    // 实时时钟与网速浮层
    LaunchedEffect(Unit) {
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        while (isActive) {
            clockText = sdf.format(Date())
            if (showNetSpeed) netSpeedText = engine.sampleNetSpeedText()
            delay(1000L)
        }
    }

    // 拉取当前浏览频道的今日 EPG 节目单
    val activeChName = currentChannel()?.channelName.orEmpty()
    LaunchedEffect(activeChName) {
        epgItems.clear()
        if (activeChName.isBlank()) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { fetchChannelEpg(activeChName) }
        epgItems.addAll(loaded)
    }

    LaunchedEffect(Unit) {
        try { rootFocusRequester.requestFocus() } catch (_: Throwable) {}
    }

    BackHandler {
        when {
            pendingPasswordGroup != null -> pendingPasswordGroup = null
            showLeftChannelDrawer -> showLeftChannelDrawer = false
            showRightSettingsDrawer -> showRightSettingsDrawer = false
            touchLocked -> touchLocked = false
            else -> onBack()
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
                if (pendingPasswordGroup != null || touchLocked) return@onPreviewKeyEvent false

                // 数字键 0-9 直接选台
                if (!showLeftChannelDrawer && !showRightSettingsDrawer &&
                    code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9
                ) {
                    val digit = code - KeyEvent.KEYCODE_0
                    if (digitBuffer.length < 4) {
                        digitBuffer += digit.toString()
                        digitTick = System.currentTimeMillis()
                    }
                    return@onPreviewKeyEvent true
                }

                if (!showLeftChannelDrawer && !showRightSettingsDrawer) {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            browseGroupIdx = playingGroupIdx
                            showLeftChannelDrawer = true
                            true
                        }
                        KeyEvent.KEYCODE_MENU -> {
                            showRightSettingsDrawer = true
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                            stepChannel(if (channelReverse) 1 else -1)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                            stepChannel(if (channelReverse) -1 else 1)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            stepSource(next = false)
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            stepSource(next = true)
                            true
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
    ) {
        ComposeVideoPlayer(
            engine = engine,
            enableTouchGestures = !touchLocked && !showLeftChannelDrawer && !showRightSettingsDrawer,
            onSingleTap = {
                if (showLeftChannelDrawer || showRightSettingsDrawer) {
                    showLeftChannelDrawer = false
                    showRightSettingsDrawer = false
                } else {
                    browseGroupIdx = playingGroupIdx
                    showLeftChannelDrawer = true
                }
            },
            onDoubleTap = { showRightSettingsDrawer = !showRightSettingsDrawer },
            modifier = Modifier.fillMaxSize()
        )

        // 右上角常驻时间、网速与数字选台浮层
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(20.dp)
        ) {
            if (digitBuffer.isNotEmpty()) {
                Text(
                    text = "台号: $digitBuffer",
                    color = Color(0xFFFFD54F),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color(0xCC000000), RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
            if (showNetSpeed || showClock) {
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
            visible = showInfoBanner && !touchLocked && !showLeftChannelDrawer && !showRightSettingsDrawer,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 28.dp)
        ) {
            val ch = currentChannel()
            if (ch != null) {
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
                        val time = clockText.take(5)
                        val curEpg = epgItems.firstOrNull { entry ->
                            val start = entry.start.take(5)
                            val end = entry.end.take(5)
                            time.isNotEmpty() && start.length == 5 && end.length == 5 && time >= start &&
                                (time < end || end < start)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = curEpg?.let { "正在播出：${it.title}" } ?: "暂无当前节目信息",
                            color = Color(0xBBFFFFFF),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "源 ${ch.sourceIndex + 1}/${ch.sourceNum.coerceAtLeast(1)}",
                            color = Color(0xFFFFCA28),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isMobile) "单击选台 · 双击设置" else "左右键切源 · 菜单键设置",
                            color = Color(0x88FFFFFF),
                            fontSize = 11.sp
                        )
                    }
                    if (isMobile && uiState.errorMsg.isNullOrEmpty()) {
                        OsdAction("锁屏", Icons.Default.Lock, onClick = ::lockTouch)
                    }
                }
            }
        }

        // ====== 左侧三栏抽屉：分组 + 频道列表 + EPG ======
        if (showLeftChannelDrawer && allGroups.isNotEmpty()) {
            val browseGroup = allGroups.getOrNull(browseGroupIdx)
            val browseLocked = !browseGroup?.groupPassword.isNullOrEmpty() &&
                !skipPassword &&
                !unlockedGroups.contains(browseGroup?.groupName)
            val browseChannels = if (browseLocked) emptyList() else browseGroup?.liveChannels.orEmpty()

            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .background(Color(0xE60E1018))
                    .padding(12.dp)
            ) {
                // 1. 分组栏
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .width(140.dp)
                        .fillMaxHeight()
                ) {
                    itemsIndexed(allGroups, key = { idx, g -> "${g.groupName}_$idx" }) { idx, grp ->
                        TvFocusableSurface(
                            onClick = {
                                val pwd = grp.groupPassword.orEmpty()
                                if (pwd.isNotEmpty() && !skipPassword && !unlockedGroups.contains(grp.groupName)) {
                                    pendingPasswordGroup = grp
                                    passwordInput = ""
                                } else {
                                    browseGroupIdx = idx
                                }
                            },
                            selected = idx == browseGroupIdx,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val lockTag = if (!grp.groupPassword.isNullOrEmpty() && !unlockedGroups.contains(grp.groupName)) " [锁]" else ""
                            Text(
                                text = (grp.groupName ?: "分组") + lockTag,
                                color = Color.White,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 2. 频道栏
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .width(200.dp)
                        .fillMaxHeight()
                ) {
                    if (browseLocked) {
                        item {
                            TvActionButton(
                                text = "点击输入分组密码",
                                onClick = {
                                    pendingPasswordGroup = browseGroup
                                    passwordInput = ""
                                }
                            )
                        }
                    } else {
                        itemsIndexed(browseChannels, key = { idx, c -> "${c.channelNum}_${c.channelName}_$idx" }) { cIdx, ch ->
                            val isCurrent = browseGroupIdx == playingGroupIdx && cIdx == playingChannelIdx
                            TvFocusableSurface(
                                onClick = {
                                    playChannel(browseGroupIdx, cIdx)
                                    showLeftChannelDrawer = false
                                },
                                selected = isCurrent,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "${ch.channelNum}. ${ch.channelName}",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // 3. EPG 节目单栏
                Column(
                    modifier = Modifier
                        .width(220.dp)
                        .fillMaxHeight()
                        .padding(horizontal = 6.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("节目预告", color = Color(0xCCFFFFFF), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        TvActionButton(
                            text = "设置",
                            compact = true,
                            onClick = {
                                showLeftChannelDrawer = false
                                showRightSettingsDrawer = true
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (epgItems.isEmpty()) {
                            item {
                                Text("暂无节目单数据", color = Color(0x77FFFFFF), fontSize = 12.sp)
                            }
                        } else {
                            itemsIndexed(epgItems) { _, item ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0x22FFFFFF), RoundedCornerShape(6.dp))
                                        .padding(8.dp)
                                ) {
                                    Text(
                                        text = "${item.start} - ${item.end}",
                                        color = Color(0xFFFFCA28),
                                        fontSize = 11.sp
                                    )
                                    Text(
                                        text = item.title,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ====== 右侧直播设置抽屉 ======
        if (showRightSettingsDrawer) {
            val ch = currentChannel()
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
                    text = "上下键换台：${if (channelReverse) "已反转" else "标准"}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        channelReverse = !channelReverse
                        Hawk.put(HawkConfig.LIVE_CHANNEL_REVERSE, channelReverse)
                    }
                )
                TvActionButton(
                    text = "跨分组换台：${if (crossGroup) "开启" else "关闭"}",
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        crossGroup = !crossGroup
                        Hawk.put(HawkConfig.LIVE_CROSS_GROUP, crossGroup)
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

    // 加密分组密码验证弹窗
    if (pendingPasswordGroup != null) {
        val targetGrp = pendingPasswordGroup!!
        TvAdaptiveDialog(
            title = "分组「${targetGrp.groupName}」已加密",
            width = 440.dp,
            onDismiss = { pendingPasswordGroup = null }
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
                                unlockedGroups.add(targetGrp.groupName)
                                val gIdx = allGroups.indexOf(targetGrp).coerceAtLeast(0)
                                browseGroupIdx = gIdx
                                pendingPasswordGroup = null
                                if (!showLeftChannelDrawer) {
                                    playChannel(gIdx, 0)
                                }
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
