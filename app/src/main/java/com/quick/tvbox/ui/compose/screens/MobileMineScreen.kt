package com.quick.tvbox.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FolderShared
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.dialogs.sourceLabel
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.viewmodel.SubscriptionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 手机「我的」：常用入口、最近观看、订阅与媒体工具。 */
@Composable
fun MobileMineScreen(
    subscriptions: SubscriptionViewModel,
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateCollect: () -> Unit,
    onNavigateDownloads: () -> Unit,
    onNavigateDrive: () -> Unit,
    onNavigatePush: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    val recentRecordsFlow = remember { AppDataManager.get().vodRecordDao.observeAll(15) }
    val rawRecords by recentRecordsFlow.collectAsState(initial = emptyList())
    var recentVods by remember { mutableStateOf<List<VodInfo>>(emptyList()) }

    LaunchedEffect(rawRecords) {
        recentVods = withContext(Dispatchers.IO) {
            RoomDataManger.getAllVodRecord(12)
        }
    }

    val collectsFlow = remember { AppDataManager.get().vodCollectDao.observeAll() }
    val collects by collectsFlow.collectAsState(initial = emptyList())

    val downloadsFlow = remember { AppDataManager.get().downloadTaskDao.observeAll() }
    val allDownloads by downloadsFlow.collectAsState(initial = emptyList())

    val homeSiteName = subscriptions.home.name.orEmpty()
    val siteCount = subscriptions.config.sourceBeanList.count { it.hide == 0 }
    val apiUrl = subscriptions.address

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("我的", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                TvActionButton("设置", onClick = onNavigateSettings, icon = Icons.Default.Settings, compact = true)
            }
        }

        item(key = "shortcuts") {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))) {
                MineShortcut(Icons.Default.History, "观看历史", "全部记录", Modifier.weight(1f), onNavigateHistory)
                MineShortcut(Icons.Default.Favorite, "我的收藏", "${collects.size} 部", Modifier.weight(1f), onNavigateCollect)
                MineShortcut(Icons.Default.CloudDownload, "离线缓存", "${allDownloads.size} 个任务", Modifier.weight(1f), onNavigateDownloads)
            }
        }

        if (recentVods.isNotEmpty()) {
            item(key = "recent_history") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("继续观看", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(recentVods, key = { "${it.sourceKey}_${it.id}" }) { info ->
                            MediaPosterCard(
                                title = info.name.orEmpty(),
                                picUrl = info.pic,
                                note = if (!info.playNote.isNullOrBlank()) "看到 ${info.playNote}" else info.note,
                                sourceBadge = subscriptions.config.getSource(info.sourceKey)?.name ?: info.sourceKey,
                                onClick = {
                                    NavSessionStore.prepareDetailHint(info.name, info.pic)
                                    onNavigateDetail(info.sourceKey.orEmpty(), info.id.orEmpty())
                                },
                                modifier = Modifier.width(108.dp)
                            )
                        }
                    }
                }
            }
        }

        item(key = "tools") {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(14.dp))) {
                MineToolRow(
                    icon = Icons.Default.Storage,
                    title = if (siteCount == 0) "点播订阅" else "$homeSiteName · $siteCount 个站点",
                    detail = subscriptions.progress ?: sourceLabel(apiUrl).ifBlank { "添加点播订阅" },
                    action = if (apiUrl.isEmpty()) "配置" else "换源",
                    onClick = { subscriptions.edit() }
                )
                MineToolRow(Icons.Default.FolderShared, "网盘与局域网媒体", "本地目录、WebDAV 和 Alist", onClick = onNavigateDrive)
                MineToolRow(Icons.Default.Cast, "远程推送与直链播放", "扫码投屏或粘贴视频链接", onClick = onNavigatePush)
            }
        }
    }
}

@Composable
private fun MineShortcut(icon: ImageVector, title: String, detail: String, modifier: Modifier, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick, modifier = modifier,
        defaultBg = Color.Transparent, focusBorderWidth = 0.dp,
        contentPadding = PaddingValues(vertical = 12.dp)
    ) { focused ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(icon, null, tint = if (focused) Color.White else MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(detail, color = Color(0xAAFFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MineToolRow(icon: ImageVector, title: String, detail: String, action: String? = null, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(),
        defaultBg = Color.Transparent, focusBorderWidth = 0.dp,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, tint = Color(0xDDFFFFFF), modifier = Modifier.size(21.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, color = Color(0xAAFFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (action != null) Text(action, color = Color.White, fontSize = 13.sp)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color(0x88FFFFFF), modifier = Modifier.size(18.dp))
        }
    }
}
