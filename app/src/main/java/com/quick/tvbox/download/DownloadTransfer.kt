package com.quick.tvbox.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import okhttp3.Call
import okhttp3.Response
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

private const val PROBE_BYTES = 1024L
private const val MAX_PLAYLIST_BYTES = 4L * 1024 * 1024
private val contentRange = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
private val unsatisfiedRange = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE)
private val playlistUri = Regex("""URI="([^"]+)"""")

internal val DOWNLOAD_THREAD_RANGE = 1..8
internal const val DEFAULT_DOWNLOAD_THREADS = 4

/** 滑动窗口只为即将请求的分片创建协程。降并发时让已在途分片自然结束。 */
internal suspend fun <T> List<T>.downloadConcurrently(
    threads: Int,
    concurrency: DownloadConcurrency = DownloadConcurrency(threads),
    transfer: suspend (T) -> Unit
) = coroutineScope {
    val done = Channel<Throwable?>(DOWNLOAD_THREAD_RANGE.last)
    var next = 0
    var active = 0
    while (next < size || active > 0) {
        ensureActive()
        while (next < size && active < concurrency.limit) {
            val item = this@downloadConcurrently[next++]
            active++
            // 子协程自行取消时不会取消父协程，也必须归还窗口并通知调用方。
            launch(Dispatchers.IO) { transfer(item) }.invokeOnCompletion { done.trySend(it) }
        }
        done.receive()?.let { throw it }
        active--
    }
}

/** 取消时先打断阻塞的网络调用；结构化并发保证返回前读写者已退出，才能安全清理临时文件。 */
internal suspend fun <T> Call.readOnWorker(read: suspend (Response) -> T): T = supervisorScope {
    // cancel() 会让阻塞读取抛 IOException；已取消的请求不应把该异常传播给其它分片或触发重试。
    val worker = async(Dispatchers.IO) { execute().use { read(it) } }
    try {
        worker.await()
    } finally {
        if (!worker.isCompleted) this@readOnWorker.cancel()
    }
}

internal fun Response.checkTransientError() {
    if (code() == 408 || code() == 429 || code() in 500..599) throw IOException("HTTP ${code()}")
}

internal suspend fun <T> retryTransfer(concurrency: DownloadConcurrency? = null, action: suspend () -> T): T {
    var failures = 0
    while (true) {
        coroutineContext.ensureActive()
        try {
            return action()
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            concurrency?.failed()
            if (failures >= 2) throw e
            delay(400L shl failures++)
        }
    }
}

/** 即使服务器忽略 Range 并返回整部视频，也只预读前缀。206 只能辅助识别，不能复用为完整索引。 */
internal fun Response.isPlaylistProbe(): Boolean {
    if (header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true)) return true
    return peekBody(PROBE_BYTES).string().trimStart().startsWith("#EXTM3U")
}

internal fun Response.readPlaylist(): String {
    val total = validatedTransferSize() ?: error("M3U8 响应不完整 (HTTP ${code()})")
    check(total <= MAX_PLAYLIST_BYTES) { "M3U8 索引过大" }
    // 无 Content-Length 或透明解压后也必须设上限，超限直接报错，不能截断后生成离线索引。
    val snapshot = peekBody(MAX_PLAYLIST_BYTES + 1)
    val bytes = snapshot.contentLength()
    check(bytes <= MAX_PLAYLIST_BYTES) { "M3U8 索引过大" }
    check(total < 0 || bytes == total) { "M3U8 索引不完整" }
    return snapshot.string().also {
        check(it.trimStart().startsWith("#EXTM3U")) { "无效的 M3U8 索引内容" }
    }
}

internal data class ByteRange(val start: Long, val end: Long, val total: Long)

internal fun Response.checkedRange(): ByteRange? {
    if (code() != 206) return null
    val match = contentRange.matchEntire(header("Content-Range")?.trim().orEmpty()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    if (end < start || end >= total) return null
    val length = body()?.contentLength() ?: -1L
    if (length != -1L && length != end - start + 1) return null
    return ByteRange(start, end, total)
}

/** 返回这次请求结束后应有的文件总长；-1 仅表示完整 200 的长度未知，null 表示不能安全转正。 */
internal fun Response.validatedTransferSize(offset: Long = 0, knownTotal: Long = -1): Long? {
    val range = header("Content-Range")?.trim().orEmpty()
    val length = body()?.contentLength() ?: -1L
    return when (code()) {
        // 服务端忽略 Range，调用方必须清空旧内容，从头写入。
        200 -> length.takeIf { range.isEmpty() && it != 0L }
        206 -> {
            val (start, end, total) = checkedRange() ?: return null
            total.takeIf {
                start == offset && end == total - 1 &&
                    (offset == 0L || knownTotal <= 0 || total == knownTotal)
            }
        }
        416 -> {
            val total = unsatisfiedRange.matchEntire(range)?.groupValues?.get(1)?.toLongOrNull()
            total?.takeIf { offset > 0 && it == offset && (knownTotal <= 0 || it == knownTotal) }
        }
        else -> null
    }
}

/** 临时文件与目标始终同目录。重命名失败不能用半份拷贝覆盖目标，更不能把它当成完整分片复用。 */
internal fun File.publishDownload(target: File, expectedBytes: Long) {
    check(isFile && expectedBytes > 0 && length() == expectedBytes) { "下载文件长度不符" }
    check(renameTo(target) && target.isFile && target.length() == expectedBytes) {
        "保存下载文件失败，请检查存储空间"
    }
}

/** 本地索引还在不代表缓存可用；只对用户点选的那一集逐行核实分片、密钥和初始化文件。 */
internal fun File.hasPlaylistFiles(expectedSegments: Int, expectedBytes: Long = -1L): Boolean = useLines { lines ->
    var segments = 0
    var segmentBytes = 0L
    var header = false
    var end = false
    val complete = lines.all { line ->
        val name = when {
            line == "#EXTM3U" -> { header = true; return@all true }
            line == "#EXT-X-ENDLIST" -> { end = true; return@all true }
            line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-MAP:") ->
                playlistUri.find(line)?.groupValues?.get(1) ?: return@all line.contains("METHOD=NONE")
            line.isBlank() || line.startsWith('#') -> return@all true
            else -> { segments++; line }
        }
        if ('/' in name || '\\' in name) return@all false
        val file = File(parentFile, name)
        val bytes = file.length()
        if (bytes <= 0 || !file.isFile || !file.canRead()) return@all false
        if (line.startsWith("#EXT-X-KEY:") && "METHOD=AES-128" in line && bytes != 16L) return@all false
        // 下载器的 totalBytes 只累计媒体分片，不含清单、KEY 和 MAP。
        if (!line.startsWith('#')) segmentBytes += bytes
        true
    }
    complete && header && end && segments > 0 && segments == expectedSegments &&
        (expectedBytes <= 0 || segmentBytes == expectedBytes)
}
