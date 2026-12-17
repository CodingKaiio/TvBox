package com.quick.tvbox.ui.compose.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.api.ApiConfig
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

/**
 * 手机竖屏版「我的」聚合工作台：
 * 整合当前订阅与站点卡片、横向最近观看续播栏、我的收藏、离线缓存、网盘媒体、远程投屏推送与系统全局设置入口。
 */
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
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // 1. 顶部订阅与当前站源概览卡
        item(key = "header_card") {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xD91A1E2E))
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.primary)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Storage,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "TVBox 移动版",
                                color = Color.White,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (siteCount == 0) "尚未加载站点" else "$siteCount 个站点 · $homeSiteName",
                                color = Color(0xBBFFFFFF),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    TvActionButton(
                        text = "设置",
                        icon = Icons.Default.Settings,
                        compact = true,
                        onClick = onNavigateSettings
                    )
                }

                TvFocusableSurface(onClick = { subscriptions.edit() }, modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp), defaultBg = Color(0x12FFFFFF)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(subscriptions.progress ?: sourceLabel(apiUrl).ifBlank { "添加点播订阅" },
                            color = Color(0xCCFFFFFF), fontSize = 13.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(if (apiUrl.isEmpty()) "配置" else "换源", color = Color.White, fontSize = 13.sp)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.LightGray, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // 2. 横向最近观看快捷续播栏
        item(key = "recent_history") {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xCC161925))
                    .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                    .padding(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "最近观看",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    TvFocusableSurface(
                        onClick = onNavigateHistory,
                        defaultBg = Color.Transparent,
                        focusedBg = Color(0x33FFFFFF),
                        focusBorderWidth = 0.dp,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("全部记录", color = Color(0xAAFFFFFF), fontSize = 12.sp)
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = Color(0xAAFFFFFF),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (recentVods.isEmpty()) {
                    Text(
                        text = "暂无最近观看记录",
                        color = Color(0x77FFFFFF),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(recentVods, key = { "${it.sourceKey}_${it.id}" }) { info ->
                            val sName = ApiConfig.get().getSource(info.sourceKey)?.name ?: info.sourceKey
                            MediaPosterCard(
                                title = info.name ?: "",
                                picUrl = info.pic,
                                note = if (!info.playNote.isNullOrBlank()) "看到 ${info.playNote}" else info.note,
                                sourceBadge = sName,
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

        // 3. 常用功能列表卡片
        item(key = "menu_items") {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                MobileMineMenuRow(
                    icon = Icons.Default.Favorite,
                    title = "我的收藏",
                    subtitle = "已收藏 ${collects.size} 部影视",
                    onClick = onNavigateCollect
                )
                MobileMineMenuRow(
                    icon = Icons.Default.CloudDownload,
                    title = "离线缓存",
                    subtitle = "共 ${allDownloads.size} 个缓存选集任务",
                    onClick = onNavigateDownloads
                )
                MobileMineMenuRow(
                    icon = Icons.Default.FolderShared,
                    title = "网盘与局域网媒体",
                    subtitle = "本地目录、WebDAV 和 Alist",
                    onClick = onNavigateDrive
                )
                MobileMineMenuRow(
                    icon = Icons.Default.Cast,
                    title = "远程推送与直链播放",
                    subtitle = "扫码投屏或粘贴视频链接",
                    onClick = onNavigatePush
                )
                MobileMineMenuRow(
                    icon = Icons.Default.Settings,
                    title = "系统全局设置",
                    subtitle = "订阅、播放、主题、网络与备份",
                    onClick = onNavigateSettings
                )
            }
        }
    }
}

@Composable
private fun MobileMineMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    TvFocusableSurface(
        onClick = onClick,
        focusScale = 1.01f,
        shape = RoundedCornerShape(12.dp),
        defaultBg = Color(0xCC181B28),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 13.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    text = subtitle,
                    color = Color(0x99FFFFFF),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color(0x88FFFFFF),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
