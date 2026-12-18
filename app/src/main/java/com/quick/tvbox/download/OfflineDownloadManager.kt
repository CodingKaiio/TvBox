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
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val gson = Gson()

    // 队列变更、选取和登记任务均在同一个串行 IO 调度器上执行；网络传输仍使用普通 IO 池。
    private val queueDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val runningJobs = mutableMapOf<String, Job>()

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

    private fun updateQueue(action: () -> Unit) {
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
        if (dao.getById(taskId)?.status != DownloadTaskEntity.STATUS_PAUSED) return@updateQueue
        dao.updateStatus(taskId, DownloadTaskEntity.STATUS_QUEUED)
    }

    fun retryTask(taskId: String) = updateQueue {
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
            it.status == DownloadTaskEntity.STATUS_PAUSED || it.status == DownloadTaskEntity.STATUS_FAILED
        }.forEach { t ->
            dao.updateStatus(t.taskId, DownloadTaskEntity.STATUS_QUEUED)
        }
    }

    fun deleteTask(taskId: String) = updateQueue {
        val task = dao.getById(taskId) ?: return@updateQueue
        runningJobs[taskId]?.cancel()
        dao.deleteById(taskId)
        FileUtils.recursiveDelete(taskDirectory(task))
    }

    /** 仅删除确认时已经展示且状态未变的缓存；弹窗期间新完成或重新排队的集也要保留。 */
    fun deleteCompletedSeries(snapshot: List<DownloadTaskEntity>, onDeleted: (Int) -> Unit) = updateQueue {
        val first = snapshot.firstOrNull() ?: return@updateQueue
        val confirmed = snapshot.associateBy { it.taskId }
        val deleted = dao.getByVod(first.sourceKey, first.vodId).count { current ->
            if (current.status != DownloadTaskEntity.STATUS_COMPLETED || confirmed[current.taskId] != current) {
                return@count false
            }
            val dir = taskDirectory(current)
            FileUtils.recursiveDelete(dir)
            if (dir.exists()) return@count false
            dao.deleteById(current.taskId)
            true
        }
        mainHandler.post { onDeleted(deleted) }
    }

    private fun taskDirectory(task: DownloadTaskEntity): File =
        if (task.saveDirPath.isNotEmpty()) File(task.saveDirPath) else File(getDownloadRootDir(), task.taskId)

    private fun pumpQueue() {
        if (runningJobs.size < MAX_CONCURRENT_TASKS) {
            for (next in dao.getQueuedTasks()) {
                if (runningJobs.size >= MAX_CONCURRENT_TASKS) break
                val taskId = next.taskId
                if (taskId in runningJobs) continue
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
            val saveDir = taskDirectory(task)
            check(saveDir.isDirectory || saveDir.mkdirs()) { "创建缓存目录失败" }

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
                    downloadHlsStream(task, probe.finalUrl.ifEmpty { mediaUrl }, probe.playlistPreview, headers, saveDir)
                } else {
                    downloadDirectStream(task, mediaUrl, headers, saveDir)
                }
            }
        } catch (ce: CancellationException) {
            // 暂停/删除已在队列线程写入最终状态，旧任务不得再次覆盖。
            throw ce
        } catch (t: Throwable) {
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
                if (code != 200 && code != 206) {
                    return StreamProbeResult(ok = false, httpCode = code, errorMsg = "HTTP $code")
                }
                val finalUrl = resp.request().url().toString()
                val isHls = resp.isPlaylistProbe() ||
                    (code == 206 && (looksLikeM3u8 || finalUrl.contains(".m3u8", ignoreCase = true)))
                StreamProbeResult(
                    ok = true,
                    isHls = isHls,
                    httpCode = code,
                    finalUrl = finalUrl,
                    // 206 即使声明了 mpegurl 也必须在关闭探测请求后无 Range 重取。
                    playlistPreview = if (isHls && code == 200) resp.readPlaylist() else null
                )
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

        fun request(offset: Long): Response {
            val builder = buildRequest(mediaUrl, headers).header("Accept-Encoding", "identity")
            if (offset > 0) builder.header("Range", "bytes=$offset-")
            return downloadHttpClient.newCall(builder.build()).execute()
        }

        var offset = if (partFile.isFile) partFile.length() else 0L
        var response = request(offset)
        if (offset > 0 && (response.code() == 206 || response.code() == 416) &&
            response.validatedTransferSize(offset, task.totalBytes) == null
        ) {
            // 断点与服务端范围不一致：只重试一次整文件请求，在确认响应可用前保留旧断点。
            response.close()
            coroutineContext.ensureActive()
            offset = 0L
            response = request(offset)
        }
        val downloaded = response.use { resp ->
            val total = resp.validatedTransferSize(offset, task.totalBytes)
                ?: error("直链下载响应或范围无效 (HTTP ${resp.code()})")
            coroutineContext.ensureActive()
            if (resp.code() == 416) return@use total
            check(resp.header("Content-Encoding", "identity").equals("identity", ignoreCase = true)) {
                "直链响应编码不支持断点续传"
            }
            val appendMode = resp.code() == 206 && offset > 0
            if (appendMode) check(partFile.length() == offset) { "本地断点已变化，请重试" }
            var written = if (appendMode) offset else 0L
            val body = resp.body() ?: error("响应体为空")
            var lastReportMs = System.currentTimeMillis()
            var windowBytes = 0L
            body.byteStream().use { input ->
                FileOutputStream(partFile, appendMode).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        check(total < 0 || read <= total - written) { "直链数据超出声明范围" }
                        output.write(buffer, 0, read)
                        written += read
                        windowBytes += read
                        val now = System.currentTimeMillis()
                        val elapsed = now - lastReportMs
                        if (elapsed >= 600L) {
                            reportProgress(task.taskId, written, total, 0, 1, windowBytes * 1000L / elapsed)
                            windowBytes = 0L
                            lastReportMs = now
                        }
                    }
                }
            }
            check(total < 0 || written == total) { "直链文件下载不完整" }
            written
        }
        markCompleted(
            task = task,
            streamType = DownloadTaskEntity.STREAM_DIRECT,
            downloadedBytes = downloaded,
            totalSegments = 1,
            tempFile = partFile,
            localFile = finalFile
        )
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
        val completedSegs = AtomicInteger(0)
        val cumulativeBytes = AtomicLong(0L)
        val windowBytes = AtomicLong(0L)
        val lastReportMs = AtomicLong(System.currentTimeMillis())

        // 统计已存在的完整分片（分片级断点续传）
        val pendingJobs = ArrayList<HlsSegmentJob>()
        for (job in segmentJobs) {
            val f = File(saveDir, job.localFileName)
            if (f.isFile && f.length() > 0L) {
                completedSegs.incrementAndGet()
                cumulativeBytes.addAndGet(f.length())
            } else {
                pendingJobs.add(job)
            }
        }

        reportProgress(task.taskId, cumulativeBytes.get(), -1L, completedSegs.get(), totalSegs, 0L)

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
                                reportProgress(task.taskId, totalBytesNow, -1L, doneNow, totalSegs, speed)
                            }
                        }
                    }
                }.awaitAll()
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
            downloadedBytes = cumulativeBytes.get(),
            totalSegments = totalSegs,
            tempFile = tmpIndex,
            localFile = localM3u8,
            expectedFileBytes = indexBytes.size.toLong()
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
                                output.write(buf, 0, n)
                                written += n
                            }
                            output.flush()
                        }
                    }
                    coroutineContext.ensureActive()
                    tmpFile.publishDownload(destFile, if (expected >= 0) expected else written)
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

    private fun fetchText(url: String, headers: Map<String, String>): String {
        val req = buildRequest(url, headers).build()
        downloadHttpClient.newCall(req).execute().use { resp ->
            return resp.readPlaylist()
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
        val latest = dao.getById(task.taskId) ?: return@withContext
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
