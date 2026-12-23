package com.quick.tvbox.player.engine

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import com.lzy.okgo.OkGo
import com.lzy.okgo.model.HttpHeaders
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.ParseBean
import com.quick.tvbox.bean.SourceBean
import com.quick.tvbox.player.thirdparty.Kodi
import com.quick.tvbox.player.thirdparty.MXPlayer
import com.quick.tvbox.player.thirdparty.ReexPlayer
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.server.RemoteServer
import com.quick.tvbox.util.AdBlocker
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.FileUtils
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.LOG
import com.quick.tvbox.util.M3U8
import com.quick.tvbox.util.VideoParseRuler
import com.quick.tvbox.util.XWalkUtils
import com.quick.tvbox.util.live.CctvSchedule
import com.quick.tvbox.util.thunder.Jianpian
import com.quick.tvbox.util.thunder.Thunder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.lang3.BooleanUtils
import org.json.JSONObject
import org.xwalk.core.XWalkJavascriptResult
import org.xwalk.core.XWalkResourceClient
import org.xwalk.core.XWalkUIClient
import org.xwalk.core.XWalkView
import org.xwalk.core.XWalkWebResourceRequest
import org.xwalk.core.XWalkWebResourceResponse
import java.net.URLEncoder
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ResolvedPlayMedia(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitleUrl: String = "",
    val subtitleCacheKey: String = "",
    val danmakuUrl: String = "",
    val segmentedUrls: List<String> = emptyList(),
    val showParseSelector: Boolean = false,
    val currentParse: ParseBean? = null,
    val progressKey: String = ""
)

/**
 * 统一播放地址解析与嗅探管线（彻底消除原 PlayActivity 与 PlayFragment 2100+ 行重复代码）：
 * 完整支持：
 * 1. 直链 / 本地文件 / WebDAV / Alist / 投屏推送 URL；
 * 2. 迅雷 SDK (magnet: / thunder: / ed2k: / ftp: / .torrent) 与 Jianpian P2P (tvbox-xg:)；
 * 3. CatVod Java Spider / QuickJS Spider / CMS XML&JSON / HTTP Type-4 playerContent 获取；
 * 4. 四类 ParseBean 解析（Type 0 无头 WebView/XWalk 嗅探 + click 脚本注入 + 备用直链队列重试、Type 1 JSON 接口、Type 2 jsonExt、Type 3 jsonExtMix）；
 * 5. M3U8 本地切片去广告重写与 Base64 DASH MPD 本地代理；
 * 6. 外部播放器（MXPlayer / Reex / Kodi / 系统 Chooser）调起。
 */
