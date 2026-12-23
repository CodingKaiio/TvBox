package com.quick.tvbox.ui.compose.screens

import android.app.Activity
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.AppRoutes
import com.quick.tvbox.ui.compose.theme.LocalLowMemoryMode
import com.quick.tvbox.util.HawkConfig
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 仅 tv flavor 打包；异步按目标尺寸解码，不让图片阻塞首次按键。
private const val LIVE_ART = "file:///android_asset/tv_home_live.webp"
internal const val TV_VOD_ART = "file:///android_asset/tv_home_vod.webp"

/** 两个主入口始终在固定位置。改变搜索和设置位置不会丢掉其他入口或改变其相对次序。 */
internal enum class TvHomeItem(val label: String, val route: String) {
    LIVE("电视直播", AppRoutes.LIVE), VOD("影视点播", AppRoutes.TV_VOD),
    SEARCH("搜索", AppRoutes.SEARCH), HISTORY("观看历史", AppRoutes.HISTORY),
    FAVORITES("我的收藏", AppRoutes.COLLECT), DOWNLOADS("离线缓存", AppRoutes.DOWNLOADS),
    DRIVE("网盘", AppRoutes.DRIVE), CAST("投屏", AppRoutes.PUSH), APPS("应用", AppRoutes.APPS),
    SETTINGS("设置", AppRoutes.SETTINGS)
}

internal class TvHomeLayout(searchInTop: Boolean, settingsInTop: Boolean) {
    val portals = listOf(TvHomeItem.LIVE, TvHomeItem.VOD)
    val header = buildList {
        if (searchInTop) add(TvHomeItem.SEARCH)
        if (settingsInTop) add(TvHomeItem.SETTINGS)
    }
    val shortcuts = TvHomeItem.entries - portals - header

    fun above(item: TvHomeItem): TvHomeItem? = when (item) {
        in header -> null
        TvHomeItem.LIVE -> header.firstOrNull()
        TvHomeItem.VOD -> header.lastOrNull()
        else -> if (shortcuts.indexOf(item) * 2 < shortcuts.size) TvHomeItem.LIVE else TvHomeItem.VOD
    }

    fun below(item: TvHomeItem): TvHomeItem? = when (item) {
        in header -> if (item == header.first()) TvHomeItem.LIVE else TvHomeItem.VOD
        TvHomeItem.LIVE -> shortcuts.first()
        TvHomeItem.VOD -> shortcuts[(shortcuts.size + 1) / 2]
        else -> null
    }
}

/** 电视冷启动不创建点播列表，也不等待站点、海报或网络。 */
@Composable
internal fun TvHomeScreen(open: (String) -> Unit) {
    val context = LocalContext.current
    val layout = remember { TvHomeLayout(Hawk.get(HawkConfig.HOME_SEARCH_POSITION, false), Hawk.get(HawkConfig.HOME_MENU_POSITION, true)) }
    val targets = remember { TvHomeItem.entries.associateWith { FocusRequester() } }
    var selected by rememberSaveable { mutableStateOf(TvHomeItem.LIVE) }
    var backAt by remember { mutableLongStateOf(0L) }
    // TV 启动不等点播。首页条目保存消费状态，返回或重建时不再自动跳转。
    var startInLive by rememberSaveable { mutableStateOf(Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false)) }
    LaunchedEffect(Unit) {
        if (startInLive) {
            startInLive = false
            open(AppRoutes.LIVE)
        } else targets.getValue(selected).requestFocus()
    }

    fun Modifier.target(item: TvHomeItem) = focusRequester(targets.getValue(item))
        .focusProperties {
            up = layout.above(item)?.let(targets::getValue) ?: FocusRequester.Default
            down = layout.below(item)?.let(targets::getValue) ?: FocusRequester.Default
        }.onFocusChanged {
            if (it.isFocused) {
                selected = item
                backAt = 0L
            }
        }

    BackHandler {
        if (selected !in layout.portals) {
            targets.getValue(layout.above(selected) ?: layout.below(selected) ?: TvHomeItem.LIVE).requestFocus()
        } else {
            val now = SystemClock.elapsedRealtime()
            if (backAt > 0 && now - backAt < 2000L) (context as? Activity)?.finish()
            else {
                backAt = now
                Toast.makeText(context, "再按一次返回键退出应用", Toast.LENGTH_SHORT).show()
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xA1192D47), Color(0x80101B30), Color(0xCC0B1222)))),
        contentAlignment = Alignment.Center) {
        val compact = maxHeight < 480.dp || maxWidth < 860.dp
        val inset = if (compact) 18.dp else 36.dp
        Column(Modifier.widthIn(max = 1120.dp).fillMaxSize().padding(horizontal = inset, vertical = if (compact) 14.dp else 28.dp)) {
            Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(34.dp).background(Brush.linearGradient(listOf(Color(0xFF38DBDC), Color(0xFF2871EE))), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(28.dp), tint = Color.White)
                }
                Text("TVBox", fontSize = 26.sp, color = Color.White, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                layout.header.forEach { item ->
                    HomeShortcut(item, Modifier.target(item).width(98.dp).height(40.dp), true) { open(item.route) }
                }
                HomeTime()
            }
            Spacer(Modifier.height(if (compact) 12.dp else 24.dp))
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                layout.portals.forEach { item ->
                    HomePortal(item, Modifier.target(item).weight(1f).fillMaxHeight(), compact) { open(item.route) }
                }
            }
            Spacer(Modifier.height(if (compact) 12.dp else 24.dp))
            Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("常用功能", Modifier.weight(1f), color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Text("方向键选择     确定进入     返回上一级", color = Color(0xFFD3DDEE), fontSize = 15.sp)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().height(if (compact) 78.dp else 100.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                layout.shortcuts.forEach { item ->
                    HomeShortcut(item, Modifier.target(item).weight(1f).fillMaxHeight(), false) { open(item.route) }
                }
            }
        }
    }
}

