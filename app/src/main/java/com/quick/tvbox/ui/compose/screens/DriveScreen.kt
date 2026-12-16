package com.quick.tvbox.ui.compose.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonObject
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.DriveFolderFile
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.RoomDataManger
import com.quick.tvbox.cache.StorageDrive
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.ui.compose.components.TvActionButton
import com.quick.tvbox.ui.compose.components.TvAdaptiveDialog
import com.quick.tvbox.ui.compose.components.TvFilterChip
import com.quick.tvbox.ui.compose.components.TvFocusableSurface
import com.quick.tvbox.ui.compose.dialogs.ComposeFileChooserDialog
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.LocalIsMobile
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.StorageDriveType
import com.quick.tvbox.viewmodel.drive.AbstractDriveViewModel
import com.quick.tvbox.viewmodel.drive.AlistDriveViewModel
import com.quick.tvbox.viewmodel.drive.LocalDriveViewModel
import com.quick.tvbox.viewmodel.drive.WebDAVDriveViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private val MEDIA_EXTENSIONS = setOf(
    "mp4", "mkv", "avi", "mov", "flv", "wmv", "ts", "m2ts", "webm", "rmvb", "m3u8", "mp3", "flac", "wav", "aac", "m4a"
)
private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt")
private val DRIVE_SORT_NAMES = listOf("名称正序", "名称倒序", "时间最新", "时间最早")

private enum class DriveAddModal {
    NONE, TYPE_PICKER, LOCAL_PICKER, WEBDAV_FORM, ALIST_FORM
}

/**
 * 网盘与本地存储挂载浏览页（全量替代原 DriveActivity + WebdavDialog + AlistDriveDialog）：
 * - 支持本地存储、WebDAV、Alist v2/v3 三种驱动器的添加、删除与目录层级浏览；
 * - 返回键优先向上退回父级文件夹；
 * - 点击媒体文件时自动收集当前目录下所有音视频构建连续播放剧集列表（VodInfo），并自动匹配同名外挂字幕直接调用 ExoPlayer 播放！
 */
