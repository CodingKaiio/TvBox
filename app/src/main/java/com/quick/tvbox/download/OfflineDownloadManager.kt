package com.quick.tvbox.download

import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.orhanobut.hawk.Hawk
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
import com.quick.tvbox.util.HawkConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

internal fun downloadThreadCount(): Int =
    Hawk.get(HawkConfig.DOWNLOAD_THREADS, DEFAULT_DOWNLOAD_THREADS).coerceIn(DOWNLOAD_THREAD_RANGE)

/**
 * 全协议离线视频缓存下载管理器：
 * 1. 自动复用 PlayUrlResolver 完整解析管线（Spider playerContent / VIP 解析 / 无头嗅探），获取真实流地址与专属请求头；
 * 2. 直链视频按 HTTP Range 能力并发或单路下载，均支持从连续文件前缀续传；
 * 3. HLS 选流、去广告、本地化 KEY/MAP 和媒体分片，按每视频线程设置并发续传；
 * 4. 联动 Room Flow 实时更新 UI 与 DownloadForegroundService 通知栏进度。
 */
object OfflineDownloadManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val gson = Gson()

    // 队列变更、选取和登记任务均在同一个串行 IO 调度器上执行；网络传输仍使用普通 IO 池。
    private val queueDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val runningJobs = mutableMapOf<String, Job>()
    private val deleting = mutableSetOf<String>()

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
        scope.launch(queueDispatcher) {
            try {
                // 进程重启后将上次未正常收尾的运行态任务统一置为已暂停，避免假死态
                dao.resetInFlightToPaused()
            } catch (_: Throwable) {
            }
            var previous = DownloadBudget.NORMAL
            PlaybackPriority.budget.collect { budget ->
                // 首次进入播放和缓冲告急时立即撤销下载自己的请求，不碰播放器共享的连接与代理。
                if (budget == DownloadBudget.HOLD || (previous == DownloadBudget.NORMAL && budget != previous)) {
                    runningJobs.forEach { (id, job) ->
                        if (id !in deleting && dao.getById(id)?.isActive == true) {
                            job.cancel()
                            dao.updateStatus(id, DownloadTaskEntity.STATUS_QUEUED)
                        }
                    }
                }
                previous = budget
                pumpQueue()
            }
        }
    }

    fun buildTaskId(sourceKey: String, vodId: String, playFlag: String, episodeIndex: Int): String {
        return OfflineFiles.buildTaskId(sourceKey, vodId, playFlag, episodeIndex)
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

    private fun computeDirBytes(root: File): Long {
        var total = 0L
        val directories = ArrayDeque<File>()
        directories.add(root)
        while (directories.isNotEmpty()) {
            val dir = directories.removeFirst()
            val contents = runCatching { OfflineFiles.listFiles(root, dir) }.getOrNull() ?: continue
            contents.forEach { if (it.isDirectory) directories.add(it) else total += it.length() }
        }
        return total
    }

    private fun updateQueue(action: suspend () -> Unit) {
        ensureInitialized()
        scope.launch(queueDispatcher) {
            action()
            pumpQueue()
        }
    }

    /** 在后台批量入队，主线程回调实际新增或重新激活的任务数。 */
    fun enqueueEpisodes(
        sourceKey: String,
        vodInfo: VodInfo,
        playFlag: String,
        episodeIndices: List<Int>,
        onAdded: (Int) -> Unit
    ) {
        // 选集顺序可能在详情页发生反转，先固定本次点击的快照。
        val series = vodInfo.seriesMap?.get(playFlag).orEmpty().toList()
        val vodId = vodInfo.id.orEmpty()
        val vodName = vodInfo.name?.takeIf { it.isNotBlank() } ?: "未知剧集"
        val vodPic = vodInfo.pic.orEmpty()
        updateQueue {
            val sourceName = ApiConfig.get().getSource(sourceKey)?.name ?: sourceKey
            val now = System.currentTimeMillis()
            val existingTasks = dao.getByVod(sourceKey, vodId).associateBy { it.taskId }
            val root = getDownloadRootDir()
            val toUpsert = episodeIndices.distinct().sorted().mapNotNull { idx ->
                val ep = series.getOrNull(idx) ?: return@mapNotNull null
                val rawUrl = ep.url.orEmpty().ifEmpty { return@mapNotNull null }
                val taskId = buildTaskId(sourceKey, vodId, playFlag, idx)
                if (taskId in deleting) return@mapNotNull null
                val existing = existingTasks[taskId]
                if (existing != null) {
                    if (existing.isActive || (existing.isCompleted && hasLocalEpisode(existing))) {
                        return@mapNotNull null
                    }
                    existing.copy(
                        resolvedMediaUrl = if (existing.isCompleted) "" else existing.resolvedMediaUrl,
                        status = DownloadTaskEntity.STATUS_QUEUED,
                        speedBytesPerSec = 0L,
                        errorMsg = "",
                        updatedAt = now
                    )
                } else {
                    DownloadTaskEntity(
                        taskId = taskId,
                        sourceKey = sourceKey,
                        sourceName = sourceName,
                        vodId = vodId,
                        vodName = vodName,
                        vodPic = vodPic,
                        playFlag = playFlag,
                        episodeName = ep.name?.takeIf { it.isNotBlank() } ?: "第${idx + 1}集",
                        episodeIndex = idx,
                        rawEpisodeUrl = rawUrl,
                        saveDirPath = File(root, taskId).absolutePath,
                        createdAt = now,
                        updatedAt = now
                    )
                }
            }
            if (toUpsert.isNotEmpty()) dao.upsertAll(toUpsert)
            mainHandler.post { onAdded(toUpsert.size) }
        }
    }

    fun pauseTask(taskId: String) = updateQueue {
        if (dao.getById(taskId)?.isActive != true) return@updateQueue
        runningJobs[taskId]?.cancel()
        dao.updateStatus(taskId, DownloadTaskEntity.STATUS_PAUSED)
    }

    fun resumeTask(taskId: String) = updateQueue {
        if (taskId in deleting || dao.getById(taskId)?.status != DownloadTaskEntity.STATUS_PAUSED) return@updateQueue
        dao.updateStatus(taskId, DownloadTaskEntity.STATUS_QUEUED)
    }

    fun retryTask(taskId: String) = updateQueue {
        if (taskId in deleting) return@updateQueue
        val task = dao.getById(taskId) ?: return@updateQueue
        if (task.isActive || (task.isCompleted && hasLocalEpisode(task, verifySegments = true))) return@updateQueue
        // 重试时重新解析可能已过期的鉴权直链，同时保留已有分片/字节做续传。
        dao.upsert(
            task.copy(
                resolvedMediaUrl = "",
                status = DownloadTaskEntity.STATUS_QUEUED,
                speedBytesPerSec = 0L,
                errorMsg = "",
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    fun pauseAll() = updateQueue {
        runningJobs.values.forEach { it.cancel() }
        dao.resetInFlightToPaused()
    }

    fun resumeAll() = updateQueue {
        dao.getAll().filter {
            it.taskId !in deleting && (it.status == DownloadTaskEntity.STATUS_PAUSED || it.status == DownloadTaskEntity.STATUS_FAILED)
        }.forEach { t ->
            dao.updateStatus(t.taskId, DownloadTaskEntity.STATUS_QUEUED)
        }
    }

    fun deleteTask(taskId: String, onDeleted: (Boolean) -> Unit = {}) = updateQueue {
        val removed = removeEpisode(taskId, confirmed = null)
        mainHandler.post { onDeleted(removed) }
    }

    fun deleteCompletedEpisodes(snapshot: List<DownloadTaskEntity>, onDeleted: (Int) -> Unit) = updateQueue {
        val deleted = snapshot.distinctBy { it.taskId }.count { removeEpisode(it.taskId, it) }
        mainHandler.post { onDeleted(deleted) }
    }

    /** 队列单删不跨越完成状态；批量删除只操作确认时的精确快照。删除失败保留记录，可重试。 */
    private suspend fun removeEpisode(taskId: String, confirmed: DownloadTaskEntity?): Boolean {
        if (!deleting.add(taskId)) return false
        try {
            val task = dao.getById(taskId) ?: return false
            if (confirmed == null) {
                if (task.status == DownloadTaskEntity.STATUS_COMPLETED) return false
            } else if (!task.isCompleted || task != confirmed) return false
            if (task.isActive) dao.updateStatus(taskId, DownloadTaskEntity.STATUS_PAUSED)
            // 挂起期间队列仍可处理其他集，当前 ID 被保留到清理结束，避免旧 writer 在删除后重新建文件。
            runningJobs[taskId]?.cancelAndJoin()
            val cleared = withContext(Dispatchers.IO) {
                val root = getDownloadRootDir()
                val playingPath = PlaybackPriority.localUrl?.let { Uri.parse(it).path }
                if (playingPath != null && File(playingPath).parentFile == File(root, taskId)) return@withContext false
                if (root.parentFile != App.getInstance().filesDir &&
                    Environment.getExternalStorageState(root) != Environment.MEDIA_MOUNTED) return@withContext false
                OfflineFiles.deleteTaskFiles(root, task)
            }
            return cleared && dao.deleteById(taskId) == 1
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        } finally {
            deleting.remove(taskId)
        }
    }

    private fun taskDirectory(task: DownloadTaskEntity): File =
        OfflineFiles.taskDirectory(getDownloadRootDir(), task)

    private fun pumpQueue() {
        val slots = PlaybackPriority.budget.value.simultaneousTasks
        if (runningJobs.size < slots) {
            for (next in dao.getQueuedTasks()) {
                if (runningJobs.size >= slots) break
                val taskId = next.taskId
                if (taskId in runningJobs || taskId in deleting) continue
                val job = scope.launch(queueDispatcher) { executeTask(taskId) }
                runningJobs[taskId] = job
                // cancel 不代表阻塞中的读取已结束。旧任务彻底退出后，才允许同一断点再次被写入。
                job.invokeOnCompletion {
                    updateQueue { runningJobs.remove(taskId) }
                }
            }
        }
        refreshNotificationOrStop()
    }

    private suspend fun executeTask(taskId: String) {
        try {
            var task = dao.getById(taskId) ?: return
            if (task.status != DownloadTaskEntity.STATUS_QUEUED || taskId in deleting) return
            val threads = downloadThreadCount()
            val saveDir = withContext(Dispatchers.IO) {
                taskDirectory(task).also { check(it.isDirectory || it.mkdirs()) { "创建缓存目录失败" } }
            }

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
            var probe = withContext(Dispatchers.IO) { probeStreamKind(mediaUrl, headers) }
            if (probe.httpCode in listOf(401, 403, 410) && task.rawEpisodeUrl.isNotBlank()) {
                val refreshed = resolveEpisodePlayableUrl(task)
                if (refreshed != null && refreshed.url.isNotBlank()) {
                    mediaUrl = refreshed.url.trim()
                    headers = refreshed.headers
                    task = task.copy(
                        resolvedMediaUrl = mediaUrl,
                        headersJson = gson.toJson(headers),
                        status = DownloadTaskEntity.STATUS_DOWNLOADING,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.upsert(task)
                    probe = withContext(Dispatchers.IO) { probeStreamKind(mediaUrl, headers) }
                }
            }

            if (!probe.ok) {
                failTask(taskId, probe.errorMsg.ifEmpty { "连接视频源失败 (HTTP ${probe.httpCode})" })
                return
            }

            withContext(Dispatchers.IO) {
                if (probe.isHls) {
                    downloadHlsStream(task, probe.finalUrl.ifEmpty { mediaUrl }, probe.playlistPreview, headers, saveDir, threads)
                } else {
                    downloadDirectStream(task, mediaUrl, headers, saveDir, probe.rangeSource, threads)
                }
            }
        } catch (t: Throwable) {
            // 用户暂停、删除或让路已经写入状态；仅子请求独立取消而父任务仍活跃时按失败收尾。
            coroutineContext.ensureActive()
            failTask(taskId, t.message?.take(120) ?: "下载异常中断")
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
                        forDownload = true,
                        onStatus = { tip, isErr ->
                            if (isErr && !completed) {
                                completed = true
                                resolver.release()
                                cont.resumeWith(Result.failure(IllegalStateException(tip)))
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
        val rangeSource: RangeSource? = null,
        val errorMsg: String = ""
    )

    private suspend fun probeStreamKind(url: String, headers: Map<String, String>): StreamProbeResult {
        val lower = url.lowercase(Locale.ROOT)
        val looksLikeM3u8 = lower.contains(".m3u8") || lower.contains("do=m3u8") || lower.contains("type=m3u8")
        suspend fun probe(range: Boolean): StreamProbeResult? {
            val request = buildRequest(url, headers)
            if (range) request.header("Range", "bytes=0-1023").header("Accept-Encoding", "identity")
            return downloadHttpClient.newCall(request.build()).readOnWorker { resp ->
                val code = resp.code()
                if (range && code in listOf(400, 416, 501)) return@readOnWorker null
                resp.checkTransientError()
                if (code != 200 && code != 206) {
                    return@readOnWorker StreamProbeResult(ok = false, httpCode = code, errorMsg = "HTTP $code")
                }
                val finalUrl = resp.request().url().toString()
                val isHls = resp.isPlaylistProbe() ||
                    (code == 206 && (looksLikeM3u8 || finalUrl.contains(".m3u8", ignoreCase = true)))
                StreamProbeResult(
                    ok = true,
                    isHls = isHls,
                    httpCode = code,
                    finalUrl = finalUrl,
                    rangeSource = if (isHls) null else resp.rangeSource(),
                    // 206 即使声明了 mpegurl 也必须在关闭探测请求后无 Range 重取。
                    playlistPreview = if (isHls && code == 200) resp.readPlaylist() else null
                )
            }
        }
        // 仅不支持范围的源回退普通请求。两次请求均限长、可取消，鉴权失败仍由上层重新解析。
        return retryTransfer { probe(!looksLikeM3u8) ?: checkNotNull(probe(false)) }
    }

    /**
     * 直链文件下载（支持 HTTP Range 断点续传）
     */
    private suspend fun downloadDirectStream(
        task: DownloadTaskEntity,
        mediaUrl: String,
        headers: Map<String, String>,
        saveDir: File,
        source: RangeSource?,
        threads: Int
    ) {
        val ext = guessDirectExtension(mediaUrl)
        val finalFile = File(saveDir, "video$ext")
        val partFile = File(saveDir, "video$ext.part")

        val transfer = DirectDownload(
            downloadHttpClient, buildRequest(mediaUrl, headers).build(), partFile, task.totalBytes
        ) { written, total, speed -> reportProgress(task.taskId, written, total, 0, 1, speed) }
        val downloaded = transfer.transfer(source, threads)
        coroutineContext.ensureActive()
        markCompleted(
            task = task,
            streamType = DownloadTaskEntity.STREAM_DIRECT,
            downloadedBytes = downloaded,
            totalSegments = 1,
            tempFile = partFile,
            localFile = finalFile
        )
        transfer.clearVersion()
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
        saveDir: File,
        threads: Int
    ) {
        var currentBaseUrl = playlistUrl
        var m3u8Content = initialPlaylistBody ?: fetchText(currentBaseUrl, headers)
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

        val totalSegs = segmentJobs.size
        var completedSegs = 0
        var cumulativeBytes = 0L
        var windowBytes = 0L
        var lastReportMs = System.nanoTime() / 1_000_000L

        // 统计已存在的完整分片（分片级断点续传）
        val pendingJobs = ArrayList<HlsSegmentJob>()
        for (job in segmentJobs) {
            val f = File(saveDir, job.localFileName)
            if (f.isFile && f.length() > 0L) {
                completedSegs++
                cumulativeBytes += f.length()
            } else {
                pendingJobs.add(job)
            }
        }

        reportProgress(task.taskId, cumulativeBytes, -1L, completedSegs, totalSegs, 0L)

        // 3. 仅串行合并进度，不在锁内请求网络或写视频文件。
        val progressLock = Mutex()
        val concurrency = DownloadConcurrency(threads)
        pendingJobs.downloadConcurrently(threads, concurrency) { segJob ->
            val size = downloadSingleSegmentWithRetry(segJob.remoteUrl, headers, File(saveDir, segJob.localFileName), concurrency)
            progressLock.withLock {
                completedSegs++
                cumulativeBytes += size
                windowBytes += size
                val now = System.nanoTime() / 1_000_000L
                val elapsed = now - lastReportMs
                if (elapsed >= 600L) {
                    val speed = windowBytes * 1000L / elapsed
                    concurrency.sample(speed)
                    reportProgress(task.taskId, cumulativeBytes, -1L, completedSegs, totalSegs, speed)
                    windowBytes = 0L
                    lastReportMs = now
                }
            }
        }

        coroutineContext.ensureActive()
        val localM3u8 = File(saveDir, "local_index.m3u8")
        val tmpIndex = File(saveDir, "local_index.m3u8.tmp")
        val indexBytes = rewrittenLines.joinToString("\n").toByteArray(Charsets.UTF_8)
        tmpIndex.writeBytes(indexBytes)
        markCompleted(
            task = task,
            streamType = DownloadTaskEntity.STREAM_HLS,
            downloadedBytes = cumulativeBytes,
            totalSegments = totalSegs,
            tempFile = tmpIndex,
            localFile = localM3u8,
            expectedFileBytes = indexBytes.size.toLong()
        )
    }

    private suspend fun downloadSingleSegmentWithRetry(
        url: String,
        headers: Map<String, String>,
        destFile: File,
        concurrency: DownloadConcurrency? = null
    ): Long {
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        val req = buildRequest(url, headers).build()
        try {
            return retryTransfer(concurrency) {
                downloadHttpClient.newCall(req).readOnWorker { resp ->
                    resp.checkTransientError()
                    val expected = resp.validatedTransferSize() ?: error("分片响应不完整 (HTTP ${resp.code()})")
                    val body = resp.body() ?: throw IllegalStateException("分片数据为空")
                    var written = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tmpFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n == -1) break
                                PlaybackPriority.pace(n)
                                output.write(buf, 0, n)
                                written += n
                            }
                            output.flush()
                        }
                    }
                    coroutineContext.ensureActive()
                    if (written == 0L || (expected >= 0 && written != expected)) throw EOFException("分片下载不完整")
                    tmpFile.publishDownload(destFile, written)
                    written
                }
            }
        } finally {
            tmpFile.delete()
        }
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
            if (!target.isFile || target.length() == 0L) {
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

    private suspend fun fetchText(url: String, headers: Map<String, String>): String {
        val req = buildRequest(url, headers).build()
        return retryTransfer {
            downloadHttpClient.newCall(req).readOnWorker { resp ->
                resp.checkTransientError()
                resp.readPlaylist()
            }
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
        // 嗅探时抓到的范围/压缩头不能继承到完整索引、分片或新的断点请求。
        return b.removeHeader("Range").removeHeader("If-Range").removeHeader("Accept-Encoding")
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

    private suspend fun reportProgress(
        taskId: String,
        downloadedBytes: Long,
        totalBytes: Long,
        completedSegments: Int,
        totalSegments: Int,
        speed: Long
    ) = withContext(queueDispatcher) {
        coroutineContext.ensureActive()
        val fraction = if (totalBytes > 0) downloadedBytes.toDouble() / totalBytes
            else completedSegments.toDouble() / totalSegments
        dao.updateProgress(
            taskId, DownloadTaskEntity.STATUS_DOWNLOADING, downloadedBytes, totalBytes,
            completedSegments, totalSegments, (fraction * 1000).toInt().coerceIn(0, 999), speed
        )
        refreshNotificationOrStop()
    }

    private suspend fun markCompleted(
        task: DownloadTaskEntity,
        streamType: Int,
        downloadedBytes: Long,
        totalSegments: Int,
        tempFile: File,
        localFile: File,
        expectedFileBytes: Long = downloadedBytes
    ) = withContext(queueDispatcher) {
        coroutineContext.ensureActive()
        val latest = dao.getById(task.taskId) ?: return@withContext
        if (latest.status != DownloadTaskEntity.STATUS_DOWNLOADING || task.taskId in deleting) return@withContext
        tempFile.publishDownload(localFile, expectedFileBytes)
        dao.upsert(
            latest.copy(
                streamType = streamType,
                status = DownloadTaskEntity.STATUS_COMPLETED,
                downloadedBytes = downloadedBytes,
                totalBytes = downloadedBytes,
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

    /** 文件检查必须在 IO 线程执行，连播列表仅检查入口，点选的 HLS 再校验分片。 */
    fun hasLocalEpisode(task: DownloadTaskEntity, verifySegments: Boolean = false): Boolean =
        localEpisodeFile(task, verifySegments) != null

    internal fun localEpisodeFile(task: DownloadTaskEntity, verifySegments: Boolean): File? {
        if (!task.isCompleted) return null
        return try {
            val path = task.localPlayPath
            val file = if (path.startsWith("file:")) File(URI(path)) else File(path)
            if (!file.isAbsolute || !file.isFile || !file.canRead() || file.length() <= 0) return null
            if (task.streamType == DownloadTaskEntity.STREAM_HLS || file.extension.equals("m3u8", true)) {
                if (verifySegments && !file.hasPlaylistFiles(task.totalSegments, task.totalBytes)) return null
            } else if (task.totalBytes > 0 && file.length() != task.totalBytes) {
                return null
            }
            file
        } catch (_: Exception) {
            null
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
            val action = when (PlaybackPriority.budget.value) {
                DownloadBudget.HOLD -> "播放优先，等待缓冲"
                DownloadBudget.NORMAL -> "正在离线缓存"
                else -> "播放优先，限速缓存"
            }
            val title = "$action (${active.size} 集) · ${formatSpeed(totalSpeed)}"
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
