package com.quick.tvbox.ui.compose.dialogs

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hjq.permissions.XXPermissions
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ClanAddress
import com.quick.tvbox.api.SubscriptionLoader
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.components.QrCodeImage
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.viewmodel.SubscriptionViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

@Composable
internal fun sourceLabel(address: String): String = when {
    address.startsWith("content://") -> {
        val resolver = LocalContext.current.contentResolver
        val name by produceState<String?>(null, address) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = Uri.parse(address.substringBefore(";pk;"))
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
            }
        }
        name?.let { "本地文件 · $it" } ?: "本地文件"
    }
    ClanAddress.isClan(address) -> Uri.decode(address.substringBefore(";pk;"))
    else -> address.substringBefore(";pk;")
}

@Composable
internal fun SubscriptionDialogs(model: SubscriptionViewModel) {
    when (model.dialog) {
        SubscriptionViewModel.Dialog.NONE -> Unit
        SubscriptionViewModel.Dialog.PROGRESS -> TvAdaptiveDialog(
            title = "切换点播订阅", width = 440.dp, onDismiss = model::dismiss, dismissLabel = "取消"
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 3.dp)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.progress.orEmpty(), color = Color.White)
                    Text(sourceLabel(model.draft), fontSize = 12.sp, color = Color.LightGray, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        SubscriptionViewModel.Dialog.EDIT -> UrlInputWithQrDialog(
            title = "点播订阅", initialValue = model.draft, hint = "支持 HTTP(S)、clan://localhost/TVBox/config.json 和局域网 clan://主机:端口/路径",
            extensions = setOf("json", "txt", "conf", "config"),
            error = model.error, onOpenHistory = { model.edit(history = true) },
            onDraftChange = model::updateDraft, onConfirm = { model.load(it) }, onDismiss = model::dismiss
        )
        SubscriptionViewModel.Dialog.HISTORY -> {
            val history = remember {
                mutableStateListOf<String>().apply {
                    addAll(Hawk.get<ArrayList<String>>(HawkConfig.API_HISTORY, arrayListOf()).distinct())
                }
            }
            TvAdaptiveDialog(title = "订阅历史 · ${history.size}", width = 600.dp, onDismiss = { model.edit() }, dismissLabel = "返回") {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (history.isEmpty()) item {
                        Text("暂无记录，成功加载的订阅会保存在这里。", color = Color.LightGray, modifier = Modifier.padding(vertical = 16.dp))
                    }
                    items(history, key = { it }) { url ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvFocusableSurface(
                                onClick = { model.load(url) }, selected = url == model.address, focusScale = 1.015f,
                                contentPadding = PaddingValues(12.dp), modifier = Modifier.weight(1f)
                            ) {
                                Text((if (url == model.address) "当前 · " else "") + sourceLabel(url), color = Color.White,
                                    fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            TvActionButton(text = "删除", compact = true, onClick = {
                                history.remove(url)
                                Hawk.put(HawkConfig.API_HISTORY, ArrayList(history))
                            })
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun UrlInputWithQrDialog(
    title: String,
    initialValue: String,
    hint: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    extensions: Set<String> = emptySet(),
    onOpenHistory: (() -> Unit)? = null,
    onDraftChange: (String) -> Unit = {},
    error: String? = null
) {
    val context = LocalContext.current
    val mobile = LocalIsMobile.current
    val subscription = onOpenHistory != null
    var input by rememberSaveable { mutableStateOf(initialValue) }
    var message by remember(error) { mutableStateOf(error) }
    var browse by rememberSaveable { mutableStateOf(false) }
    var showQr by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val fileFocus = remember { FocusRequester() }
    val remote = remember { runCatching { ControlManager.get().getAddress(false) }.getOrNull().orEmpty() }
    val permissions = remember { DefaultConfig.StoragePermissionGroup() }
    var storageGranted by remember { mutableStateOf(XXPermissions.isGranted(context, permissions)) }
    val needsAccess = extensions.isNotEmpty() && ClanAddress.isLocal(input.trim()) && !storageGranted
    val scope = rememberCoroutineScope()
    fun update(value: String) {
        message = null
        input = value
        onDraftChange(value)
    }
    fun withStorage(action: () -> Unit) {
        keyboard?.hide()
        if (XXPermissions.isGranted(context, permissions)) {
            storageGranted = true
            action()
        } else if (context is Activity) {
            message = "请允许访问本机存储，或改用「本地文件」只授权一个文件。"
            runCatching {
                XXPermissions.with(context).permission(permissions).request { _, granted ->
                    if (granted && scope.isActive) {
                        storageGranted = true
                        message = null
                        action()
                    }
                }
            }.onFailure { message = "无法打开授权页面，请在系统设置中允许访问文件。" }
        }
    }
    fun submit() {
        keyboard?.hide()
        val address = input.trim()
        if (subscription && address.isBlank()) message = "请输入地址或选择本地文件"
        else if (needsAccess) withStorage { if (input.trim() == address) onConfirm(address) }
        else onConfirm(address)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            update(uri.toString())
        } catch (_: SecurityException) {
            message = "无法保留文件授权，请改用「本地目录」选择"
        }
    }
    fun browseDirectory() {
        withStorage { browse = true }
    }
    if (browse) {
        ComposeFileChooserDialog(
            title = "选择${if (subscription) "点播配置" else "直播列表"}", selectDirectoryOnly = false,
            allowedExtensions = extensions, restrictTo = Environment.getExternalStorageDirectory(),
            onDismiss = { browse = false }, onSelected = { file ->
                browse = false
                try {
                    update(SubscriptionLoader.localAddress(file))
                } catch (_: Exception) {
                    message = "该文件无法访问，请使用系统文件选择器"
                }
            }
        )
        return
    }
    TvAdaptiveDialog(title = title, width = 580.dp, onDismiss = onDismiss) {
        if (!mobile && extensions.isNotEmpty()) {
            LaunchedEffect(Unit) { fileFocus.requestFocus() }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val document = input.startsWith("content://")
            OutlinedTextField(
                value = if (document) sourceLabel(input) else input, readOnly = document,
                onValueChange = ::update, singleLine = true, isError = message != null,
                label = { Text(if (extensions.isNotEmpty()) "订阅地址" else "地址") },
                placeholder = { Text(if (extensions.isNotEmpty()) "https://… 或 clan://…" else "https://…") },
                trailingIcon = if (input.isBlank()) null else {{
                    IconButton(onClick = { update("") }) { Icon(Icons.Default.Close, contentDescription = "清空地址") }
                }},
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }), modifier = Modifier.fillMaxWidth()
            )
            Text(message ?: if (needsAccess) "本机 clan 地址需要存储权限。只读取单个文件也可选择「本地文件」。" else hint,
                color = if (message != null) MaterialTheme.colorScheme.error else Color(0xCCFFFFFF), fontSize = 13.sp)
            if (extensions.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvActionButton("本地文件", icon = Icons.Default.Description, compact = mobile,
                        modifier = Modifier.weight(1f).focusRequester(fileFocus).heightIn(min = 40.dp), onClick = {
                        keyboard?.hide()
                        try {
                            picker.launch(arrayOf("*/*"))
                        } catch (_: ActivityNotFoundException) {
                            browseDirectory()
                        }
                    })
                    TvActionButton("本地目录", icon = Icons.Default.Folder, compact = mobile, modifier = Modifier.weight(1f).heightIn(min = 40.dp), onClick = ::browseDirectory)
                }
                if (subscription) Text("含相对路径的配置请从「本地目录」选择。", fontSize = 12.sp, color = Color(0xAAFFFFFF))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onOpenHistory != null) {
                    TvActionButton("历史记录", icon = Icons.Default.History, compact = true, onClick = onOpenHistory, modifier = Modifier.weight(1f))
                }
                if (remote.isNotBlank()) {
                    TvActionButton(if (showQr) "收起扫码" else "扫码推送", icon = Icons.Default.QrCode2, compact = true,
                        onClick = { keyboard?.hide(); showQr = !showQr }, modifier = Modifier.weight(1f))
                }
            }
            if (showQr) {
                Row(Modifier.fillMaxWidth().background(Color(0x16FFFFFF), RoundedCornerShape(10.dp)).padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QrCodeImage(content = remote, modifier = Modifier.size(if (mobile) 92.dp else 110.dp))
                    Text("同一网络下扫码或访问\n$remote", fontSize = 13.sp, color = Color.White)
                }
            }
            TvActionButton(if (needsAccess) "授权并加载" else if (!subscription) "保存" else if (message != null) "重新加载" else "加载订阅",
                onClick = ::submit, isPrimaryHero = true, modifier = Modifier.fillMaxWidth())
        }
    }
}