@Composable
fun DriveScreen(
    onNavigateVodPlay: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val isMobile = LocalIsMobile.current
    val scope = rememberCoroutineScope()

    val drivesFlow = remember { AppDataManager.get().storageDriveDao.observeAll() }
    val drives by drivesFlow.collectAsState(initial = emptyList())

    var selectedDriveId by remember { mutableIntStateOf(-1) }
    var deleteDriveMode by remember { mutableStateOf(false) }
    var sortType by remember { mutableIntStateOf(Hawk.get(HawkConfig.STORAGE_DRIVE_SORT, 0)) }
    var addModal by remember { mutableStateOf(DriveAddModal.NONE) }

    var activeVm by remember { mutableStateOf<AbstractDriveViewModel?>(null) }
    var currentPathLabel by remember { mutableStateOf("") }
    var isLoadingFolder by remember { mutableStateOf(false) }
    val folderItems = remember { mutableStateListOf<DriveFolderFile>() }

    fun loadCurrentNode(vm: AbstractDriveViewModel) {
        isLoadingFolder = true
        vm.setSortType(sortType)
        val path = vm.loadData(object : AbstractDriveViewModel.LoadDataCallback {
            override fun callback(list: MutableList<DriveFolderFile>?, alreadySorted: Boolean) {
                App.post {
                    isLoadingFolder = false
                    folderItems.clear()
                    // 过滤掉旧版列表第 0 项用于回退的空名称节点（顶栏与物理返回键已原生支持上级回退）
                    list?.filter { !it.name.isNullOrEmpty() }?.let { folderItems.addAll(it) }
                }
            }

            override fun fail(msg: String?) {
                App.post {
                    isLoadingFolder = false
                    Toast.makeText(context, msg ?: "目录读取失败", Toast.LENGTH_SHORT).show()
                }
            }
        })
        currentPathLabel = path.orEmpty().ifEmpty { "/" }
    }

    fun openDrive(drive: StorageDrive) {
        selectedDriveId = drive.id
        val driveRoot = DriveFolderFile(drive)
        val vm: AbstractDriveViewModel = when (driveRoot.driveType) {
            StorageDriveType.TYPE.LOCAL -> LocalDriveViewModel()
            StorageDriveType.TYPE.WEBDAV -> WebDAVDriveViewModel()
            StorageDriveType.TYPE.ALISTWEB -> AlistDriveViewModel()
            else -> LocalDriveViewModel()
        }
        vm.currentDrive = driveRoot
        vm.currentDriveNote = null
        activeVm = vm
        folderItems.clear()
        loadCurrentNode(vm)
    }

    fun navigateUpOneFolder(): Boolean {
        val vm = activeVm ?: return false
        val curNode = vm.currentDriveNote ?: return false
        val parent = curNode.parentFolder ?: return false
        vm.currentDriveNote = parent
        loadCurrentNode(vm)
        return true
    }

    fun buildMediaUrl(vm: AbstractDriveViewModel, item: DriveFolderFile, onUrlReady: (url: String, headers: Map<String, String>?) -> Unit) {
        val root = vm.currentDrive
        val relPath = item.accessingPathStr + item.name
        when (root.driveType) {
            StorageDriveType.TYPE.LOCAL -> {
                onUrlReady(root.name + relPath, null)
            }
            StorageDriveType.TYPE.WEBDAV -> {
                val baseUrl = root.config?.get("url")?.asString.orEmpty()
                val cred = root.webDAVBase64Credential
                val hdrs = if (!cred.isNullOrEmpty()) mapOf("Authorization" to "Basic $cred") else null
                onUrlReady(baseUrl + relPath, hdrs)
            }
            StorageDriveType.TYPE.ALISTWEB -> {
                (vm as? AlistDriveViewModel)?.loadFile(item, object : AlistDriveViewModel.LoadFileCallback {
                    override fun callback(fileUrl: String?) {
                        if (!fileUrl.isNullOrEmpty()) {
                            App.post { onUrlReady(fileUrl, null) }
                        }
                    }

                    override fun fail(msg: String?) {
                        App.post {
                            Toast.makeText(context, msg ?: "获取 Alist 直链失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                })
            }
            else -> {}
        }
    }

    fun handleItemClick(item: DriveFolderFile) {
        val vm = activeVm ?: return
        if (!item.isFile) {
            vm.currentDriveNote = item
            loadCurrentNode(vm)
            return
        }
        val ext = item.fileType?.lowercase().orEmpty()
        if (!MEDIA_EXTENSIONS.contains(ext)) {
            Toast.makeText(context, "暂不支持直接播放 .$ext 文件", Toast.LENGTH_SHORT).show()
            return
        }

        // 自动匹配同目录下同名外挂字幕
        val baseName = item.name.substringBeforeLast('.')
        val matchedSubFile = folderItems.firstOrNull { f ->
            f.isFile && SUBTITLE_EXTENSIONS.contains(f.fileType?.lowercase()) &&
                f.name.startsWith(baseName, ignoreCase = true)
        }

        buildMediaUrl(vm, item) { mediaUrl, headers ->
            if (matchedSubFile != null) {
                buildMediaUrl(vm, matchedSubFile) { subUrl, _ ->
                    NavSessionStore.prepareDirectPlay(
                        url = mediaUrl,
                        title = item.name,
                        headers = headers,
                        subtitleUrl = subUrl
                    )
                    onNavigateVodPlay()
                }
            } else {
                // 若是本地目录或 WebDAV，将同目录媒体构建为可上下集连播的播放列表
                if (vm.currentDrive.driveType == StorageDriveType.TYPE.LOCAL) {
                    val mediaSiblings = folderItems.filter {
                        it.isFile && MEDIA_EXTENSIONS.contains(it.fileType?.lowercase())
                    }
                    val vod = VodInfo().apply {
                        id = mediaUrl
                        name = vm.currentDriveNote?.name?.ifEmpty { vm.currentDrive.name } ?: "本地媒体"
                        playFlag = "本地播放"
                        seriesFlags = arrayListOf(VodInfo.VodSeriesFlag("本地播放"))
                        val series = mediaSiblings.map { sib ->
                            VodInfo.VodSeries(sib.name, vm.currentDrive.name + sib.accessingPathStr + sib.name)
                        }
                        seriesMap = linkedMapOf("本地播放" to series)
                        val clickedIdx = mediaSiblings.indexOf(item).coerceAtLeast(0)
                        playGroupCount = 20
                        playGroup = clickedIdx / 20
                        playIndex = clickedIdx % 20
                    }
                    NavSessionStore.prepareVodPlay("", vod)
                } else {
                    NavSessionStore.prepareDirectPlay(
                        url = mediaUrl,
                        title = item.name,
                        headers = headers
                    )
                }
                onNavigateVodPlay()
            }
        }
    }

    LaunchedEffect(drives) {
        if (selectedDriveId == -1 && drives.isNotEmpty()) {
            openDrive(drives.first())
        }
    }

    BackHandler {
        if (!navigateUpOneFolder()) {
            onBack()
        }
    }

    val folderListPane: @Composable (Modifier) -> Unit = { paneMod ->
        Box(
            modifier = paneMod
                .background(Color(0x66161924), RoundedCornerShape(12.dp))
                .padding(12.dp)
        ) {
            if (isLoadingFolder) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else if (folderItems.isEmpty()) {
                Text(
                    text = if (drives.isEmpty()) "请先挂载本地目录、WebDAV 或 Alist 网盘" else "当前目录为空",
                    color = Color(0x88FFFFFF),
                    fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(folderItems, key = { "${it.accessingPathStr}/${it.name}" }) { item ->
                        val isMedia = item.isFile && MEDIA_EXTENSIONS.contains(item.fileType?.lowercase())
                        TvFocusableSurface(
                            onClick = { handleItemClick(item) },
                            focusScale = 1.01f,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = if (!item.isFile) Icons.Default.Folder else Icons.Default.Movie,
                                        contentDescription = null,
                                        tint = when {
                                            !item.isFile -> Color(0xFFFFCA28)
                                            isMedia -> Color(0xFF81C784)
                                            else -> Color(0x99FFFFFF)
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = item.name ?: "",
                                        color = Color.White,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val dateText = item.formattedLastModified.orEmpty()
                                if (!isMobile && dateText.isNotEmpty()) {
                                    Text(dateText, color = Color(0x88FFFFFF), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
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
        if (isMobile) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TvActionButton(
                        text = "返回",
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        compact = true,
                        onClick = {
                            if (!navigateUpOneFolder()) onBack()
                        }
                    )
                    Text("网盘媒体", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TvActionButton(
                        text = DRIVE_SORT_NAMES.getOrElse(sortType) { "正序" },
                        icon = Icons.AutoMirrored.Filled.Sort,
                        compact = true,
                        onClick = {
                            sortType = (sortType + 1) % DRIVE_SORT_NAMES.size
                            Hawk.put(HawkConfig.STORAGE_DRIVE_SORT, sortType)
                            activeVm?.let { loadCurrentNode(it) }
                        }
                    )
                    TvActionButton(
                        text = if (deleteDriveMode) "完成" else "管理",
                        icon = Icons.Default.Delete,
                        selected = deleteDriveMode,
                        compact = true,
                        onClick = { deleteDriveMode = !deleteDriveMode }
                    )
                    TvActionButton(
                        text = "添加",
                        icon = Icons.Default.Add,
                        selected = true,
                        compact = true,
                        onClick = { addModal = DriveAddModal.TYPE_PICKER }
                    )
                }
            }

            if (drives.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(drives, key = { it.id }) { drive ->
                        TvFilterChip(
                            text = if (deleteDriveMode) "删除: ${drive.name}" else (drive.name ?: "存储"),
                            selected = drive.id == selectedDriveId,
                            onClick = {
                                if (deleteDriveMode) {
                                    scope.launch(Dispatchers.IO) {
                                        RoomDataManger.deleteDrive(drive.id)
                                    }
                                    if (selectedDriveId == drive.id) {
                                        selectedDriveId = -1
                                        activeVm = null
                                        folderItems.clear()
                                    }
                                } else {
                                    openDrive(drive)
                                }
                            }
                        )
                    }
                }
            }

            if (currentPathLabel.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "路径：$currentPathLabel",
                    color = Color(0x99FFFFFF),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            folderListPane(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        } else {
            // 顶栏
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TvActionButton(
                        text = "返回",
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        compact = true,
                        onClick = {
                            if (!navigateUpOneFolder()) onBack()
                        }
                    )
                    Text("网盘与本地媒体库", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (currentPathLabel.isNotEmpty()) {
                        Text(
                            text = currentPathLabel,
                            color = Color(0xAAFFFFFF),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.width(360.dp)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        text = "排序：${DRIVE_SORT_NAMES.getOrElse(sortType) { "名称正序" }}",
                        icon = Icons.AutoMirrored.Filled.Sort,
                        compact = true,
                        onClick = {
                            sortType = (sortType + 1) % DRIVE_SORT_NAMES.size
                            Hawk.put(HawkConfig.STORAGE_DRIVE_SORT, sortType)
                            activeVm?.let { loadCurrentNode(it) }
                        }
                    )
                    TvActionButton(
                        text = if (deleteDriveMode) "完成管理" else "删除驱动器",
                        icon = Icons.Default.Delete,
                        selected = deleteDriveMode,
                        compact = true,
                        onClick = { deleteDriveMode = !deleteDriveMode }
                    )
                    TvActionButton(
                        text = "添加存储源",
                        icon = Icons.Default.Add,
                        selected = true,
                        compact = true,
                        onClick = { addModal = DriveAddModal.TYPE_PICKER }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // 左栏：已挂载驱动器列表
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .width(230.dp)
                        .fillMaxHeight()
                        .background(Color(0x88161924), RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    if (drives.isEmpty()) {
                        item {
                            Text(
                                text = "尚未添加任何存储源，请点击右上角「添加存储源」",
                                color = Color(0x88FFFFFF),
                                fontSize = 13.sp,
                                modifier = Modifier.padding(8.dp)
                            )
                        }
                    } else {
                        items(drives, key = { it.id }) { drive ->
                            val typeLabel = when (drive.type) {
                                StorageDriveType.TYPE.WEBDAV.ordinal -> "WebDAV"
                                StorageDriveType.TYPE.ALISTWEB.ordinal -> "Alist"
                                else -> "本地"
                            }
                            TvFocusableSurface(
                                onClick = {
                                    if (deleteDriveMode) {
                                        scope.launch(Dispatchers.IO) {
                                            RoomDataManger.deleteDrive(drive.id)
                                        }
                                        if (selectedDriveId == drive.id) {
                                            selectedDriveId = -1
                                            activeVm = null
                                            folderItems.clear()
                                        }
                                    } else {
                                        openDrive(drive)
                                    }
                                },
                                selected = drive.id == selectedDriveId,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (deleteDriveMode) Icons.Default.Delete
                                        else if (drive.type == StorageDriveType.TYPE.LOCAL.ordinal) Icons.Default.Storage
                                        else Icons.Default.Cloud,
                                        contentDescription = null,
                                        tint = if (deleteDriveMode) Color(0xFFFF5252) else Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(
                                            text = drive.name ?: "",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = typeLabel,
                                            color = Color(0x99FFFFFF),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 右栏：目录文件列表
                folderListPane(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }

    // ====== 添加驱动器弹窗流 ======
    when (addModal) {
        DriveAddModal.TYPE_PICKER -> {
            TvAdaptiveDialog(
                title = "选择要添加的存储类型",
                width = 460.dp,
                onDismiss = { addModal = DriveAddModal.NONE }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        text = "本地存储 / 外接移动硬盘目录",
                        icon = Icons.Default.Storage,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { addModal = DriveAddModal.LOCAL_PICKER }
                    )
                    TvActionButton(
                        text = "WebDAV 网络云盘 / NAS",
                        icon = Icons.Default.Cloud,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { addModal = DriveAddModal.WEBDAV_FORM }
                    )
                    TvActionButton(
                        text = "Alist 网盘服务 (支持 v2 / v3)",
                        icon = Icons.Default.Cloud,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { addModal = DriveAddModal.ALIST_FORM }
                    )
                }
            }
        }
        DriveAddModal.LOCAL_PICKER -> {
            ComposeFileChooserDialog(
                title = "选择要挂载的本地目录",
                selectDirectoryOnly = true,
                onSelected = { dir ->
                    scope.launch(Dispatchers.IO) {
                        RoomDataManger.insertDriveRecord(dir.absolutePath, StorageDriveType.TYPE.LOCAL, null)
                    }
                    addModal = DriveAddModal.NONE
                },
                onDismiss = { addModal = DriveAddModal.NONE }
            )
        }
        DriveAddModal.WEBDAV_FORM -> {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("http://") }
            var initPath by remember { mutableStateOf("") }
            var username by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }

            TvAdaptiveDialog(
                title = "新增 WebDAV 存储源",
                width = 560.dp,
                onDismiss = { addModal = DriveAddModal.NONE }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("显示名称 (如 家庭NAS)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("服务器地址 (如 http://192.168.1.2:5005)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = initPath, onValueChange = { initPath = it }, singleLine = true, label = { Text("初始子目录 (可选，如 /movies)") }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(value = username, onValueChange = { username = it }, singleLine = true, label = { Text("账号") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true, label = { Text("密码") }, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TvActionButton(
                            text = "保存挂载",
                            selected = true,
                            onClick = {
                                if (url.isNotBlank()) {
                                    val cfg = JsonObject().apply {
                                        addProperty("url", url.trim().trimEnd('/'))
                                        addProperty("initPath", initPath.trim())
                                        addProperty("username", username.trim())
                                        addProperty("password", password)
                                    }
                                    val displayName = name.trim().ifEmpty { "WebDAV" }
                                    scope.launch(Dispatchers.IO) {
                                        RoomDataManger.insertDriveRecord(displayName, StorageDriveType.TYPE.WEBDAV, cfg)
                                    }
                                    addModal = DriveAddModal.NONE
                                }
                            }
                        )
                    }
                }
            }
        }
        DriveAddModal.ALIST_FORM -> {
            var name by remember { mutableStateOf("") }
            var url by remember { mutableStateOf("http://") }
            var initPath by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }

            TvAdaptiveDialog(
                title = "新增 Alist 网盘源",
                width = 540.dp,
                onDismiss = { addModal = DriveAddModal.NONE }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("显示名称 (如 Alist云盘)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = url, onValueChange = { url = it }, singleLine = true, label = { Text("Alist 地址 (如 http://192.168.1.2:5244)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = initPath, onValueChange = { initPath = it }, singleLine = true, label = { Text("初始路径 (可选，如 /阿里云盘)") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = password, onValueChange = { password = it }, singleLine = true, label = { Text("访问密码 (无密码留空)") }, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TvActionButton(
                            text = "保存挂载",
                            selected = true,
                            onClick = {
                                if (url.isNotBlank()) {
                                    val cfg = JsonObject().apply {
                                        addProperty("url", url.trim().trimEnd('/'))
                                        addProperty("initPath", initPath.trim())
                                        addProperty("password", password)
                                    }
                                    val displayName = name.trim().ifEmpty { "Alist" }
                                    scope.launch(Dispatchers.IO) {
                                        RoomDataManger.insertDriveRecord(displayName, StorageDriveType.TYPE.ALISTWEB, cfg)
                                    }
                                    addModal = DriveAddModal.NONE
                                }
                            }
                        )
                    }
                }
            }
        }
        DriveAddModal.NONE -> {}
    }
}