@Composable
private fun HomeTime() {
    var now by remember { mutableStateOf(Date()) }
    val day = remember { SimpleDateFormat("M月d日  EEEE", Locale.CHINA) }
    val time = remember { SimpleDateFormat("HH:mm", Locale.CHINA) }
    LaunchedEffect(Unit) {
        while (true) {
            now = Date()
            delay(60_000L - now.time % 60_000L)
        }
    }
    Text(day.format(now), Modifier.padding(start = 12.dp), fontSize = 16.sp, color = Color(0xFFDFE8F6))
    Text(time.format(now), fontSize = 24.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun HomePortal(item: TvHomeItem, modifier: Modifier, compact: Boolean, open: () -> Unit) {
    val live = item == TvHomeItem.LIVE
    val base = if (live) Color(0xFF124D85) else Color(0xFF6E3044)
    TvFocusableSurface(open, modifier, defaultBg = base, focusedBg = base, shape = RoundedCornerShape(16.dp),
        focusScale = 1.025f, focusBorderWidth = 4.dp) { focused ->
        if (LocalLowMemoryMode.current) {
            Icon(if (live) Icons.Default.LiveTv else Icons.Default.Movie, null,
                Modifier.align(Alignment.CenterEnd).padding(end = 26.dp).size(108.dp), tint = Color(0x66FFFFFF))
        } else {
            AsyncImage(if (live) LIVE_ART else TV_VOD_ART, null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.38f to Color.Transparent, 1f to Color(0x99030715))))
        }
        Column(Modifier.align(Alignment.BottomStart).padding(if (compact) 18.dp else 26.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(item.label, color = Color.White, fontSize = if (compact) 29.sp else 36.sp, fontWeight = FontWeight.Bold)
                if (focused) Icon(Icons.Default.PlayArrow, null, Modifier.size(31.dp), tint = Color.White)
            }
            Text(if (live) "央视 · 卫视 · 地方台" else "电影 · 电视剧 · 综艺", color = Color(0xFFF3F6FC),
                fontSize = if (compact) 16.sp else 18.sp, maxLines = 1)
        }
    }
}

@Composable
private fun HomeShortcut(item: TvHomeItem, modifier: Modifier, header: Boolean, open: () -> Unit) {
    val icon = when (item) {
        TvHomeItem.SEARCH -> Icons.Default.Search
        TvHomeItem.HISTORY -> Icons.Default.History
        TvHomeItem.FAVORITES -> Icons.Default.Favorite
        TvHomeItem.DOWNLOADS -> Icons.Default.CloudDownload
        TvHomeItem.DRIVE -> Icons.Default.FolderShared
        TvHomeItem.CAST -> Icons.Default.Cast
        TvHomeItem.APPS -> Icons.Default.Apps
        TvHomeItem.SETTINGS -> Icons.Default.Settings
        else -> return
    }
    TvFocusableSurface(open, modifier, defaultBg = Color(0xC027374F), focusedBg = Color.White,
        shape = RoundedCornerShape(if (header) 22.dp else 12.dp)) { focused ->
        val color = if (focused) Color(0xFF10213A) else Color.White
        if (header) Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, Modifier.size(21.dp), tint = color)
            Text(item.label, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        } else Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, Modifier.size(30.dp), tint = if (focused) color else Color(0xFFAFDCFF))
            Text(item.label, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}
