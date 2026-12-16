package com.quick.tvbox.ui.compose.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.bean.AppInfo
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.cache.VodCollect
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.components.MediaPosterCard
import com.quick.tvbox.ui.compose.components.QrCodeImage
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HistoryHelper
import com.quick.tvbox.util.LocalIPAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1. 观看历史页（HistoryScreen）
 */
@Composable
fun HistoryScreen(
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    val scope = rememberCoroutineScope()
    var deleteMode by remember { mutableStateOf(false) }

    val maxNum = remember { HistoryHelper.getHisNum(Hawk.get(HawkConfig.HOME_NUM, 0)) }
    val rawRecordsFlow = remember(maxNum) { AppDataManager.get().vodRecordDao.observeAll(maxNum) }
    val rawRecords by rawRecordsFlow.collectAsState(initial = emptyList())
    var vodList by remember { mutableStateOf<List<VodInfo>>(emptyList()) }

    LaunchedEffect(rawRecords) {
        vodList = withContext(Dispatchers.IO) {
            RoomDataManger.getAllVodRecord(maxNum)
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(text = "返回", icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true, onClick = onBack)
                Text("观看历史 (${vodList.size})", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = if (deleteMode) "退出删除" else "单条删除",
                    icon = Icons.Default.Delete,
                    selected = deleteMode,
                    compact = true,
                    onClick = { deleteMode = !deleteMode }
                )
                if (vodList.isNotEmpty()) {
                    TvActionButton(
                        text = "清空全部",
                        icon = Icons.Default.DeleteForever,
                        compact = true,
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                RoomDataManger.deleteVodRecordAll()
                            }
                            deleteMode = false
                            Toast.makeText(context, "已清空全部观看历史", Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (vodList.isEmpty()) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text("暂无观看历史记录", color = Color(0x88FFFFFF), fontSize = 15.sp)
            }
        } else {
            val spacing = if (isMobile) 10.dp else 14.dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 3 else 5),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                contentPadding = PaddingValues(bottom = 20.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(vodList, key = { "${it.sourceKey}_${it.id}" }) { info ->
                    val sourceName = ApiConfig.get().getSource(info.sourceKey)?.name ?: info.sourceKey
                    MediaPosterCard(
                        title = info.name ?: "",
                        picUrl = info.pic,
                        note = if (!info.playNote.isNullOrEmpty()) "看到 ${info.playNote}" else info.note,
                        sourceBadge = sourceName,
                        deleteMode = deleteMode,
                        onClick = {
                            if (deleteMode) {
                                scope.launch(Dispatchers.IO) {
                                    RoomDataManger.deleteVodRecord(info.sourceKey, info)
                                }
                            } else {
                                NavSessionStore.prepareDetailHint(info.name, info.pic)
                                onNavigateDetail(info.sourceKey.orEmpty(), info.id.orEmpty())
                            }
                        },
                        onLongClick = { deleteMode = !deleteMode }
                    )
                }
            }
        }
    }
}

/**
 * 2. 我的收藏页（CollectScreen）
 */
@Composable
fun CollectScreen(
    onNavigateDetail: (sourceKey: String, vodId: String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    val scope = rememberCoroutineScope()
    var deleteMode by remember { mutableStateOf(false) }

    val collectsFlow = remember { AppDataManager.get().vodCollectDao.observeAll() }
    val collects by collectsFlow.collectAsState(initial = emptyList())

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isMobile) 14.dp else 24.dp,
                vertical = if (isMobile) 10.dp else 16.dp
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(text = "返回", icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true, onClick = onBack)
                Text("我的收藏 (${collects.size})", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = if (deleteMode) "退出删除" else "取消收藏",
                    icon = Icons.Default.Delete,
                    selected = deleteMode,
                    compact = true,
                    onClick = { deleteMode = !deleteMode }
                )
                if (collects.isNotEmpty()) {
                    TvActionButton(
                        text = "清空收藏",
                        icon = Icons.Default.DeleteForever,
                        compact = true,
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                RoomDataManger.deleteVodCollectAll()
                            }
                            deleteMode = false
                            Toast.makeText(context, "已清空收藏夹", Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (collects.isEmpty()) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Text("暂无收藏的影视内容", color = Color(0x88FFFFFF), fontSize = 15.sp)
            }
        } else {
            val spacing = if (isMobile) 10.dp else 14.dp
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isMobile) 3 else 5),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                contentPadding = PaddingValues(bottom = 20.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(collects, key = { it.id }) { item: VodCollect ->
                    val sourceName = ApiConfig.get().getSource(item.sourceKey)?.name ?: item.sourceKey
                    MediaPosterCard(
                        title = item.name ?: "",
                        picUrl = item.pic,
                        sourceBadge = sourceName,
                        deleteMode = deleteMode,
                        onClick = {
                            if (deleteMode) {
                                scope.launch(Dispatchers.IO) {
                                    RoomDataManger.deleteVodCollect(item.id)
                                }
                            } else {
                                NavSessionStore.prepareDetailHint(item.name, item.pic)
                                onNavigateDetail(item.sourceKey.orEmpty(), item.vodId.orEmpty())
                            }
                        },
                        onLongClick = { deleteMode = !deleteMode }
                    )
                }
            }
        }
    }
}

/**
 * 3. 局域网远程推送与直链播放页（PushScreen）
 */
