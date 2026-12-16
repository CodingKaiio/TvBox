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
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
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
import com.quick.tvbox.util.thunder.Jianpian
import com.quick.tvbox.util.thunder.Thunder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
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
    val currentParse: ParseBean? = null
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
    private val onStatus: (tip: String, isError: Boolean) -> Unit,
    private val onResolved: (ResolvedPlayMedia) -> Unit
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeJob: Job? = null

    private var sysWebView: WebView? = null
    private var xwalkWebView: XWalkView? = null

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
        stopWebView(destroy = false)
        if (!tryNextQueuedVideo()) {
            onStatus("视频嗅探超时，请尝试切换解析接口或线路", true)
        }
    }

    /**
     * 直接解析播放直链（用于推送页、网盘页、直播源等无 Spider 场景）
     */
    fun resolveDirectUrl(
        rawUrl: String,
        headers: Map<String, String>? = null,
        subtitleUrl: String = ""
    ) {
        cancelPending(stopP2P = true)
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
        currentSourceBean = ApiConfig.get().getSource(sourceKey)
        currentParseFlag = playFlag
        currentSubtitleUrl = ""
        currentSubtitleCacheKey = subtitleCacheKey
        currentDanmakuUrl = ""
        currentShowParseSelector = false
        activeParseBean = null
        segmentedUrls = emptyList()

        onStatus("正在获取播放信息...", false)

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

        activeJob = scope.launch {
            val info = withContext(Dispatchers.IO) {
                withTimeoutOrNull(18_000L) {
                    fetchPlayerContentJson(source, playFlag, episodeUrl, progressKey, subtitleCacheKey)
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
    fun tryNextQueuedVideo(): Boolean {
        val nextUrl = foundVideoQueue.poll() ?: return false
        val hdrs = foundVideoHeaders[nextUrl] ?: emptyMap()
        purifyAndEmit(nextUrl, hdrs)
        return true
    }

    private fun tryThunderPlay(url: String): Boolean {
        return Thunder.play(url, object : Thunder.ThunderCallback {
            override fun status(code: Int, info: String?) {
                mainHandler.post {
                    onStatus(info ?: "正在解析磁力资源...", code < 0)
                }
            }

            override fun list(urlMap: MutableMap<Int, String>?) {}

            override fun play(realUrl: String?) {
                if (!realUrl.isNullOrEmpty()) {
                    mainHandler.post {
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
        subtitleKey: String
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
                        .tag("play")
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
                                URLEncoder.encode(currentWebUrl, "UTF-8")
                            } catch (_: Exception) {
                                currentWebUrl
                            }
                            val resp = OkGo.get<String>((pb.url ?: "") + encoded)
                                .tag("json_jx")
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
                        ApiConfig.get().jsonExt(pb.url, jxs, currentWebUrl)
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
                        ApiConfig.get().jsonExtMix(currentParseFlag + "111", pb.url, extendName, jxs, currentWebUrl)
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

        activeJob = scope.launch {
            val purifiedUrl = withContext(Dispatchers.IO) {
                tryPurifyM3u8(finalUrl, headers)
            }
            emitResolved(purifiedUrl ?: finalUrl, headers)
        }
    }

    private fun tryPurifyM3u8(url: String, headers: Map<String, String>): String? {
        return try {
            val reqHeaders = HttpHeaders()
            headers.forEach { (k, v) -> reqHeaders.put(k, v.trim()) }
            val resp1 = OkGo.get<String>(url).tag("m3u8-1").headers(reqHeaders).execute()
            val content1 = resp1.body()?.string().orEmpty()
            if (!content1.startsWith("#EXTM3U")) return url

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

            if (forwardUrl.isEmpty()) {
                val base = url.substring(0, url.lastIndexOf('/') + 1)
                val purified = M3U8.purify(base, content1)
                return if (purified != null) {
                    RemoteServer.m3u8Content = purified
                    "http://127.0.0.1:${RemoteServer.serverPort}/m3u8"
                } else {
                    url
                }
            } else {
                val resp2 = OkGo.get<String>(forwardUrl).tag("m3u8-2").headers(reqHeaders).execute()
                val content2 = resp2.body()?.string().orEmpty()
                val base2 = forwardUrl.substring(0, forwardUrl.lastIndexOf('/') + 1)
                val purified2 = M3U8.purify(base2, content2)
                return if (purified2 != null) {
                    RemoteServer.m3u8Content = purified2
                    "http://127.0.0.1:${RemoteServer.serverPort}/m3u8"
                } else {
                    forwardUrl
                }
            }
        } catch (_: Throwable) {
            url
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
                currentParse = activeParseBean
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
        mainHandler.removeCallbacks(sniffTimeoutRunnable)
        mainHandler.postDelayed(sniffTimeoutRunnable, 20_000L)

        val activity = hostActivityProvider()
        val ctx = activity ?: App.getInstance()
        val useSysWebView = Hawk.get(HawkConfig.PARSE_WEBVIEW, true)

        if (sysWebView == null && xwalkWebView == null) {
            if (!useSysWebView && activity != null) {
                XWalkUtils.tryUseXWalk(ctx, object : XWalkUtils.XWalkState {
                    override fun success() {
                        val forceSys = !(currentSourceBean?.clickSelector.isNullOrEmpty())
                        ensureWebViewInitialized(activity, forceSys)
                        loadSniffUrl(targetUrl)
                    }

                    override fun fail() {
                        ensureWebViewInitialized(activity, true)
                        loadSniffUrl(targetUrl)
                    }

                    override fun ignore() {
                        ensureWebViewInitialized(activity, true)
                        loadSniffUrl(targetUrl)
                    }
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
        val ctx = activity ?: App.getInstance()
        val lp = if (Hawk.get(HawkConfig.DEBUG_OPEN, false)) {
            ViewGroup.LayoutParams(800, 400)
        } else {
            ViewGroup.LayoutParams(1, 1)
        }
        if (useSystem) {
            if (sysWebView != null) return
            val wv = object : WebView(ctx) {
                override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false
            }
            wv.isFocusable = false
            wv.isFocusableInTouchMode = false
            wv.setBackgroundColor(Color.BLACK)
            activity?.addContentView(wv, lp)
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                blockNetworkImage = !Hawk.get(HawkConfig.DEBUG_OPEN, false)
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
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
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.proceed()
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val clickJs = currentSourceBean?.clickSelector.orEmpty()
                    if (clickJs.isNotEmpty()) {
                        view?.loadUrl("javascript:$clickJs")
                    }
                    if (foundCount.get() == 0) {
                        mainHandler.post {
                            onStatus("网页加载完成，正在嗅探视频流...", false)
                        }
                    }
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
                    return interceptSniffedResource(reqUrl, webHeaders)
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
                    val res = interceptSniffedResource(reqUrl, webHeaders)
                    return if (res != null) createXWalkWebResourceResponse(res.mimeType, res.encoding, res.data) else null
                }
            })
            xwalkWebView = xw
        }
    }

    private fun loadSniffUrl(url: String) {
        mainHandler.post {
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

    private fun interceptSniffedResource(url: String, headers: MutableMap<String, String>): WebResourceResponse? {
        if (url.endsWith("/favicon.ico")) {
            return if (url.startsWith("http://127.0.0.1")) WebResourceResponse("image/x-icon", "UTF-8", null) else null
        }
        if (VideoParseRuler.isFilter(currentWebUrl, url)) {
            return null
        }
        val isAd = loadedAdCache.getOrPut(url) { AdBlocker.isAd(url) }
        if (!isAd) {
            if (handleMultiSegmentUrl(url, headers)) {
                return AdBlocker.createEmptyResource()
            }
            if (isSniffedVideoUrl(url)) {
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrEmpty()) {
                    headers["Cookie"] = cookie
                }
                foundVideoQueue.add(url)
                foundVideoHeaders[url] = headers
                if (foundCount.incrementAndGet() == 1) {
                    val firstUrl = foundVideoQueue.poll() ?: url
                    mainHandler.post {
                        mainHandler.removeCallbacks(sniffTimeoutRunnable)
                        stopWebView(destroy = false)
                        purifyAndEmit(firstUrl, headers)
                    }
                }
            }
        }
        return if (isAd || foundCount.get() > 0) AdBlocker.createEmptyResource() else null
    }

    private fun handleMultiSegmentUrl(url: String, headers: Map<String, String>): Boolean {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            val st = url.indexOf("&url=")
            if (st > 1) {
                val parts = url.substring(st + 5).split("|").filter { it.isNotEmpty() }
                if (parts.size >= 2) {
                    segmentedUrls = parts
                    if (foundCount.incrementAndGet() == 1) {
                        mainHandler.post {
                            mainHandler.removeCallbacks(sniffTimeoutRunnable)
                            stopWebView(destroy = false)
                            purifyAndEmit(parts[0], headers)
                        }
                    }
                    return true
                }
            }
        }
        return false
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
        mainHandler.post {
            sysWebView?.let { wv ->
                wv.stopLoading()
                wv.loadUrl("about:blank")
                if (destroy) {
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.removeAllViews()
                    wv.destroy()
                    sysWebView = null
                }
            }
            xwalkWebView?.let { xw ->
                xw.stopLoading()
                xw.loadUrl("about:blank")
                if (destroy) {
                    (xw.parent as? ViewGroup)?.removeView(xw)
                    xw.removeAllViews()
                    xw.onDestroy()
                    xwalkWebView = null
                }
            }
        }
    }

    fun cancelPending(stopP2P: Boolean = false) {
        mainHandler.removeCallbacks(sniffTimeoutRunnable)
        activeJob?.cancel()
        scope.coroutineContext.cancelChildren()
        OkGo.getInstance().cancelTag("play")
        OkGo.getInstance().cancelTag("json_jx")
        OkGo.getInstance().cancelTag("m3u8-1")
        OkGo.getInstance().cancelTag("m3u8-2")
        stopWebView(destroy = false)
        if (stopP2P) {
            Thunder.stop(true)
            Jianpian.finish()
            App.getInstance().dashData = null
        }
    }

    fun release() {
        cancelPending(stopP2P = true)
        stopWebView(destroy = true)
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
