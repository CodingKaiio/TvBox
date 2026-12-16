package com.quick.tvbox.download

import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.VodInfo
import com.quick.tvbox.cache.DownloadTaskDao
import com.quick.tvbox.cache.DownloadTaskEntity
import com.quick.tvbox.catvod.net.OkHttp
import com.quick.tvbox.data.AppDataManager
import com.quick.tvbox.player.engine.PlayUrlResolver
import com.quick.tvbox.player.engine.ResolvedPlayMedia
import com.quick.tvbox.util.AdBlocker
import com.quick.tvbox.util.FileUtils
import com.quick.tvbox.util.MD5
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

/**
 * 全协议离线视频缓存下载管理器：
 * 1. 自动复用 PlayUrlResolver 完整解析管线（Spider playerContent / VIP 解析 / 无头嗅探），获取真实流地址与专属请求头；
 * 2. 直链视频（MP4/MKV/FLV/MOV/TS）支持 HTTP Range 断点续传；
 * 3. HLS 流（M3U8）支持 Master 多码率优选、广告分片剔除、#EXT-X-KEY AES-128 密钥与 #EXT-X-MAP 初始化分片本地化、4 路分片并发下载与分片级断点续传，重写生成纯本地 local_index.m3u8，断网 100% 直接播放；
 * 4. 联动 Room Flow 实时更新 UI 与 DownloadForegroundService 通知栏进度。
 */
object OfflineDownloadManager {

    private const val MAX_CONCURRENT_TASKS = 2
    private const val HLS_SEGMENT_CONCURRENCY = 4

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val gson = Gson()

    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val pausedByUser = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var initialized = false

    private val downloadHttpClient: OkHttpClient by lazy {
        OkHttp.client().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val dao: DownloadTaskDao
        get() = AppDataManager.get().downloadTaskDao

    @Synchronized
    fun ensureInitialized() {
        if (initialized) return
        initialized = true
        scope.launch {
            try {
                // 进程重启后将上次未正常收尾的运行态任务统一置为已暂停，避免假死态
                dao.resetInFlightToPaused()
            } catch (_: Throwable) {
            }
        }
    }

    fun buildTaskId(sourceKey: String, vodId: String, playFlag: String, episodeIndex: Int): String {
        return MD5.string2MD5("$sourceKey|$vodId|$playFlag|$episodeIndex")
    }

    fun getDownloadRootDir(): File {
        val ctx = App.getInstance()
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "offline_downloads").apply {
            if (!exists()) mkdirs()
        }
    }

    fun getStorageSummary(): Pair<Long, Long> {
        val root = getDownloadRootDir()
        val used = computeDirBytes(root)
        val avail = try {
            val stat = StatFs(root.absolutePath)
            stat.availableBlocksLong * stat.blockSizeLong
        } catch (_: Throwable) {
            try {
                val stat = StatFs(Environment.getDataDirectory().absolutePath)
                stat.availableBlocksLong * stat.blockSizeLong
            } catch (_: Throwable) {
                0L
            }
        }
        return used to avail
    }

