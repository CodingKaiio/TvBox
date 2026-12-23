package com.quick.tvbox.api

import android.net.Uri
import android.os.Environment
import com.google.gson.JsonParseException
import com.hjq.permissions.XXPermissions
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.LiveChannelGroup
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.MD5
import com.quick.tvbox.util.OkGoHelper
import com.quick.tvbox.util.live.TxtSubscribe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** 每次切换独立读取、解析、初始化；只把完整的候选配置交给主线程。 */
class SubscriptionLoader {
    class Failure(message: String) : IOException(message)

    private val app = App.getInstance()
    @Volatile private var call: Call? = null
    var warning: String? = null
        private set

    fun cancel() = call?.cancel()

    private fun <T> request(url: String, read: (InputStream) -> T): T {
        val request = Request.Builder().url(url).header("User-Agent", "okhttp/3.15")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8").build()
        val current = OkGoHelper.getDefaultClient().newCall(request)
        current.timeout().timeout(25, TimeUnit.SECONDS)
        call = current
        return current.execute().use { response ->
            if (!response.isSuccessful) throw Failure("请求失败（HTTP ${response.code()}）")
            read(response.body()?.byteStream() ?: throw Failure("服务器未返回内容"))
        }
    }

    private fun readText(paths: ClanAddress): String {
        fun read(stream: InputStream): String {
            // 系统选择器也能选到视频等大文件，不能直接 readBytes()。
            val reader = stream.bufferedReader()
            val text = StringBuilder()
            val buffer = CharArray(8192)
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                if (text.length + n > 8 * 1024 * 1024) throw Failure("文件过大，请选择订阅配置或频道列表")
                text.append(buffer, 0, n)
            }
            return text.toString().removePrefix("\uFEFF").trim().ifEmpty { throw Failure("订阅内容为空") }
        }
        // 本机配置直接读，不把没有权限、文件不存在都报成代理 HTTP 500。
        // JAR、JS 和分类等仍使用实际端口的 /file/ URL，保持爬虫接口兼容。
        if (paths.localFile) {
            val file = paths.fileUnder(Environment.getExternalStorageDirectory())
            if (!file.canRead() && !XXPermissions.isGranted(app, DefaultConfig.StoragePermissionGroup())) {
                throw Failure("读取本机 clan 文件需要存储权限，请授权后重试")
            }
            if (!file.isFile) throw Failure("未找到本地文件，请检查 clan 路径和文件名")
            if (!file.canRead()) throw Failure("本地文件不可读，请检查目录权限")
            return file.inputStream().use(::read)
        }
        val url = paths.url
        if (!url.startsWith("content://")) return request(url, ::read)
        val uri = Uri.parse(url)
        val resolver = app.contentResolver
        if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
            throw Failure("文件授权已失效，请重新选择本地文件")
        }
        return resolver.openInputStream(uri)?.use(::read) ?: throw Failure("无法打开本地文件")
    }

    suspend fun load(address: String, startup: Boolean, onJar: () -> Unit): ApiConfig {
        val key = address.substringAfter(";pk;", "").ifEmpty { null }
        val cache = File(app.filesDir, MD5.encode(address))
        var pendingCache: String? = null
        val config = withContext(Dispatchers.IO) {
            val paths = ClanAddress(address, ControlManager.get().getAddress(true))
            val local = paths.localFile || paths.url.startsWith("content://")
            val json = try {
                ApiConfig.FindResult(readText(paths), key) ?: throw Failure("无法解密订阅，请检查密钥")
            } catch (e: IOException) {
                if (!startup || local || !cache.isFile) throw e
                warning = "网络不可用，使用上次缓存的订阅"
                cache.readText()
            }
            val candidate = try {
                ApiConfig.loadConfig(address, json, paths)
            } catch (e: Failure) {
                throw e
            } catch (e: Exception) {
                throw Failure("未找到有效站点，请检查点播配置文件")
            }
            ensureActive()
            if (!local && warning == null) pendingCache = json
            candidate
        }
        if (config.spider.isNotBlank()) {
            onJar()
            try {
                withContext(Dispatchers.IO) { loadJar(config) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                // 首次启动允许混合订阅继续使用非主 JAR 站点；手动切换不替换可用配置。
                val independent = config.sourceBeanList.any {
                    it.hide == 0 && (it.type != 3 || it.jar.isNotBlank() || it.api.endsWith(".js") || it.api.contains(".js?"))
                }
                if (!startup || !independent) throw Failure("站点引擎加载失败，请检查订阅中的 JAR 地址")
                warning = "主引擎加载失败，部分站点不可用"
            }
        }
        pendingCache?.let { text ->
            withContext(Dispatchers.IO) {
                runCatching {
                    val temp = File.createTempFile("subscription-", ".json", app.filesDir)
                    try {
                        temp.writeText(text)
                        ensureActive()
                        temp.renameTo(cache)
                    } finally {
                        temp.delete()
                    }
                }
            }
        }
        return config
    }

    private suspend fun loadJar(config: ApiConfig) {
        val spider = config.spider.trim()
        val jar = spider.substringBefore(";md5;")
        val hash = spider.substringAfter(";md5;", "").trim()
        val cache = File(app.filesDir, "csp.jar")
        if (hash.isNotEmpty() && cache.isFile && MD5.getFileMd5(cache).equals(hash, true) && config.loadJar(cache)) return
        val temp = File.createTempFile("spider-", ".jar", app.filesDir)
        try {
            request(jar.removePrefix("img+")) { stream ->
                if (jar.startsWith("img+")) temp.writeBytes(ApiConfig.getImgJar(stream.bufferedReader().readText()))
                else temp.outputStream().use { stream.copyTo(it) }
            }
            currentCoroutineContext().ensureActive()
            if (hash.isNotEmpty() && !MD5.getFileMd5(temp).equals(hash, true)) throw Failure("站点引擎校验失败")
            if (temp.length() == 0L || !config.loadJar(temp)) throw Failure("无法初始化站点引擎")
            currentCoroutineContext().ensureActive()
            if (!temp.renameTo(cache)) throw Failure("无法保存站点引擎")
        } finally {
            temp.delete()
        }
    }

    suspend fun loadBuiltInLive(): List<LiveChannelGroup> = withContext(Dispatchers.IO) {
        parseLive(app.assets.open("live.json").bufferedReader().use { it.readText() }, null)
    }

    suspend fun loadLive(address: String): List<LiveChannelGroup> = withContext(Dispatchers.IO) {
        val paths = ClanAddress(address, ControlManager.get().getAddress(true))
        parseLive(paths.replaceEmbedded(readText(paths)), paths.url.takeIf { it.startsWith("http") })
    }

    private fun parseLive(text: String, baseUrl: String?): List<LiveChannelGroup> {
        val groups = linkedMapOf<String, LinkedHashMap<String, ArrayList<String>>>()
        try {
            TxtSubscribe.parse(groups, text, baseUrl)
        } catch (_: JsonParseException) {
            throw Failure("直播 JSON 格式错误，请检查 lives 频道列表")
        }
        if (groups.isEmpty() && TxtSubscribe.isMediaPlaylist(text)) {
            throw Failure("这是单个视频的播放清单，请改选包含频道名称和地址的 TXT、M3U 或 JSON 列表")
        }
        return ApiConfig.parseLives(TxtSubscribe.live2JsonArray(groups)).filter { !it.liveChannels.isNullOrEmpty() }
            .ifEmpty { throw Failure("没有可用频道，请检查 TXT、M3U 或 JSON 直播列表") }
    }

    companion object {
        fun localAddress(file: File): String {
            val root = Environment.getExternalStorageDirectory().canonicalFile.path + "/"
            val path = file.canonicalPath
            if (!path.startsWith(root)) throw Failure("请选择主存储目录内的文件，或使用系统文件选择器")
            return "clan://localhost/" + Uri.encode(path.removePrefix(root), "/")
        }
    }
}
