package com.quick.tvbox.download

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

internal data class RangeSource(val total: Long, val validator: String?)

private fun Response.identityEncoding() = header("Content-Encoding", "identity").equals("identity", true)
private fun Response.validator() = header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
    ?: header("Last-Modified")?.takeIf { it.isNotBlank() }

private fun Response.matchesValidator(value: String?): Boolean {
    if (value == null) return true
    val name = if (value.startsWith('"')) "ETag" else "Last-Modified"
    // 服务器可以在 If-Range 命中的 206 中省略元数据，但显式返回的版本不能冲突。
    return header(name, value) == value
}

/** 仅信任实际响应了 bytes=0-1023 的服务端，不以 Accept-Ranges 声明为准。 */
internal fun Response.rangeSource(): RangeSource? {
    val range = checkedRange() ?: return null
    if (!identityEncoding() || range.start != 0L || range.end != minOf(1023L, range.total - 1)) return null
    return RangeSource(range.total, validator())
}

private class RangeRejected : Exception()

/** 始终只有一个写入者。分片可以乱序返回，但 .part 永远是连续前缀，可直接被旧单路逻辑续传。 */
internal class DirectDownload(
    private val client: Call.Factory,
    request: Request,
    private val part: File,
    private val knownTotal: Long,
    private val progress: suspend (written: Long, total: Long, speed: Long) -> Unit
) {
    private val base = request.newBuilder().removeHeader("Range").removeHeader("If-Range")
        .header("Accept-Encoding", "identity").build()
    private val versionFile = File(part.parentFile, "${part.name}.validator")
    private var lastReport = 0L
    private var lastBytes = 0L

    private fun rememberVersion(value: String?) {
        if (value != null) versionFile.writeText(value) else versionFile.delete()
    }

    fun clearVersion() { versionFile.delete() }

    private suspend fun report(written: Long, total: Long, initial: Boolean = false) {
        val now = System.nanoTime() / 1_000_000L
        val elapsed = now - lastReport
        if (!initial && elapsed < 600L) return
        val speed = if (initial) 0 else (written - lastBytes) * 1000L / elapsed
        lastReport = now
        lastBytes = written
        progress(written, total, speed)
    }

    suspend fun transfer(source: RangeSource?, threads: Int): Long {
        val offset = if (part.isFile) part.length() else 0L
        // 旧版 .part 没有版本文件，仍按范围与总长续传；已知版本变化时不能拼接等长的新资源。
        val previous = if (offset > 0 && versionFile.isFile) versionFile.readText() else null
        if (source == null) return single(offset, validator = previous)
        if (offset > source.total || (offset > 0 && knownTotal > 0 && knownTotal != source.total) ||
            (previous != null && previous != source.validator)) {
            return single(0L)
        }
        val workers = threads.coerceIn(DOWNLOAD_THREAD_RANGE)
        if (workers == 1 || source.total - offset <= 256 * 1024L) return single(offset, source)
        return try {
            parallel(source, offset, workers)
        } catch (_: RangeRejected) {
            // Range 被忽略、内容已变化或分片不可信。等待所有 worker 退出再从头请求完整文件。
            coroutineContext.ensureActive()
            single(0L)
        }
    }

    private suspend fun parallel(source: RangeSource, offset: Long, workers: Int): Long = coroutineScope {
        // 滑动窗口最多保留每路 1 MiB，写完立刻复用，无需预分配整个视频或额外空间合并。
        val blockSize = ((source.total - offset - 1) / workers + 1).coerceIn(256 * 1024L, 1024 * 1024L).toInt()
        val pending = ArrayDeque<Deferred<ByteArray>>()
        var next = offset
        fun schedule(buffer: ByteArray) {
            val start = next
            val size = minOf(source.total - start, buffer.size.toLong()).toInt()
            next += size
            pending.addLast(async(Dispatchers.IO) {
                loadBlock(source, start, size, buffer)
                buffer
            })
        }

        report(offset, source.total, initial = true)
        check(part.length() == offset) { "本地断点已变化，请重试" }
        var written = offset
        FileOutputStream(part, true).use { output ->
            rememberVersion(source.validator)
            repeat(workers) { if (next < source.total) schedule(ByteArray(blockSize)) }
            while (pending.isNotEmpty()) {
                val block = pending.removeFirst().await()
                ensureActive()
                val size = minOf(source.total - written, block.size.toLong()).toInt()
                output.write(block, 0, size)
                written += size
                if (next < source.total) schedule(block)
                report(written, source.total)
            }
        }
        check(written == source.total) { "直链文件下载不完整" }
        written
    }

    private suspend fun loadBlock(source: RangeSource, start: Long, size: Int, buffer: ByteArray) {
        val expected = ByteRange(start, start + size - 1, source.total)
        val request = base.newBuilder().header("Range", "bytes=$start-${expected.end}").apply {
            source.validator?.let { header("If-Range", it) }
        }.build()
        for (attempt in 0..2) {
            coroutineContext.ensureActive()
            try {
                client.newCall(request).readOnWorker { response ->
                    if (response.code() in 500..599) throw IOException("HTTP ${response.code()}")
                    if (!response.identityEncoding() || response.checkedRange() != expected ||
                        !response.matchesValidator(source.validator)) throw RangeRejected()
                    val input = response.body()?.byteStream() ?: throw RangeRejected()
                    var read = 0
                    while (read < size) {
                        val count = input.read(buffer, read, size - read)
                        if (count < 0) throw EOFException("分片提前结束")
                        read += count
                    }
                    if (input.read() != -1) throw RangeRejected()
                }
                return
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                if (attempt == 2) throw RangeRejected()
                delay(300L * (attempt + 1))
            }
        }
    }

    private suspend fun single(offset: Long, source: RangeSource? = null, validator: String? = source?.validator): Long {
        val request = if (offset == 0L) base else base.newBuilder().header("Range", "bytes=$offset-").apply {
            validator?.let { header("If-Range", it) }
        }.build()
        client.newCall(request).execute().use { response ->
            val total = response.validatedTransferSize(offset, source?.total ?: knownTotal)
            if (offset > 0 && response.code() in listOf(206, 400, 416, 501) &&
                (total == null || !response.matchesValidator(validator))) {
                response.close()
                coroutineContext.ensureActive()
                return single(0L)
            }
            checkNotNull(total) { "直链下载响应或范围无效 (HTTP ${response.code()})" }
            coroutineContext.ensureActive()
            if (response.code() == 416) return total
            check(response.identityEncoding()) { "直链响应编码不支持断点续传" }
            val append = response.code() == 206 && offset > 0
            if (append) check(part.length() == offset) { "本地断点已变化，请重试" }
            var written = if (append) offset else 0L
            val input = response.body()?.byteStream() ?: error("响应体为空")
            FileOutputStream(part, append).use { output ->
                rememberVersion(response.validator() ?: if (append) validator else null)
                report(written, total, initial = true)
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    check(total < 0 || read <= total - written) { "直链数据超出声明范围" }
                    output.write(buffer, 0, read)
                    written += read
                    report(written, total)
                }
            }
            check(written > 0 && (total < 0 || written == total)) { "直链文件下载不完整" }
            return written
        }
    }
}