    private fun computeDirBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { computeDirBytes(it) } ?: 0L
    }

    /**
     * 批量添加选集到离线缓存队列
     * @return 本次实际新增或重新激活的任务数
     */
    fun enqueueEpisodes(
        sourceKey: String,
        vodInfo: VodInfo,
        playFlag: String,
        episodeIndices: List<Int>
    ): Int {
        ensureInitialized()
        val series = vodInfo.seriesMap?.get(playFlag).orEmpty()
        if (series.isEmpty() || episodeIndices.isEmpty()) return 0

        val sourceName = ApiConfig.get().getSource(sourceKey)?.name ?: sourceKey
        val vodId = vodInfo.id.orEmpty()
        val vodName = vodInfo.name?.takeIf { it.isNotBlank() } ?: "未知剧集"
        val vodPic = vodInfo.pic.orEmpty()
        val now = System.currentTimeMillis()

        val toUpsert = ArrayList<DownloadTaskEntity>()
        for (idx in episodeIndices.distinct().sorted()) {
            if (idx !in series.indices) continue
            val ep = series[idx]
            val epName = ep.name?.takeIf { it.isNotBlank() } ?: "第${idx + 1}集"
            val rawUrl = ep.url.orEmpty()
            if (rawUrl.isEmpty()) continue

            val taskId = buildTaskId(sourceKey, vodId, playFlag, idx)
            val existing = dao.getById(taskId)
            if (existing != null) {
                if (existing.isCompleted && localFileExists(existing.localPlayPath)) {
                    continue
                }
                if (existing.isActive && runningJobs.containsKey(taskId)) {
                    continue
                }
                pausedByUser.remove(taskId)
                toUpsert.add(
                    existing.copy(
                        status = DownloadTaskEntity.STATUS_QUEUED,
                        speedBytesPerSec = 0L,
                        errorMsg = "",
                        updatedAt = now
                    )
                )
            } else {
                val saveDir = File(getDownloadRootDir(), taskId).apply { mkdirs() }
                pausedByUser.remove(taskId)
                toUpsert.add(
                    DownloadTaskEntity(
                        taskId = taskId,
                        sourceKey = sourceKey,
                        sourceName = sourceName,
                        vodId = vodId,
                        vodName = vodName,
                        vodPic = vodPic,
                        playFlag = playFlag,
                        episodeName = epName,
                        episodeIndex = idx,
                        rawEpisodeUrl = rawUrl,
                        saveDirPath = saveDir.absolutePath,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }

        if (toUpsert.isNotEmpty()) {
            scope.launch {
                dao.upsertAll(toUpsert)
                pumpQueue()
            }
        }
        return toUpsert.size
    }

    fun pauseTask(taskId: String) {
        ensureInitialized()
        pausedByUser[taskId] = true
        runningJobs.remove(taskId)?.cancel()
        scope.launch {
            dao.updateStatus(taskId, DownloadTaskEntity.STATUS_PAUSED)
            refreshNotificationOrStop()
            pumpQueue()
        }
    }

    fun resumeTask(taskId: String) {
        ensureInitialized()
        pausedByUser.remove(taskId)
        scope.launch {
            val task = dao.getById(taskId) ?: return@launch
            if (task.isCompleted && localFileExists(task.localPlayPath)) return@launch
            dao.updateStatus(taskId, DownloadTaskEntity.STATUS_QUEUED, errorMsg = "")
            pumpQueue()
        }
    }

    fun retryTask(taskId: String) {
        ensureInitialized()
        pausedByUser.remove(taskId)
        scope.launch {
            val task = dao.getById(taskId) ?: return@launch
            // 重试时清空可能已过期的临时鉴权播放直链，重新走 Spider 解析最新直链，同时保留已下载分片/字节做续传
            dao.upsert(
                task.copy(
                    resolvedMediaUrl = "",
                    status = DownloadTaskEntity.STATUS_QUEUED,
                    speedBytesPerSec = 0L,
                    errorMsg = "",
                    updatedAt = System.currentTimeMillis()
                )
            )
            pumpQueue()
        }
    }

    fun pauseAll() {
        ensureInitialized()
        scope.launch {
            val all = dao.getAll()
            all.filter { it.isActive }.forEach { t ->
                pausedByUser[t.taskId] = true
                runningJobs.remove(t.taskId)?.cancel()
                dao.updateStatus(t.taskId, DownloadTaskEntity.STATUS_PAUSED)
            }
            DownloadForegroundService.stopIfRunning()
        }
    }

    fun resumeAll() {
        ensureInitialized()
        scope.launch {
            val all = dao.getAll()
            all.filter {
                it.status == DownloadTaskEntity.STATUS_PAUSED || it.status == DownloadTaskEntity.STATUS_FAILED
            }.forEach { t ->
                pausedByUser.remove(t.taskId)
                dao.updateStatus(t.taskId, DownloadTaskEntity.STATUS_QUEUED, errorMsg = "")
            }
            pumpQueue()
        }
    }

    fun deleteTask(taskId: String) {
        ensureInitialized()
        pausedByUser[taskId] = true
        runningJobs.remove(taskId)?.cancel()
        scope.launch {
            val task = dao.getById(taskId)
            dao.deleteById(taskId)
            val dir = if (!task?.saveDirPath.isNullOrEmpty()) {
                File(task!!.saveDirPath)
            } else {
                File(getDownloadRootDir(), taskId)
            }
            FileUtils.recursiveDelete(dir)
            refreshNotificationOrStop()
            pumpQueue()
        }
    }

    fun deleteSeries(sourceKey: String, vodId: String) {
        ensureInitialized()
        scope.launch {
            val list = dao.getByVod(sourceKey, vodId)
            list.forEach { t ->
                pausedByUser[t.taskId] = true
                runningJobs.remove(t.taskId)?.cancel()
                val dir = if (t.saveDirPath.isNotEmpty()) File(t.saveDirPath) else File(getDownloadRootDir(), t.taskId)
                FileUtils.recursiveDelete(dir)
            }
            dao.deleteByVod(sourceKey, vodId)
            refreshNotificationOrStop()
            pumpQueue()
        }
    }

    @Synchronized
    private fun pumpQueue() {
        scope.launch {
            while (runningJobs.size < MAX_CONCURRENT_TASKS) {
                val next = dao.getQueuedTasks().firstOrNull { !runningJobs.containsKey(it.taskId) } ?: break
                pausedByUser.remove(next.taskId)
                val job = scope.launch {
                    executeTask(next.taskId)
                }
                runningJobs[next.taskId] = job
            }
            refreshNotificationOrStop()
        }
    }

    private suspend fun executeTask(taskId: String) {
        try {
            var task = dao.getById(taskId) ?: return
            val saveDir = File(task.saveDirPath.ifEmpty { File(getDownloadRootDir(), taskId).absolutePath })
            if (!saveDir.exists()) saveDir.mkdirs()

            // 1. 解析真实播放地址与请求头
            var mediaUrl = task.resolvedMediaUrl
            var headers = decodeHeaders(task.headersJson)
            if (mediaUrl.isBlank()) {
                dao.updateStatus(taskId, DownloadTaskEntity.STATUS_RESOLVING)
                refreshNotificationOrStop()
                val resolved = resolveEpisodePlayableUrl(task)
                if (resolved == null || resolved.url.isBlank()) {
                    failTask(taskId, "解析视频下载地址失败或超时")
                    return
                }
                mediaUrl = resolved.url.trim()
                headers = resolved.headers
                task = task.copy(
                    resolvedMediaUrl = mediaUrl,
                    headersJson = gson.toJson(headers),
                    status = DownloadTaskEntity.STATUS_DOWNLOADING,
                    updatedAt = System.currentTimeMillis()
                )
                dao.upsert(task)
            } else {
                dao.updateStatus(taskId, DownloadTaskEntity.STATUS_DOWNLOADING)
            }

            coroutineContext.ensureActive()

            val lower = mediaUrl.lowercase(Locale.ROOT)
            if (lower.startsWith("rtmp://") || lower.startsWith("rtsp://") || lower.startsWith("udp://")) {
                failTask(taskId, "直播流协议 (${lower.substringBefore("://")}) 不支持离线缓存")
                return
            }

            // 2. 探测流类型（HLS M3U8 vs 直链大文件）；若鉴权过期返回 401/403 则自动重解析一次
            var probe = probeStreamKind(mediaUrl, headers)
            if (probe.httpCode in listOf(401, 403, 410) && task.rawEpisodeUrl.isNotBlank()) {
                val refreshed = resolveEpisodePlayableUrl(task)
                if (refreshed != null && refreshed.url.isNotBlank()) {
                    mediaUrl = refreshed.url.trim()
                    headers = refreshed.headers
                    task = task.copy(
                        resolvedMediaUrl = mediaUrl,
                        headersJson = gson.toJson(headers),
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.upsert(task)
                    probe = probeStreamKind(mediaUrl, headers)
                }
            }

            if (!probe.ok) {
                failTask(taskId, probe.errorMsg.ifEmpty { "连接视频源失败 (HTTP ${probe.httpCode})" })
                return
            }

            if (probe.isHls) {
                downloadHlsStream(
                    task = task,
                    playlistUrl = probe.finalUrl.ifEmpty { mediaUrl },
                    initialPlaylistBody = probe.playlistPreview,
                    headers = headers,
                    saveDir = saveDir
                )
            } else {
                downloadDirectStream(
                    task = task,
                    mediaUrl = mediaUrl,
                    headers = headers,
                    saveDir = saveDir
                )
            }
        } catch (_: CancellationException) {
            if (pausedByUser[taskId] == true) {
                dao.updateStatus(taskId, DownloadTaskEntity.STATUS_PAUSED)
            }
        } catch (t: Throwable) {
            if (pausedByUser[taskId] == true) {
                dao.updateStatus(taskId, DownloadTaskEntity.STATUS_PAUSED)
            } else {
                failTask(taskId, t.message?.take(120) ?: "下载异常中断")
            }
        } finally {
            runningJobs.remove(taskId)
            pausedByUser.remove(taskId)
            refreshNotificationOrStop()
            pumpQueue()
        }
    }

    private fun failTask(taskId: String, reason: String) {
        dao.updateStatus(taskId, DownloadTaskEntity.STATUS_FAILED, errorMsg = reason)
    }

    private suspend fun resolveEpisodePlayableUrl(task: DownloadTaskEntity): ResolvedPlayMedia? {
        return withTimeoutOrNull(26_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    var completed = false
                    lateinit var resolver: PlayUrlResolver
                    resolver = PlayUrlResolver(
                        hostActivityProvider = { null },
                        onStatus = { tip, isErr ->
                            if (isErr && !completed) {
                                completed = true
                                resolver.release()
                                cont.resume(null)
                            }
                        },
                        onResolved = { media ->
                            if (!completed) {
                                completed = true
                                resolver.release()
                                cont.resume(media)
                            }
                        }
                    )
                    cont.invokeOnCancellation {
                        resolver.release()
                    }
                    if (task.sourceKey.isEmpty()) {
                        resolver.resolveDirectUrl(task.rawEpisodeUrl)
                    } else {
                        val pKey = "${task.sourceKey}${task.vodId}${task.playFlag}${task.episodeIndex}"
                        resolver.resolveVodEpisode(
                            sourceKey = task.sourceKey,
                            playFlag = task.playFlag,
                            episodeUrl = task.rawEpisodeUrl,
                            progressKey = pKey,
                            subtitleCacheKey = "$pKey-subt"
                        )
                    }
                }
            }
        }
    }

    private data class StreamProbeResult(
        val ok: Boolean,
        val isHls: Boolean = false,
        val httpCode: Int = 0,
        val finalUrl: String = "",
        val playlistPreview: String? = null,
        val errorMsg: String = ""
    )

    private fun probeStreamKind(url: String, headers: Map<String, String>): StreamProbeResult {
        val lower = url.lowercase(Locale.ROOT)
        val looksLikeM3u8 = lower.contains(".m3u8") || lower.contains("do=m3u8") || lower.contains("type=m3u8")
        return try {
            val reqBuilder = buildRequest(url, headers)
            if (!looksLikeM3u8) {
                reqBuilder.header("Range", "bytes=0-1023")
            }
            downloadHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val code = resp.code()
                if (!resp.isSuccessful && code != 206) {
                    return StreamProbeResult(ok = false, httpCode = code, errorMsg = "HTTP $code")
                }
                val finalUrl = resp.request().url().toString()
                val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                if (looksLikeM3u8 || ct.contains("mpegurl") || finalUrl.lowercase(Locale.ROOT).contains(".m3u8")) {
                    val bodyStr = resp.body()?.string().orEmpty()
                    if (bodyStr.trimStart().startsWith("#EXTM3U")) {
                        return StreamProbeResult(
                            ok = true,
                            isHls = true,
                            httpCode = code,
                            finalUrl = finalUrl,
                            playlistPreview = bodyStr
                        )
                    }
                }
                val peekBytes = resp.body()?.bytes() ?: ByteArray(0)
                val headStr = String(peekBytes, 0, minOf(peekBytes.size, 64), Charsets.UTF_8).trimStart()
                if (headStr.startsWith("#EXTM3U")) {
                    // 重新完整拉取 M3U8 文本
                    val fullBody = fetchText(finalUrl, headers)
                    return StreamProbeResult(
                        ok = true,
                        isHls = true,
                        httpCode = code,
                        finalUrl = finalUrl,
                        playlistPreview = fullBody
                    )
                }
                StreamProbeResult(ok = true, isHls = false, httpCode = code, finalUrl = finalUrl)
            }
        } catch (t: Throwable) {
            StreamProbeResult(ok = false, errorMsg = t.message ?: "网络探测失败")
        }
    }

    /**
     * 直链文件下载（支持 HTTP Range 断点续传）
     */
    private suspend fun downloadDirectStream(
        task: DownloadTaskEntity,
        mediaUrl: String,
        headers: Map<String, String>,
        saveDir: File
    ) {
        val ext = guessDirectExtension(mediaUrl)
        val finalFile = File(saveDir, "video$ext")
        val partFile = File(saveDir, "video$ext.part")

        var downloaded = if (partFile.exists()) partFile.length() else 0L
        val reqBuilder = buildRequest(mediaUrl, headers)
        if (downloaded > 0L) {
            reqBuilder.header("Range", "bytes=$downloaded-")
        }

        downloadHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val code = resp.code()
            if (code == 416 && downloaded > 0L) {
                // 已下载字节已到达文件末尾
                if (finalFile.exists()) finalFile.delete()
                partFile.renameTo(finalFile)
                markCompleted(
                    task = task,
                    streamType = DownloadTaskEntity.STREAM_DIRECT,
                    downloadedBytes = finalFile.length(),
                    totalBytes = finalFile.length(),
                    totalSegments = 1,
                    localFile = finalFile
                )
                return
            }
            if (!resp.isSuccessful && code != 206) {
                throw IllegalStateException("下载直链响应错误 HTTP $code")
            }

            val appendMode = (code == 206 && downloaded > 0L)
            if (!appendMode) {
                downloaded = 0L
            }
            val body = resp.body() ?: throw IllegalStateException("响应体为空")
            val contentLen = body.contentLength()
            val total = if (contentLen > 0L) downloaded + contentLen else -1L

            var lastReportMs = System.currentTimeMillis()
            var windowBytes = 0L
            var currentSpeed = 0L

            body.byteStream().use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        windowBytes += read

                        val now = System.currentTimeMillis()
                        val elapsed = now - lastReportMs
                        if (elapsed >= 600L) {
                            currentSpeed = (windowBytes * 1000L) / elapsed
                            val permille = if (total > 0L) {
                                ((downloaded * 1000L) / total).toInt().coerceIn(0, 999)
                            } else 0
                            dao.updateProgress(
                                taskId = task.taskId,
                                status = DownloadTaskEntity.STATUS_DOWNLOADING,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                completedSegments = 0,
                                totalSegments = 1,
                                progressPermille = permille,
                                speedBytesPerSec = currentSpeed,
                                updatedAt = now
                            )
                            refreshNotificationOrStop()
                            windowBytes = 0L
                            lastReportMs = now
                        }
                    }
                    output.flush()
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                FileUtils.copyFile(partFile, finalFile)
                partFile.delete()
            }
            markCompleted(
                task = task,
                streamType = DownloadTaskEntity.STREAM_DIRECT,
                downloadedBytes = finalFile.length(),
                totalBytes = finalFile.length(),
                totalSegments = 1,
                localFile = finalFile
            )
        }
    }

    private data class HlsSegmentJob(
        val index: Int,
        val remoteUrl: String,
        val localFileName: String
    )

    /**
     * HLS M3U8 分片并发下载 + AES-128 Key / Init Segment 本地化 + 生成离线 local_index.m3u8
     */
    private suspend fun downloadHlsStream(
        task: DownloadTaskEntity,
        playlistUrl: String,
        initialPlaylistBody: String?,
        headers: Map<String, String>,
        saveDir: File
    ) {
        var currentBaseUrl = playlistUrl
        var m3u8Content = initialPlaylistBody ?: fetchText(currentBaseUrl, headers)
        if (!m3u8Content.trimStart().startsWith("#EXTM3U")) {
            throw IllegalStateException("无效的 M3U8 索引内容")
        }

        // 1. 若为 Master 多码率主索引，自动挑选最高带宽子流
        var depth = 0
        while (m3u8Content.contains("#EXT-X-STREAM-INF") && depth < 3) {
            val bestVariant = selectBestMasterVariant(currentBaseUrl, m3u8Content)
                ?: throw IllegalStateException("未找到可用的 M3U8 子码率流")
            currentBaseUrl = bestVariant
            m3u8Content = fetchText(currentBaseUrl, headers)
            depth++
        }

        // 2. 解析并重写媒体 M3U8：下载 #EXT-X-KEY / #EXT-X-MAP 至本地并收集全部分片
        val rewrittenLines = ArrayList<String>()
        val segmentJobs = ArrayList<HlsSegmentJob>()
        val keyUrlToLocal = LinkedHashMap<String, String>()
        val mapUrlToLocal = LinkedHashMap<String, String>()
        var sawEndList = false

        val lines = m3u8Content.lines()
        var i = 0
        while (i < lines.size) {
            coroutineContext.ensureActive()
            val rawLine = lines[i].trim()
            if (rawLine.isEmpty()) {
                i++
                continue
            }
            when {
                rawLine.startsWith("#EXT-X-ENDLIST") -> {
                    sawEndList = true
                    rewrittenLines.add("#EXT-X-ENDLIST")
                }
                rawLine.startsWith("#EXT-X-KEY:") -> {
                    val rewritten = localizeUriAttribute(
                        tagLine = rawLine,
                        baseUrl = currentBaseUrl,
                        headers = headers,
                        saveDir = saveDir,
                        cacheMap = keyUrlToLocal,
                        prefix = "key_",
                        suffix = ".key"
                    )
                    rewrittenLines.add(rewritten)
                }
                rawLine.startsWith("#EXT-X-MAP:") -> {
                    val rewritten = localizeUriAttribute(
                        tagLine = rawLine,
                        baseUrl = currentBaseUrl,
                        headers = headers,
                        saveDir = saveDir,
                        cacheMap = mapUrlToLocal,
                        prefix = "init_",
                        suffix = ".mp4"
                    )
                    rewrittenLines.add(rewritten)
                }
                rawLine.startsWith("#EXTINF:") -> {
                    // 查找紧随其后的分片 URI 行
                    var segIdx = i + 1
                    val interveningTags = ArrayList<String>()
                    while (segIdx < lines.size) {
                        val candidate = lines[segIdx].trim()
                        if (candidate.isEmpty()) {
                            segIdx++
                            continue
                        }
                        if (candidate.startsWith("#")) {
                            interveningTags.add(candidate)
                            segIdx++
                        } else {
                            break
                        }
                    }
                    if (segIdx < lines.size) {
                        val segUriRaw = lines[segIdx].trim()
                        val fullSegUrl = resolveRelativeUrl(currentBaseUrl, segUriRaw)
                        if (!AdBlocker.isAd(fullSegUrl)) {
                            val idxNum = segmentJobs.size
                            val segExt = if (fullSegUrl.substringBefore('?').lowercase(Locale.ROOT).endsWith(".m4s")) ".m4s" else ".ts"
                            val localSegName = String.format(Locale.US, "seg_%05d%s", idxNum, segExt)
                            rewrittenLines.add(rawLine)
                            rewrittenLines.addAll(interveningTags)
                            rewrittenLines.add(localSegName)
                            segmentJobs.add(HlsSegmentJob(idxNum, fullSegUrl, localSegName))
                        }
                        i = segIdx
                    }
                }
                rawLine.startsWith("#") -> {
                    rewrittenLines.add(rawLine)
                }
                else -> {
                    // 无 #EXTINF 前缀的裸分片行
                    val fullSegUrl = resolveRelativeUrl(currentBaseUrl, rawLine)
                    if (!AdBlocker.isAd(fullSegUrl)) {
                        val idxNum = segmentJobs.size
                        val localSegName = String.format(Locale.US, "seg_%05d.ts", idxNum)
                        rewrittenLines.add(localSegName)
                        segmentJobs.add(HlsSegmentJob(idxNum, fullSegUrl, localSegName))
                    }
                }
            }
            i++
        }

        if (segmentJobs.isEmpty()) {
            throw IllegalStateException("M3U8 中未解析到任何有效视频分片")
        }
        if (!sawEndList) {
            rewrittenLines.add("#EXT-X-ENDLIST")
        }

        // 先写入离线 M3U8 索引草稿（恢复续传和全部下完转正均可直接用）
        val localM3u8 = File(saveDir, "local_index.m3u8")
        localM3u8.writeText(rewrittenLines.joinToString("\n"), Charsets.UTF_8)

        val totalSegs = segmentJobs.size
        val completedSegs = AtomicInteger(0)
        val cumulativeBytes = AtomicLong(0L)
        val windowBytes = AtomicLong(0L)
        val lastReportMs = AtomicLong(System.currentTimeMillis())

        // 统计已存在的完整分片（分片级断点续传）
        val pendingJobs = ArrayList<HlsSegmentJob>()
        for (job in segmentJobs) {
            val f = File(saveDir, job.localFileName)
            if (f.exists() && f.length() > 0L) {
                completedSegs.incrementAndGet()
                cumulativeBytes.addAndGet(f.length())
            } else {
                pendingJobs.add(job)
            }
        }

        dao.updateProgress(
            taskId = task.taskId,
            status = DownloadTaskEntity.STATUS_DOWNLOADING,
            downloadedBytes = cumulativeBytes.get(),
            totalBytes = -1L,
            completedSegments = completedSegs.get(),
            totalSegments = totalSegs,
            progressPermille = ((completedSegs.get() * 1000) / totalSegs).coerceIn(0, 999),
            speedBytesPerSec = 0L
        )
        refreshNotificationOrStop()

        // 3. 4 路并发下载缺失分片（单分片支持 3 次瞬态重试）
        if (pendingJobs.isNotEmpty()) {
            val sem = Semaphore(HLS_SEGMENT_CONCURRENCY)
            coroutineScope {
                pendingJobs.map { segJob ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            coroutineContext.ensureActive()
                            val bytesWritten = downloadSingleSegmentWithRetry(
                                url = segJob.remoteUrl,
                                headers = headers,
                                destFile = File(saveDir, segJob.localFileName)
                            )
                            val doneNow = completedSegs.incrementAndGet()
                            val totalBytesNow = cumulativeBytes.addAndGet(bytesWritten)
                            val winNow = windowBytes.addAndGet(bytesWritten)

                            val now = System.currentTimeMillis()
                            val prev = lastReportMs.get()
                            val elapsed = now - prev
                            if (elapsed >= 600L && lastReportMs.compareAndSet(prev, now)) {
                                windowBytes.addAndGet(-winNow)
                                val speed = (winNow * 1000L) / elapsed
                                val permille = ((doneNow * 1000) / totalSegs).coerceIn(0, 999)
                                dao.updateProgress(
                                    taskId = task.taskId,
                                    status = DownloadTaskEntity.STATUS_DOWNLOADING,
                                    downloadedBytes = totalBytesNow,
                                    totalBytes = -1L,
                                    completedSegments = doneNow,
                                    totalSegments = totalSegs,
                                    progressPermille = permille,
                                    speedBytesPerSec = speed,
                                    updatedAt = now
                                )
                                refreshNotificationOrStop()
                            }
                        }
                    }
                }.awaitAll()
            }
        }

        markCompleted(
            task = task,
            streamType = DownloadTaskEntity.STREAM_HLS,
            downloadedBytes = cumulativeBytes.get(),
            totalBytes = cumulativeBytes.get(),
            totalSegments = totalSegs,
            localFile = localM3u8
        )
    }

    private suspend fun downloadSingleSegmentWithRetry(
        url: String,
        headers: Map<String, String>,
        destFile: File
    ): Long {
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        var lastErr: Throwable? = null
        for (attempt in 0 until 3) {
            coroutineContext.ensureActive()
            try {
                if (tmpFile.exists()) tmpFile.delete()
                val req = buildRequest(url, headers).build()
                downloadHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("分片响应 HTTP ${resp.code()}")
                    }
                    val body = resp.body() ?: throw IllegalStateException("分片数据为空")
                    var written = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n == -1) break
                                output.write(buf, 0, n)
                                written += n
                            }
                            output.flush()
                        }
                    }
                    if (written <= 0L) throw IllegalStateException("分片长度为 0")
                    if (destFile.exists()) destFile.delete()
                    if (!tmpFile.renameTo(destFile)) {
                        FileUtils.copyFile(tmpFile, destFile)
                        tmpFile.delete()
                    }
                    return written
                }
            } catch (ce: CancellationException) {
                tmpFile.delete()
                throw ce
            } catch (t: Throwable) {
                lastErr = t
                tmpFile.delete()
                if (attempt < 2) delay(350L * (attempt + 1))
            }
        }
        throw lastErr ?: IllegalStateException("分片下载失败")
    }

    private suspend fun localizeUriAttribute(
        tagLine: String,
        baseUrl: String,
        headers: Map<String, String>,
        saveDir: File,
        cacheMap: MutableMap<String, String>,
        prefix: String,
        suffix: String
    ): String {
        val regex = Regex("""URI="([^"]+)"""")
        val match = regex.find(tagLine) ?: return tagLine
        val rawUri = match.groupValues[1]
        if (rawUri.isBlank()) return tagLine
        val fullUrl = resolveRelativeUrl(baseUrl, rawUri)
        val localName = cacheMap.getOrPut(fullUrl) {
            val fileName = "$prefix${cacheMap.size}$suffix"
            val target = File(saveDir, fileName)
            if (!target.exists() || target.length() == 0L) {
                downloadSingleSegmentWithRetry(fullUrl, headers, target)
            }
            fileName
        }
        return tagLine.replaceRange(match.range, """URI="$localName"""")
    }

    private fun selectBestMasterVariant(baseUrl: String, masterBody: String): String? {
        val lines = masterBody.lines()
        var bestUrl: String? = null
        var bestBandwidth = -1L
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                var j = i + 1
                while (j < lines.size && (lines[j].isBlank() || lines[j].trim().startsWith("#"))) {
                    j++
                }
                if (j < lines.size) {
                    val candidateUrl = resolveRelativeUrl(baseUrl, lines[j].trim())
                    if (bw >= bestBandwidth) {
                        bestBandwidth = bw
                        bestUrl = candidateUrl
                    }
                    i = j
                }
            }
            i++
        }
        return bestUrl
    }

    private fun resolveRelativeUrl(baseUrl: String, ref: String): String {
        val trimmed = ref.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        if (trimmed.startsWith("//")) {
            val scheme = baseUrl.substringBefore("://", "https")
            return "$scheme:$trimmed"
        }
        return try {
            URI(baseUrl).resolve(trimmed).toString()
        } catch (_: Throwable) {
            val baseDir = baseUrl.substringBefore('?').substringBeforeLast('/', baseUrl)
            if (trimmed.startsWith("/")) {
                val origin = Regex("""^(https?://[^/]+)""").find(baseUrl)?.groupValues?.get(1).orEmpty()
                "$origin$trimmed"
            } else {
                "$baseDir/$trimmed"
            }
        }
    }

    private fun fetchText(url: String, headers: Map<String, String>): String {
        val req = buildRequest(url, headers).build()
        downloadHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("拉取 M3U8 失败 HTTP ${resp.code()}")
            }
            return resp.body()?.string().orEmpty()
        }
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request.Builder {
        val b = Request.Builder().url(url)
        var hasUa = false
        headers.forEach { (k, v) ->
            val cleanVal = v.trim()
            if (cleanVal.isNotEmpty()) {
                if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                b.header(k, cleanVal)
            }
        }
        if (!hasUa) {
            b.header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            )
        }
        return b
    }

    private fun guessDirectExtension(url: String): String {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            cleanPath.endsWith(".mkv") -> ".mkv"
            cleanPath.endsWith(".flv") -> ".flv"
            cleanPath.endsWith(".mov") -> ".mov"
            cleanPath.endsWith(".ts") -> ".ts"
            cleanPath.endsWith(".webm") -> ".webm"
            else -> ".mp4"
        }
    }

    private fun markCompleted(
        task: DownloadTaskEntity,
        streamType: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        totalSegments: Int,
        localFile: File
    ) {
        val latest = dao.getById(task.taskId) ?: task
        dao.upsert(
            latest.copy(
                streamType = streamType,
                status = DownloadTaskEntity.STATUS_COMPLETED,
                downloadedBytes = downloadedBytes,
                totalBytes = totalBytes,
                completedSegments = totalSegments,
                totalSegments = totalSegments,
                progressPermille = 1000,
                speedBytesPerSec = 0L,
                localPlayPath = Uri.fromFile(localFile).toString(),
                errorMsg = "",
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun decodeHeaders(json: String): Map<String, String> {
        if (json.isBlank()) return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(json, type) ?: emptyMap()
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun localFileExists(localPlayPath: String): Boolean {
        if (localPlayPath.isBlank()) return false
        return try {
            val path = if (localPlayPath.startsWith("file://")) {
                Uri.parse(localPlayPath).path.orEmpty()
            } else {
                localPlayPath
            }
            path.isNotEmpty() && File(path).exists()
        } catch (_: Throwable) {
            false
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    private fun refreshNotificationOrStop() {
        try {
            val active = dao.getAll().filter { it.isActive }
            if (active.isEmpty()) {
                mainHandler.post { DownloadForegroundService.stopIfRunning() }
                return
            }
            val downloading = active.filter {
                it.status == DownloadTaskEntity.STATUS_DOWNLOADING || it.status == DownloadTaskEntity.STATUS_RESOLVING
            }
            val totalSpeed = downloading.sumOf { it.speedBytesPerSec }
            val avgPermille = (active.sumOf { it.progressPermille } / active.size).coerceIn(0, 1000)
            val lead = downloading.firstOrNull() ?: active.first()
            val title = "正在离线缓存 (${active.size} 集) · ${formatSpeed(totalSpeed)}"
            val statusLabel = if (lead.status == DownloadTaskEntity.STATUS_RESOLVING) {
                "正在解析地址"
            } else {
                "${lead.progressPermille / 10}%"
            }
            val subtitle = "${lead.vodName} - ${lead.episodeName} ($statusLabel)"
            mainHandler.post {
                DownloadForegroundService.updateOrStart(title, subtitle, avgPermille)
            }
        } catch (_: Throwable) {
        }
    }
}
