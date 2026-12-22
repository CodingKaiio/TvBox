package com.quick.tvbox.ui.compose.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.download.DOWNLOAD_THREAD_RANGE
import com.quick.tvbox.download.downloadThreadCount
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig

@Composable
internal fun DownloadThreadsButton() {
    DownloadThreadSettings { label, onClick ->
        TvActionButton(label, onClick, compact = true)
    }
}

@Composable
internal fun DownloadThreadSettings(entry: @Composable (label: String, onClick: () -> Unit) -> Unit) {
    var count by remember { mutableIntStateOf(downloadThreadCount()) }
    var showDialog by remember { mutableStateOf(false) }
    entry("$count 线程") { showDialog = true }
    if (!showDialog) return

    TvAdaptiveDialog(title = "每个视频的下载线程数", width = 420.dp, onDismiss = { showDialog = false }) {
        val context = LocalContext.current
        val focus = remember { FocusRequester() }
        BoxWithConstraints {
            val columns = if (maxWidth < 280.dp) 2 else 4
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "设置每集并发上限，新任务或恢复下载时生效。弱网自动降速，播放时优先保证缓冲。不支持分片的直链使用单线程。",
                    color = Color(0xCCFFFFFF), fontSize = 13.sp
                )
                for (row in DOWNLOAD_THREAD_RANGE.chunked(columns)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (threads in row) {
                            val current = threads == count
                            TvActionButton(
                                text = "$threads 线程", compact = true, selected = current,
                                modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                                    .semantics { selected = current }
                                    .then(if (current) Modifier.focusRequester(focus) else Modifier),
                                onClick = {
                                    if (current || Hawk.put(HawkConfig.DOWNLOAD_THREADS, threads)) {
                                        count = threads
                                        showDialog = false
                                    } else {
                                        Toast.makeText(context, "下载线程数保存失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (!LocalIsMobile.current) LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}