@Composable
fun PushScreen(
    onNavigateVodPlay: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    val remoteUrl = remember { ControlManager.get().getAddress(false).orEmpty() }
    val castIp = remember { LocalIPAddress.getIP(context).orEmpty() }
    var directInputUrl by remember { mutableStateOf("") }

    val directPlaySection: @Composable (Modifier) -> Unit = { boxMod ->
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = boxMod
                .background(Color(0x66161924), RoundedCornerShape(14.dp))
                .padding(if (isMobile) 16.dp else 24.dp)
        ) {
            Text(
                text = "手动播放直链 / 磁力链接",
                color = Color.White,
                fontSize = if (isMobile) 16.sp else 17.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "支持粘贴 http(s)://、m3u8、mp4、mkv、rtmp://、rtsp://、magnet:?xt=...、thunder://、ed2k:// 等任意流媒体链接直接播放：",
                color = Color(0xAAFFFFFF),
                fontSize = if (isMobile) 12.sp else 13.sp
            )
            OutlinedTextField(
                value = directInputUrl,
                onValueChange = { directInputUrl = it },
                label = { Text("输入或粘贴视频/磁力地址") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    text = "读取剪贴板",
                    icon = Icons.Default.ContentPaste,
                    compact = isMobile,
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
                        if (clipText.isNotEmpty()) {
                            directInputUrl = clipText
                        } else {
                            Toast.makeText(context, "剪贴板为空", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
                TvActionButton(
                    text = "立即播放",
                    icon = Icons.Default.PlayArrow,
                    selected = true,
                    compact = isMobile,
                    onClick = {
                        val url = directInputUrl.trim()
                        if (url.isEmpty()) {
                            Toast.makeText(context, "请先输入播放地址", Toast.LENGTH_SHORT).show()
                        } else {
                            NavSessionStore.prepareDirectPlay(url = url, title = "推送直链播放")
                            onNavigateVodPlay()
                        }
                    }
                )
            }
        }
    }

    val qrSection: @Composable (Modifier) -> Unit = { boxMod ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = boxMod
                .background(Color(0x88161924), RoundedCornerShape(14.dp))
                .padding(if (isMobile) 16.dp else 20.dp)
        ) {
            QrCodeImage(content = remoteUrl, modifier = Modifier.size(if (isMobile) 150.dp else 210.dp))
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "局域网扫码打开远程控制台",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Web 远控台：$remoteUrl\n快捷投屏端口：http://$castIp:12345",
                color = Color(0xBBFFFFFF),
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TvActionButton(text = "返回", icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true, onClick = onBack)
            Text("远程推送与直链播放", color = Color.White, fontSize = if (isMobile) 18.sp else 20.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(if (isMobile) 12.dp else 20.dp))

        if (isMobile) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                directPlaySection(Modifier.fillMaxWidth())
                qrSection(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize()
            ) {
                qrSection(
                    Modifier
                        .width(320.dp)
                        .fillMaxHeight()
                )
                directPlaySection(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
}

/**
 * 4. 本机已安装应用中心页（AppsScreen）
 */
@Composable
fun AppsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    var deleteMode by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<AppInfo>>(emptyList()) }

    LaunchedEffect(refreshTick) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val list = ArrayList<AppInfo>()
            val installed = pm.getInstalledApplications(0)
            for (info in installed) {
                if (info.packageName == context.packageName) continue
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val launch = pm.getLaunchIntentForPackage(info.packageName) ?: pm.getLeanbackLaunchIntentForPackage(info.packageName)
                if (!isSystem || launch != null) {
                    if (launch != null) {
                        list.add(AppInfo.get(info))
                    }
                }
            }
            AppInfo.Sorter.sort(list)
            list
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(text = "返回", icon = Icons.AutoMirrored.Filled.ArrowBack, compact = true, onClick = onBack)
                Text("本机应用 (${apps.size})", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvActionButton(
                    text = "刷新",
                    compact = true,
                    onClick = { refreshTick++ }
                )
                TvActionButton(
                    text = if (deleteMode) "退出卸载模式" else "卸载模式",
                    icon = Icons.Default.Delete,
                    selected = deleteMode,
                    compact = true,
                    onClick = { deleteMode = !deleteMode }
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(if (isMobile) 4 else 6),
            horizontalArrangement = Arrangement.spacedBy(if (isMobile) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (isMobile) 10.dp else 14.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(apps, key = { it.getPack() }) { app ->
                val iconBmp = remember(app.getPack()) { drawableToImageBitmap(app.getIcon()) }
                TvFocusableSurface(
                    onClick = {
                        if (deleteMode) {
                            try {
                                val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.getPack()}")).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            } catch (_: Throwable) {
                            }
                        } else {
                            val pm = context.packageManager
                            val launch = pm.getLaunchIntentForPackage(app.getPack())
                                ?: pm.getLeanbackLaunchIntentForPackage(app.getPack())
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(launch)
                            }
                        }
                    },
                    onLongClick = { deleteMode = !deleteMode },
                    contentPadding = PaddingValues(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(56.dp)) {
                            if (iconBmp != null) {
                                Image(bitmap = iconBmp, contentDescription = app.getName(), modifier = Modifier.fillMaxSize())
                            }
                            if (deleteMode) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color(0xAA000000), RoundedCornerShape(10.dp))
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFFF5252))
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = app.getName() ?: "",
                            color = Color.White,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

private fun drawableToImageBitmap(drawable: Drawable?): ImageBitmap? {
    if (drawable == null) return null
    return try {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap.asImageBitmap()
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 96
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 96
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}