class PlayUrlResolver(
    private val hostActivityProvider: () -> Activity?,
    private val forDownload: Boolean = false,
    private val onStatus: (tip: String, isError: Boolean) -> Unit,
    private val onResolved: (ResolvedPlayMedia) -> Unit
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null
    // 取消协程并不能取消 Thunder、XWalk 或 WebView 的异步回调；每次解析独立标识。
    @Volatile private var requestToken = Any()
    private var currentProgressKey: String = ""

    private var sysWebView: WebView? = null
    private var xwalkWebView: XWalkView? = null
    private var livePage = false
    private var onRestricted: (() -> Unit)? = null

    private var currentSourceBean: SourceBean? = null
    private var currentParseFlag: String = ""
    private var currentWebUrl: String = ""
    private var currentWebUserAgent: String? = null
    private var currentWebHeaders: Map<String, String>? = null
    private var currentSubtitleUrl: String = ""
    private var currentSubtitleCacheKey: String = ""
    private var currentDanmakuUrl: String = ""
    private var currentShowParseSelector: Boolean = false
    private var activeParseBean: ParseBean? = null

    private val loadedAdCache = ConcurrentHashMap<String, Boolean>()
    private val foundVideoQueue = LinkedList<String>()
    private val foundVideoHeaders = HashMap<String, Map<String, String>>()
    private val foundCount = AtomicInteger(0)
    private var segmentedUrls: List<String> = emptyList()

    private val sniffTimeoutRunnable = Runnable {
        val live = livePage
        cancelPending()
        onStatus(if (live) "未获取到直播流，请在菜单重试或切换线路" else "视频嗅探超时，请尝试切换解析接口或线路", true)
    }

    /** 每次选台重新加载频道页，不保存时效地址，也不走点播净化或本地代理。 */
    fun resolveLivePage(page: String, restricted: () -> Unit) {
        cancelPending()
        livePage = true
        onRestricted = restricted
        currentWebUrl = page
        currentWebHeaders = null
        currentWebUserAgent = null
        currentSourceBean = null
        onStatus("正在获取直播流…", false)
        try {
            startWebViewSniff(page)
        } catch (_: RuntimeException) {
            cancelPending()
            onStatus("无法启动系统 WebView，请检查系统组件", true)
        }
    }

    /**
     * 直接解析播放直链（用于推送页、网盘页、直播源等无 Spider 场景）
     */
    fun resolveDirectUrl(
        rawUrl: String,
        headers: Map<String, String>? = null,
        subtitleUrl: String = "",
        progressKey: String = ""
    ) {
        cancelPending(stopP2P = true)
        currentProgressKey = progressKey
        currentWebUrl = ""
        currentSourceBean = null
        segmentedUrls = emptyList()
        currentSubtitleUrl = subtitleUrl
        currentSubtitleCacheKey = ""
        currentDanmakuUrl = ""
        currentShowParseSelector = false
        activeParseBean = null

        val url = rawUrl.trim()
        if (url.isEmpty()) {
            onStatus("播放地址为空", true)
            return
        }
        if (rejectOfflineP2P(url)) return
        if (url.startsWith("tvbox-xg:") && url.length > 9) {
            val p2pUrl = Jianpian.JPUrlDec(url.substring(9))
            purifyAndEmit(p2pUrl, emptyMap())
            return
        }
        if (tryThunderPlay(url)) {
            return
        }
        purifyAndEmit(url, headers ?: emptyMap())
    }

    /**
     * 解析点播剧集选集地址
     */
    fun resolveVodEpisode(
        sourceKey: String,
        playFlag: String,
        episodeUrl: String,
        progressKey: String,
        subtitleCacheKey: String
    ) {
        cancelPending(stopP2P = true)
        currentProgressKey = progressKey
        currentWebUrl = ""
        currentSourceBean = ApiConfig.get().getSource(sourceKey)
        currentParseFlag = playFlag
        currentSubtitleUrl = ""
        currentSubtitleCacheKey = subtitleCacheKey
        currentDanmakuUrl = ""
        currentShowParseSelector = false
        activeParseBean = null
        segmentedUrls = emptyList()

        onStatus("正在获取播放信息...", false)

        if (rejectOfflineP2P(episodeUrl)) return
        if (episodeUrl.startsWith("tvbox-xg:") && episodeUrl.length > 9) {
            val decUrl = Jianpian.JPUrlDec(episodeUrl.substring(9))
            purifyAndEmit(decUrl, emptyMap())
            return
        }
        if (tryThunderPlay(episodeUrl)) {
            return
        }

        val source = currentSourceBean
        if (source == null) {
            // 无关联站点（如外部直链推送）直接按直链播放
            purifyAndEmit(episodeUrl, emptyMap())
            return
        }

        val token = requestToken
        activeJob = scope.launch {
            val info = withContext(Dispatchers.IO) {
                withTimeoutOrNull(18_000L) {
                    fetchPlayerContentJson(source, playFlag, episodeUrl, progressKey, subtitleCacheKey, token)
                }
            }
            if (info == null) {
                onStatus("获取播放信息超时或失败", true)
                return@launch
            }
            handlePlayerContentJson(source, info)
        }
    }

    /**
     * 用户在 OSD 中手动切换解析接口 (ParseBean)
     */
    fun switchParseBean(parseBean: ParseBean) {
        if (currentWebUrl.isEmpty()) return
        cancelPending(stopP2P = false)
        currentShowParseSelector = true
        activeParseBean = parseBean
        executeParseBean(parseBean)
    }

    /**
     * 播放器报错时尝试消费嗅探阶段捕获的备用直链
     */
    fun tryNextQueuedVideo(beforeRetry: () -> Unit): Boolean {
        val nextUrl = foundVideoQueue.poll() ?: return false
        val hdrs = foundVideoHeaders[nextUrl] ?: emptyMap()
        beforeRetry()
        purifyAndEmit(nextUrl, hdrs)
        return true
    }

    private fun rejectOfflineP2P(url: String): Boolean {
        if (!forDownload || (!url.startsWith("tvbox-xg:") && !Thunder.isSupportUrl(url))) return false
        onStatus("该线路仅支持在线播放，请换一条线路缓存", true)
        return true
    }

    private fun tryThunderPlay(url: String): Boolean {
        if (forDownload) return false
        val token = requestToken
        return Thunder.play(url, object : Thunder.ThunderCallback {
            private var finished = false

            override fun status(code: Int, info: String?) {
                mainHandler.post {
                    if (token !== requestToken || finished) return@post
                    if (code < 0) finished = true
                    onStatus(info ?: "正在解析磁力资源...", code < 0)
                }
            }

            override fun list(urlMap: MutableMap<Int, String>?) {}

            override fun play(realUrl: String?) {
                if (!realUrl.isNullOrEmpty()) {
                    mainHandler.post {
                        if (token !== requestToken || finished) return@post
                        finished = true
                        purifyAndEmit(realUrl, emptyMap())
                    }
                }
            }
        })
    }

    private fun fetchPlayerContentJson(
        sourceBean: SourceBean,
        playFlag: String,
        url: String,
        progressKey: String,
        subtitleKey: String,
        requestTag: Any
    ): JSONObject? {
        return try {
            val type = sourceBean.type
            val result: JSONObject? = when (type) {
                3 -> {
                    val sp = ApiConfig.get().getCSP(sourceBean)
                    val json = sp.playerContent(playFlag, url, ApiConfig.get().vipParseFlags)
                    JSONObject(json)
                }
                0, 1 -> {
                    JSONObject().apply {
                        val playUrl = sourceBean.playerUrl?.trim().orEmpty()
                        val directVideo = DefaultConfig.isVideoFormat(url) && playUrl.isEmpty()
                        put("parse", BooleanUtils.toInteger(!directVideo))
                        if (playUrl.isNotEmpty()) put("playUrl", playUrl)
                        put("url", url)
                    }
                }
                4 -> {
                    val resp = OkGo.get<String>(sourceBean.api)
                        .params("play", url)
                        .params("flag", playFlag)
                        .tag(requestTag)
                        .execute()
                    val body = resp.body()?.string().orEmpty()
                    JSONObject(body)
                }
                else -> null
            }
            result?.apply {
                put("key", url)
                put("proKey", progressKey)
                put("subtKey", subtitleKey)
                if (!has("flag")) put("flag", playFlag)
            }
        } catch (t: Throwable) {
            LOG.e(t)
            null
        }
    }

    private fun handlePlayerContentJson(sourceBean: SourceBean, info: JSONObject) {
        try {
            val parse = info.optString("parse", "1") == "1" || info.optInt("parse", 0) == 1
            val jx = info.optString("jx", "0") == "1" || info.optInt("jx", 0) == 1
            var subt = info.optString("subt", "")
            if (subt.isEmpty() && info.has("subs")) {
                try {
                    val subObj = info.getJSONArray("subs").optJSONObject(0)
                    if (subObj != null) {
                        var subUrl = subObj.optString("url", "")
                        if (subUrl.isNotEmpty() && !FileUtils.hasExtension(subUrl)) {
                            val format = subObj.optString("format", "")
                            val name = subObj.optString("name", "字幕")
                            val ext = when (format) {
                                "text/x-ssa" -> ".ass"
                                "text/vtt" -> ".vtt"
                                "text/lrc" -> ".lrc"
                                else -> ".srt"
                            }
                            val fileName = if (name.lowercase().endsWith(ext)) name else "$name$ext"
                            subUrl += "#" + URLEncoder.encode(fileName, "UTF-8")
                        }
                        subt = subUrl
                    }
                } catch (_: Throwable) {
                }
            }
            currentSubtitleUrl = subt
            currentDanmakuUrl = info.optString("danmaku", "")

            val msg = info.optString("msg", "")
            if (msg.isNotEmpty()) {
                Toast.makeText(App.getInstance(), msg, Toast.LENGTH_SHORT).show()
            }

            val flag = info.optString("flag", currentParseFlag)
            val playUrl = info.optString("playUrl", sourceBean.playerUrl?.trim().orEmpty())
            val rawUrl = info.optString("url", "")
            if (rawUrl.isEmpty()) {
                onStatus("未获取到有效播放地址", true)
                return
            }

            val headers = LinkedHashMap<String, String>()
            currentWebUserAgent = null
            currentWebHeaders = null
            if (info.has("header")) {
                try {
                    val headerRaw = info.get("header")
                    val hds = if (headerRaw is JSONObject) headerRaw else JSONObject(headerRaw.toString())
                    val keys = hds.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = hds.optString(k, "")
                        headers[k] = v
                        if (k.equals("user-agent", ignoreCase = true)) {
                            currentWebUserAgent = v.trim()
                        } else if (k.equals("cookie", ignoreCase = true)) {
                            v.split(";").forEach { c ->
                                CookieManager.getInstance().setCookie(rawUrl, c.trim())
                            }
                        }
                    }
                    if (headers.isNotEmpty()) currentWebHeaders = headers
                } catch (_: Throwable) {
                }
            }

            if (rejectOfflineP2P(rawUrl)) return
            if (rawUrl.startsWith("tvbox-xg:") && rawUrl.length > 9) {
                purifyAndEmit(Jianpian.JPUrlDec(rawUrl.substring(9)), headers)
                return
            }
            if (tryThunderPlay(rawUrl)) {
                return
            }

            if (parse || jx) {
                currentParseFlag = flag
                currentWebUrl = rawUrl
                val useJxList = (playUrl.isEmpty() && ApiConfig.get().vipParseFlags.contains(flag)) || jx
                currentShowParseSelector = useJxList
                var targetParse: ParseBean? = null
                if (useJxList) {
                    targetParse = ApiConfig.get().defaultParse
                } else {
                    if (playUrl.startsWith("json:")) {
                        targetParse = ParseBean().apply {
                            type = 1
                            url = playUrl.substring(5)
                        }
                    } else if (playUrl.startsWith("parse:")) {
                        val redirectName = playUrl.substring(6)
                        targetParse = ApiConfig.get().parseBeanList.firstOrNull { it.name == redirectName }
                    }
                    if (targetParse == null) {
                        targetParse = ParseBean().apply {
                            type = 0
                            url = playUrl
                        }
                    }
                }
                if (targetParse == null) {
                    targetParse = ParseBean().apply {
                        type = 0
                        url = ""
                    }
                }
                activeParseBean = targetParse
                executeParseBean(targetParse)
            } else {
                currentShowParseSelector = false
                purifyAndEmit(playUrl + rawUrl, headers)
            }
        } catch (t: Throwable) {
            LOG.e(t)
            onStatus("解析播放信息异常", true)
        }
    }

    private fun executeParseBean(pb: ParseBean) {
        resetSniffQueue()
        val token = requestToken
        val webUrl = currentWebUrl
        val parseFlag = currentParseFlag
        when (pb.type) {
            0 -> {
                onStatus("正在嗅探播放地址...", false)
                if (!pb.ext.isNullOrEmpty()) {
                    try {
                        val jsonObj = JSONObject(pb.ext)
                        val headerJson = jsonObj.optJSONObject("header")
                        if (headerJson != null) {
                            val reqHeaders = LinkedHashMap<String, String>()
                            val keys = headerJson.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                if (k.equals("user-agent", ignoreCase = true)) {
                                    currentWebUserAgent = headerJson.optString(k).trim()
                                } else {
                                    reqHeaders[k] = headerJson.optString(k, "")
                                }
                            }
                            if (reqHeaders.isNotEmpty()) currentWebHeaders = reqHeaders
                        }
                    } catch (_: Throwable) {
                    }
                }
                startWebViewSniff((pb.url ?: "") + currentWebUrl)
            }
            1 -> {
                onStatus("正在通过 JSON 接口解析...", false)
                activeJob = scope.launch {
                    val parsed = withContext(Dispatchers.IO) {
                        try {
                            val reqHeaders = HttpHeaders()
                            if (!pb.ext.isNullOrEmpty()) {
                                val headerJson = JSONObject(pb.ext).optJSONObject("header")
                                headerJson?.keys()?.forEach { k ->
                                    reqHeaders.put(k, headerJson.optString(k, ""))
                                }
                            }
                            val encoded = try {
                                URLEncoder.encode(webUrl, "UTF-8")
                            } catch (_: Exception) {
                                webUrl
                            }
                            val resp = OkGo.get<String>((pb.url ?: "") + encoded)
                                .tag(token)
                                .headers(reqHeaders)
                                .execute()
                            val jsonStr = resp.body()?.string().orEmpty()
                            parseStandardJsonResponse(jsonStr)
                        } catch (t: Throwable) {
                            null
                        }
                    }
                    if (parsed == null) {
                        onStatus("JSON 解析失败，请尝试切换解析接口", true)
                    } else {
                        purifyAndEmit(parsed.first, parsed.second)
                    }
                }
            }
            2 -> {
                onStatus("正在通过扩展解析...", false)
                activeJob = scope.launch {
                    val rs = withContext(Dispatchers.IO) {
                        val jxs = LinkedHashMap<String, String>()
                        ApiConfig.get().parseBeanList.forEach { p ->
                            if (p.type == 1) jxs[p.name] = p.mixUrl()
                        }
                        ApiConfig.get().jsonExt(pb.url, jxs, webUrl)
                    }
                    handleJsonExtResult(rs)
                }
            }
            3 -> {
                onStatus("正在通过聚合解析...", false)
                activeJob = scope.launch {
                    val rs = withContext(Dispatchers.IO) {
                        val jxs = LinkedHashMap<String, HashMap<String, String>>()
                        var extendName = ""
                        ApiConfig.get().parseBeanList.forEach { p ->
                            val map = HashMap<String, String>()
                            map["url"] = p.url ?: ""
                            if (p.url == pb.url) extendName = p.name ?: ""
                            map["type"] = p.type.toString()
                            map["ext"] = p.ext ?: ""
                            jxs[p.name] = map
                        }
                        ApiConfig.get().jsonExtMix(parseFlag + "111", pb.url, extendName, jxs, webUrl)
                    }
                    handleJsonExtResult(rs)
                }
            }
        }
    }

    private fun handleJsonExtResult(rs: JSONObject?) {
        val url = rs?.optString("url", "").orEmpty()
        if (rs == null || url.isEmpty()) {
            onStatus("聚合/扩展解析失败", true)
            return
        }
        if (rs.has("jxFrom")) {
            Toast.makeText(App.getInstance(), "解析来自: ${rs.optString("jxFrom")}", Toast.LENGTH_SHORT).show()
        }
        if (rs.optInt("parse", 0) == 1) {
            if (rs.has("ua")) {
                currentWebUserAgent = rs.optString("ua").trim()
            }
            val wvUrl = DefaultConfig.checkReplaceProxy(url)
            onStatus("正在嗅探播放地址...", false)
            startWebViewSniff(wvUrl)
        } else {
            val headers = extractHeadersFromJson(rs.optJSONObject("header"))
            purifyAndEmit(url, headers)
        }
    }

    private fun parseStandardJsonResponse(jsonStr: String): Pair<String, Map<String, String>>? {
        if (jsonStr.isEmpty()) return null
        val jsonObj = JSONObject(jsonStr)
        var url = if (jsonObj.has("data")) {
            jsonObj.getJSONObject("data").optString("url", "")
        } else {
            jsonObj.optString("url", "")
        }
        if (url.startsWith("//")) url = "http:$url"
        if (!url.startsWith("http")) return null

        val headers = LinkedHashMap<String, String>()
        val ua = jsonObj.optString("user-agent", "").trim()
        if (ua.isNotEmpty()) headers["User-Agent"] = ua
        val referer = jsonObj.optString("referer", "").trim()
        if (referer.isNotEmpty()) headers["Referer"] = referer
        jsonObj.optJSONObject("header")?.let { hObj ->
            headers.putAll(extractHeadersFromJson(hObj))
        }
        return url to headers
    }

    private fun extractHeadersFromJson(hds: JSONObject?): Map<String, String> {
        if (hds == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = hds.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = hds.optString(k, "")
        }
        return map
    }

    private fun purifyAndEmit(rawUrl: String, headers: Map<String, String>) {
        var finalUrl = DefaultConfig.checkReplaceProxy(rawUrl.trim())
        if (RemoteServer.serverPort != 9978 && finalUrl.startsWith("http://127.0.0.1:9978/proxy")) {
            finalUrl = finalUrl.replaceFirst("http://127.0.0.1:9978/proxy", "http://127.0.0.1:${RemoteServer.serverPort}/proxy")
        }
        if (finalUrl.startsWith("file://") || finalUrl.startsWith("content://") || finalUrl.startsWith("/")) {
            emitResolved(finalUrl, headers)
            return
        }
        // 离线引擎自己读取、净化并本地化 HLS。不能把不同任务指向同一个 /m3u8 或覆盖正在播放的 DASH。
        if (forDownload) {
            if (finalUrl.startsWith("data:application/dash+xml;base64,")) onStatus("DASH 清单不支持离线缓存", true)
            else emitResolved(finalUrl, headers)
            return
        }
        if (finalUrl.startsWith("data:application/dash+xml;base64,")) {
            val base64Mpd = finalUrl.substringAfter("base64,", "")
            App.getInstance().dashData = base64Mpd
            finalUrl = ControlManager.get().getAddress(true) + "dash/proxy.mpd"
            emitResolved(finalUrl, headers)
            return
        }

        val shouldPurify = Hawk.get(HawkConfig.VIDEO_PURIFY, true)
        if (!shouldPurify || (!finalUrl.contains("://127.0.0.1/") && !finalUrl.contains(".m3u8", ignoreCase = true))) {
            emitResolved(finalUrl, headers)
            return
        }

        val token = requestToken
        activeJob = scope.launch {
            val (url, playlist) = withContext(Dispatchers.IO) {
                tryPurifyM3u8(finalUrl, headers, token)
            }
            // 被取消的 IO 可能迟到；仅在仍有效的主线程协程中更新本地代理的全局内容。
            if (token !== requestToken) return@launch
            if (playlist != null) RemoteServer.m3u8Content = playlist
            emitResolved(url, headers)
        }
    }

    private fun tryPurifyM3u8(url: String, headers: Map<String, String>, requestTag: Any): Pair<String, String?> {
        return try {
            val reqHeaders = HttpHeaders()
            headers.forEach { (k, v) -> reqHeaders.put(k, v.trim()) }
            val resp1 = OkGo.get<String>(url).tag(requestTag).headers(reqHeaders).execute()
            val content1 = resp1.body()?.string().orEmpty()
            if (!content1.startsWith("#EXTM3U")) return url to null

            val lines = content1.split(Regex("\r?\n"), limit = 12)
            var forwardUrl = ""
            var dealtFirst = false
            for (line in lines) {
                if (line.isNotEmpty() && !line.startsWith("#")) {
                    if (dealtFirst) {
                        forwardUrl = ""
                        break
                    }
                    if (line.endsWith(".m3u8") || line.contains(".m3u8?")) {
                        forwardUrl = when {
                            line.startsWith("http://") || line.startsWith("https://") -> line
                            line.startsWith("/") -> {
                                val slashIdx = url.indexOf('/', 9)
                                if (slashIdx > 0) url.substring(0, slashIdx) + line else line
                            }
                            else -> url.substring(0, url.lastIndexOf('/') + 1) + line
                        }
                    }
                    dealtFirst = true
                }
            }

            val target = forwardUrl.ifEmpty { url }
            val content = if (forwardUrl.isEmpty()) content1 else {
                val resp2 = OkGo.get<String>(forwardUrl).tag(requestTag).headers(reqHeaders).execute()
                resp2.body()?.string().orEmpty()
            }
            val base = target.substring(0, target.lastIndexOf('/') + 1)
            val purified = M3U8.purify(base, content)
            if (purified != null) {
                "http://127.0.0.1:${RemoteServer.serverPort}/m3u8" to purified
            } else {
                target to null
            }
        } catch (_: Throwable) {
            url to null
        }
    }

    private fun emitResolved(url: String, headers: Map<String, String>) {
        stopWebView(destroy = false)
        mainHandler.removeCallbacks(sniffTimeoutRunnable)
        onResolved(
            ResolvedPlayMedia(
                url = url,
                headers = headers,
                subtitleUrl = currentSubtitleUrl,
                subtitleCacheKey = currentSubtitleCacheKey,
                danmakuUrl = currentDanmakuUrl,
                segmentedUrls = segmentedUrls,
                showParseSelector = currentShowParseSelector,
                currentParse = activeParseBean,
                progressKey = currentProgressKey
            )
        )
    }

    private fun resetSniffQueue() {
        foundCount.set(0)
        foundVideoQueue.clear()
        foundVideoHeaders.clear()
        loadedAdCache.clear()
    }

    private fun startWebViewSniff(targetUrl: String) {
        val token = requestToken
        mainHandler.removeCallbacks(sniffTimeoutRunnable)
        mainHandler.postDelayed(sniffTimeoutRunnable, 20_000L)

        val activity = hostActivityProvider()
        val ctx = activity ?: App.getInstance()
        val useSysWebView = livePage || Hawk.get(HawkConfig.PARSE_WEBVIEW, true)

        if (sysWebView == null && xwalkWebView == null) {
            if (!useSysWebView && activity != null) {
                XWalkUtils.tryUseXWalk(ctx, object : XWalkUtils.XWalkState {
                    private fun load(useSystem: Boolean) {
                        mainHandler.post {
                            if (token !== requestToken) return@post
                            ensureWebViewInitialized(activity, useSystem || !currentSourceBean?.clickSelector.isNullOrEmpty())
                            loadSniffUrl(targetUrl)
                        }
                    }

                    override fun success() = load(false)
                    override fun fail() = load(true)
                    override fun ignore() = load(true)
                })
                return
            } else {
                ensureWebViewInitialized(activity, true)
            }
        }
        loadSniffUrl(targetUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebViewInitialized(activity: Activity?, useSystem: Boolean) {
        val token = requestToken
        val live = livePage
        val ctx = activity ?: App.getInstance()
        val lp = if (live) {
            // 直播官网常按可见播放器大小初始化，不能套用点播的 1px 视口。
            ViewGroup.LayoutParams(960, 540)
        } else if (Hawk.get(HawkConfig.DEBUG_OPEN, false)) {
            ViewGroup.LayoutParams(800, 400)
        } else {
            ViewGroup.LayoutParams(1, 1)
        }
        if (useSystem) {
            if (sysWebView != null) return
            val wv = object : WebView(ctx) {
                override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false
                override fun dispatchTouchEvent(event: MotionEvent): Boolean = !live && super.dispatchTouchEvent(event)
            }
            if (live) {
                wv.alpha = 0f
                wv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val checkSchedule = live && CctvSchedule.channel(currentWebUrl) != null
            var playlist: ResolvedPlayMedia? = null
            var segmentRequested = false
            if (live) {
                // 央视在提示限播前也可能先请求主清单。等官网请求首片再交接，不能只凭清单判定能播。
                // 只读取可见的限播提示，不读取账号、正文或网页传来的脚本，不猜测 HTTP 错误的原因。
                scope.launch {
                    while (token === requestToken) {
                        delay(300)
                        if (token !== requestToken) break
                        wv.evaluateJavascript("""/(暂不支持播放该时段内容|当前时段暂不支持播放|本时段暂不提供网络直播)/.test(document.body && document.body.innerText || '')""") { result ->
                            if (token !== requestToken) return@evaluateJavascript
                            if (result == "true") {
                                val notify = onRestricted
                                cancelPending()
                                notify?.invoke()
                            } else if (segmentRequested) {
                                val stream = playlist ?: return@evaluateJavascript
                                cancelPending()
                                onResolved(stream)
                            }
                        }
                    }
                }
            }
            wv.isFocusable = false
            wv.isFocusableInTouchMode = false
            wv.setBackgroundColor(Color.BLACK)
            activity?.addContentView(wv, lp)
            wv.settings.apply {
                // 手机和电视都使用桌面网页布局，保持真实 WebView 的 Chromium 版本。
                if (live) userAgentString = userAgentString.replace(Regex("\\([^)]*Android[^)]*\\)"), "(X11; Linux x86_64)")
                    .replace(" Mobile Safari/", " Safari/")
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = !live
                allowContentAccess = !live
                mediaPlaybackRequiresUserGesture = false
                blockNetworkImage = !Hawk.get(HawkConfig.DEBUG_OPEN, false)
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = !live
                mixedContentMode = if (live) WebSettings.MIXED_CONTENT_NEVER_ALLOW else WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                defaultTextEncodingName = "utf-8"
            }
            wv.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = false
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.cancel()
                    return true
                }
                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.cancel()
                    return true
                }
                override fun onJsPrompt(
                    view: WebView?,
                    url: String?,
                    message: String?,
                    defaultValue: String?,
                    result: JsPromptResult?
                ): Boolean {
                    result?.cancel()
                    return true
                }
            }
            wv.webViewClient = object : WebViewClient() {
                @Suppress("OVERRIDE_DEPRECATION")
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                    live && !url.startsWith("https://", ignoreCase = true)

                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    if (live) handler?.cancel() else handler?.proceed()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (live && token === requestToken && request.isForMainFrame) {
                        cancelPending()
                        onStatus("直播页加载失败，请检查网络或重试", true)
                    }
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (token !== requestToken || url == "about:blank" || foundCount.get() != 0) return
                    if (live) return
                    val clickJs = currentSourceBean?.clickSelector.orEmpty()
                    if (clickJs.isNotEmpty()) {
                        view?.loadUrl("javascript:$clickJs")
                    }
                    onStatus("网页加载完成，正在嗅探视频流...", false)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val reqUrl = request.url.toString()
                    val webHeaders = HashMap<String, String>()
                    request.requestHeaders?.forEach { (k, v) ->
                        if (k.equals("user-agent", ignoreCase = true) ||
                            k.equals("referer", ignoreCase = true) ||
                            k.equals("origin", ignoreCase = true)
                        ) {
                            webHeaders[k] = v
                        }
                    }
                    if (live) {
                        // 只取播放器真正请求的 HTTPS HLS，排除 URL 参数里的清单名、片头 MP4 和 TS 分片。
                        if (token !== requestToken) return AdBlocker.createEmptyResource()
                        if (request.url.scheme != "https") return AdBlocker.createEmptyResource()
                        if (request.method != "GET" || request.url.userInfo != null) return null
                        val path = request.url.path.orEmpty()
                        if (checkSchedule && (path.endsWith(".ts", true) || path.endsWith(".m4s", true))) {
                            mainHandler.post { if (token === requestToken && playlist != null) segmentRequested = true }
                            return AdBlocker.createEmptyResource()
                        }
                        if (!path.endsWith(".m3u8", ignoreCase = true)) return null
                        if (checkSchedule) {
                            mainHandler.post {
                                if (token === requestToken && playlist == null) playlist = ResolvedPlayMedia(reqUrl, webHeaders)
                            }
                            return null
                        }
                        mainHandler.post {
                            if (token !== requestToken) return@post
                            cancelPending()
                            onResolved(ResolvedPlayMedia(reqUrl, webHeaders))
                        }
                        return AdBlocker.createEmptyResource()
                    }
                    return interceptSniffedResource(token, reqUrl, webHeaders)
                }
            }
            sysWebView = wv
        } else if (activity != null) {
            if (xwalkWebView != null) return
            val xw = object : XWalkView(activity) {
                override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false
            }
            xw.isFocusable = false
            xw.isFocusableInTouchMode = false
            xw.setBackgroundColor(Color.BLACK)
            activity.addContentView(xw, lp)
            xw.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                blockNetworkImage = !Hawk.get(HawkConfig.DEBUG_OPEN, false)
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            xw.setUIClient(object : XWalkUIClient(xw) {
                override fun onJsAlert(view: XWalkView?, url: String?, message: String?, result: XWalkJavascriptResult?): Boolean = true
                override fun onJsConfirm(view: XWalkView?, url: String?, message: String?, result: XWalkJavascriptResult?): Boolean = true
            })
            xw.setResourceClient(object : XWalkResourceClient(xw) {
                override fun onReceivedSslError(view: XWalkView?, callback: android.webkit.ValueCallback<Boolean>?, error: SslError?) {
                    callback?.onReceiveValue(true)
                }

                override fun shouldInterceptLoadRequest(
                    view: XWalkView?,
                    request: XWalkWebResourceRequest
                ): XWalkWebResourceResponse? {
                    val reqUrl = request.url.toString()
                    val webHeaders = HashMap<String, String>()
                    request.requestHeaders?.forEach { (k, v) ->
                        if (k.equals("user-agent", ignoreCase = true) ||
                            k.equals("referer", ignoreCase = true) ||
                            k.equals("origin", ignoreCase = true)
                        ) {
                            webHeaders[k] = v
                        }
                    }
                    val res = interceptSniffedResource(token, reqUrl, webHeaders)
                    return if (res != null) createXWalkWebResourceResponse(res.mimeType, res.encoding, res.data) else null
                }
            })
            xwalkWebView = xw
        }
    }

    private fun loadSniffUrl(url: String) {
        val token = requestToken
        mainHandler.post {
            if (token !== requestToken) return@post
            sysWebView?.let { wv ->
                wv.stopLoading()
                currentWebUserAgent?.let { wv.settings.userAgentString = it }
                val hdrs = currentWebHeaders
                if (!hdrs.isNullOrEmpty()) wv.loadUrl(url, hdrs) else wv.loadUrl(url)
            }
            xwalkWebView?.let { xw ->
                xw.stopLoading()
                currentWebUserAgent?.let { xw.settings.userAgentString = it }
                val hdrs = currentWebHeaders
                if (!hdrs.isNullOrEmpty()) xw.loadUrl(url, hdrs) else xw.loadUrl(url)
            }
        }
    }

    private fun interceptSniffedResource(token: Any, url: String, headers: MutableMap<String, String>): WebResourceResponse? {
        if (token !== requestToken) return null
        if (url.endsWith("/favicon.ico")) {
            return if (url.startsWith("http://127.0.0.1")) WebResourceResponse("image/x-icon", "UTF-8", null) else null
        }
        if (VideoParseRuler.isFilter(currentWebUrl, url)) {
            return null
        }
        val isAd = loadedAdCache.getOrPut(url) { AdBlocker.isAd(url) }
        if (!isAd) {
            val segments = multiSegmentUrls(url)
            if (segments.isNotEmpty() || isSniffedVideoUrl(url)) {
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrEmpty()) {
                    headers["Cookie"] = cookie
                }
                // 拦截器运行在 WebView 工作线程；校验会话与修改备用队列必须在主线程一次完成。
                mainHandler.post {
                    if (token !== requestToken) return@post
                    val stream = segments.firstOrNull() ?: url
                    if (foundCount.incrementAndGet() == 1) {
                        segmentedUrls = segments
                        mainHandler.removeCallbacks(sniffTimeoutRunnable)
                        stopWebView(destroy = false)
                        purifyAndEmit(stream, headers)
                    } else {
                        foundVideoQueue.add(stream)
                        foundVideoHeaders[stream] = headers
                    }
                }
                return AdBlocker.createEmptyResource()
            }
        }
        return if (isAd || foundCount.get() > 0) AdBlocker.createEmptyResource() else null
    }

    private fun multiSegmentUrls(url: String): List<String> {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            val st = url.indexOf("&url=")
            if (st > 1) {
                val parts = url.substring(st + 5).split("|").filter { it.isNotEmpty() }
                if (parts.size >= 2) return parts
            }
        }
        return emptyList()
    }

    private fun isSniffedVideoUrl(url: String): Boolean {
        return try {
            if (url.contains("url=http") || url.contains(".html")) return false
            val sb = currentSourceBean
            if (sb != null && sb.type == 3) {
                val sp = ApiConfig.get().getCSP(sb)
                if (sp != null && sp.manualVideoCheck()) {
                    return sp.isVideoFormat(url)
                }
            }
            VideoParseRuler.checkIsVideoForParse(currentWebUrl, url)
        } catch (_: Exception) {
            false
        }
    }

    private fun stopWebView(destroy: Boolean) {
        // 延迟清理只操作被捕获的旧 View，不能停止下一次请求刚创建的 View。
        val oldWebView = sysWebView
        val oldXWalk = xwalkWebView
        if (oldWebView == null && oldXWalk == null) return
        if (destroy) {
            sysWebView = null
            xwalkWebView = null
        }
        mainHandler.post {
            oldWebView?.let { wv ->
                wv.stopLoading()
                if (destroy) {
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.removeAllViews()
                    wv.destroy()
                } else wv.loadUrl("about:blank")
            }
            oldXWalk?.let { xw ->
                xw.stopLoading()
                if (destroy) {
                    (xw.parent as? ViewGroup)?.removeView(xw)
                    xw.removeAllViews()
                    xw.onDestroy()
                } else xw.loadUrl("about:blank")
            }
        }
    }

    fun cancelPending(stopP2P: Boolean = false) {
        val previousToken = requestToken
        requestToken = Any()
        livePage = false
        onRestricted = null
        mainHandler.removeCallbacks(sniffTimeoutRunnable)
        activeJob?.cancel()
        scope.coroutineContext.cancelChildren()
        OkGo.getInstance().cancelTag(previousToken)
        resetSniffQueue()
        stopWebView(destroy = true)
        if (stopP2P && !forDownload) {
            Thunder.stop(true)
            Jianpian.finish()
            App.getInstance().dashData = null
        }
    }

    fun release(stopP2P: Boolean = true) {
        // 下载协程取消时可能从 IO 线程进入；队列和 WebView 统一由主线程清理。
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { release(stopP2P) }
            return
        }
        cancelPending(stopP2P)
    }

    companion object {
        /**
         * 调起第三方外部播放器（MXPlayer=10, Reex=11, Kodi=12, 系统选择器=99）
         */
        fun launchExternalPlayer(
            activity: Activity,
            playerType: Int,
            url: String,
            title: String,
            subtitleUrl: String,
            headers: Map<String, String>
        ): Boolean {
            val headerMap = HashMap(headers)
            return when (playerType) {
                10 -> MXPlayer.run(activity, url, title, subtitleUrl, headerMap)
                11 -> ReexPlayer.run(activity, url, title, subtitleUrl, headerMap)
                12 -> Kodi.run(activity, url, title, subtitleUrl, headerMap)
                else -> {
                    try {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            addCategory(Intent.CATEGORY_DEFAULT)
                            setDataAndType(Uri.parse(url), "video/*")
                        }
                        activity.startActivity(Intent.createChooser(intent, "选择外部播放器"))
                        true
                    } catch (_: Throwable) {
                        false
                    }
                }
            }
        }
    }
}
