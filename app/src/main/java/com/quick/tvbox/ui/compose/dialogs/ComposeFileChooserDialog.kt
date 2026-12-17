package com.quick.tvbox.ui.compose.dialogs

import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 纯 Compose 双模文件/目录选择器（100% 替代旧 android-file-chooser 库）：
 * 支持选择目录（本地网盘挂载）或按扩展名过滤文件（本地外挂字幕 srt/ass/vtt、本地壁纸 jpg/png/webp 等）。
 */
@Composable
fun ComposeFileChooserDialog(
    title: String,
    selectDirectoryOnly: Boolean,
    allowedExtensions: Set<String> = emptySet(),
    initialPath: String? = null,
    restrictTo: File? = null,
    onSelected: (File) -> Unit,
    onDismiss: () -> Unit
) {
    val rootDir = remember {
        val start = initialPath?.let { File(it) }?.takeIf { it.exists() }
        start ?: Environment.getExternalStorageDirectory()
    }
    var currentDir by remember { mutableStateOf(if (rootDir.isDirectory) rootDir else rootDir.parentFile ?: rootDir) }

    val parent = currentDir.parentFile?.takeIf { currentDir != restrictTo && it.canRead() }
    val entries by produceState<List<File>?>(null, currentDir, selectDirectoryOnly, allowedExtensions) {
        value = null
        val dir = currentDir
        value = withContext(Dispatchers.IO) {
            dir.listFiles()?.filter { f ->
                !f.name.startsWith(".") && (f.isDirectory || !selectDirectoryOnly &&
                    (allowedExtensions.isEmpty() || f.extension.lowercase() in allowedExtensions))
            }?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).orEmpty()
        }
    }

    TvAdaptiveDialog(
        title = title,
        width = 620.dp,
        onDismiss = { if (parent != null && restrictTo != null) currentDir = parent else onDismiss() },
        dismissLabel = if (parent != null && restrictTo != null) "返回" else "关闭"
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = currentDir.absolutePath,
                    color = Color(0xBBFFFFFF),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (parent != null) {
                    TvActionButton(
                        text = "上级目录",
                        icon = Icons.Default.ArrowUpward,
                        compact = true,
                        onClick = { currentDir = parent }
                    )
                }
                if (selectDirectoryOnly) {
                    Spacer(modifier = Modifier.width(8.dp))
                    TvActionButton(
                        text = "选定当前目录",
                        icon = Icons.Default.Check,
                        selected = true,
                        compact = true,
                        onClick = { onSelected(currentDir) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val files = entries
            LazyColumn(
                state = key(currentDir) { androidx.compose.foundation.lazy.rememberLazyListState() },
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 300.dp)
            ) {
                if (files.isNullOrEmpty()) {
                    item(key = "_empty_") {
                        Text(
                            text = when {
                                files == null -> "正在读取目录…"
                                !currentDir.canRead() -> "无法读取此目录，请检查存储权限"
                                else -> "当前目录下没有匹配的文件或子目录"
                            },
                            color = Color(0x88FFFFFF),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    items(files, key = { it.absolutePath }) { file ->
                        TvFocusableSurface(
                            onClick = {
                                if (file.isDirectory) {
                                    currentDir = file
                                } else {
                                    onSelected(file)
                                }
                            },
                            focusScale = 1.02f,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (file.isDirectory) Icons.Default.Folder else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = if (file.isDirectory) Color(0xFFFFCA28) else Color(0xFF90CAF9),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = file.name,
                                    color = Color.White,
                                    fontSize = 14.sp,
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
}
