package com.quick.tvbox.ui.compose.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.download.OfflineDownloadManager
import com.quick.tvbox.download.OfflineFiles
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun DownloadDirectoryButton(path: String, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick, modifier = Modifier.fillMaxWidth(), focusScale = 1.01f,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Folder, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text("缓存路径", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text(path.ifBlank { "查看本地文件" }, color = Color(0xCCFFFFFF), fontSize = 11.sp)
            }
            Icon(Icons.Default.ChevronRight, "浏览缓存目录", tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

internal class DownloadFolder(val task: DownloadTaskEntity? = null)

private class DirectoryEntry(val file: File, val bytes: Long?)
private class DirectoryView(val path: String?, val entries: List<DirectoryEntry>, val hint: String)

// 仅列出本层；不跟随链接、不启动外部文件管理器，也不因网速/进度更新而重复扫描分片。
private fun readDirectory(task: DownloadTaskEntity?, child: File?): DirectoryView {
    var path: String? = null
    return try {
        val root = OfflineDownloadManager.getDownloadRootDir()
        val dir = child ?: task?.let { OfflineFiles.taskDirectory(root, it) } ?: root
        path = dir.absolutePath
        val entries = OfflineFiles.listFiles(root, dir).map { file ->
            DirectoryEntry(file, if (file.isDirectory) null else file.length())
        }
        val count = entries.count { it.bytes != null }
        val hint = when {
            entries.isEmpty() -> "当前目录为空"
            count == 0 -> "${entries.size} 个目录 · 选择目录查看文件"
            else -> "本层 $count 个文件 · " + OfflineDownloadManager.formatBytes(entries.sumOf { it.bytes ?: 0L }) +
                " · 点文件复制完整路径"
        }
        DirectoryView(path, entries, hint)
    } catch (_: Exception) {
        DirectoryView(path, emptyList(), "目录尚未创建、已被删除或当前不可访问，请刷新重试。")
    }
}

@Composable
internal fun DownloadFilesDialog(folder: DownloadFolder, tasks: List<DownloadTaskEntity>, onClose: () -> Unit) {
    val context = LocalContext.current
    val stack = remember { mutableStateListOf<File>() }
    val current = stack.lastOrNull()
    var refresh by remember { mutableIntStateOf(0) }
    var view by remember(current, refresh) { mutableStateOf<DirectoryView?>(null) }
    val tasksByDirectory = remember(tasks) { tasks.associateBy { it.taskId } }
    val episode = folder.task ?: stack.firstOrNull()?.let { tasksByDirectory[it.name] }
    LaunchedEffect(current, refresh) {
        view = withContext(Dispatchers.IO) { readDirectory(folder.task, current) }
    }

    fun copyPath(path: String) {
        val copied = runCatching {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData.newPlainText("缓存路径", path))
        }.isSuccess
        Toast.makeText(context, if (copied) "已复制路径" else "无法复制路径", Toast.LENGTH_SHORT).show()
    }

    TvAdaptiveDialog(
        title = if (episode == null) "缓存目录" else "单集缓存文件",
        width = 640.dp, dismissLabel = if (current == null) "关闭" else "上一级",
        onDismiss = { if (stack.isEmpty()) onClose() else stack.removeAt(stack.lastIndex) }
    ) {
        val data = view
        if (data == null) {
            Text("正在读取目录…", color = Color.LightGray, fontSize = 14.sp)
            return@TvAdaptiveDialog
        }
        key(current) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 410.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(4.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (episode != null) {
                            Text(episode.fullLabel(), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                        data.path?.let { Text(it, color = Color.White, fontSize = 13.sp) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            data.path?.let { path ->
                                TvActionButton("复制路径", { copyPath(path) }, icon = Icons.Default.ContentCopy, compact = true)
                            }
                            TvActionButton("刷新", { refresh++ }, icon = Icons.Default.Refresh, compact = true)
                        }
                        Text(data.hint, color = Color.LightGray, fontSize = 12.sp)
                    }
                }
                items(data.entries, key = { it.file.absolutePath }) { entry ->
                    val file = entry.file
                    val isDir = entry.bytes == null
                    val task = if (isDir && current == null && folder.task == null) tasksByDirectory[file.name] else null
                    var showPath by remember { mutableStateOf(false) }
                    TvFocusableSurface(
                        onClick = {
                            if (isDir) stack.add(file) else {
                                showPath = true
                                copyPath(file.absolutePath)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(), focusScale = 1.01f, contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                if (task != null) Text(task.fullLabel(), color = Color.White, fontSize = 14.sp)
                                Text(if (showPath) file.absolutePath else file.name, color = Color(0xDDFFFFFF), fontSize = 12.sp)
                            }
                            if (entry.bytes != null) {
                                Text(OfflineDownloadManager.formatBytes(entry.bytes), color = Color.White, fontSize = 12.sp)
                            }
                            Icon(
                                if (isDir) Icons.Default.ChevronRight else Icons.Default.ContentCopy,
                                if (isDir) "打开目录" else "复制文件路径", tint = Color.White, modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
