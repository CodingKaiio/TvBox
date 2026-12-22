package com.quick.tvbox.player.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.Util
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import com.google.androidx.media3.exoplayer.ext.okhttp.OkHttpDataSource
import com.lzy.okgo.OkGo
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.catvod.net.OkHttp
import com.quick.tvbox.download.checkedRange
import com.quick.tvbox.player.exo.MyHlsExtractorFactory
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.FileUtils
import com.quick.tvbox.util.HawkConfig
import com.quick.tvbox.util.HawkUtils
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 全局共享 Media3 媒体缓存与数据源工厂：
 * 1. 维护全局唯一 SimpleCache + StandaloneDatabaseProvider（为后续接入 Media3 DownloadManager 离线下载预留同一缓存底座）；
 * 2. 支持动态请求头（User-Agent / Referer / Cookie / Origin）、SOCKS 代理回退、HLS 伪装 TS 切片容错（MyHlsExtractorFactory）、DASH、RTSP、RTMP。
 */
@SuppressLint("UnsafeOptInUsageError")
object MediaCacheManager {

    private const val MAX_CACHE_BYTES = 512L * 1024L * 1024L // 512 MB
    internal const val PRELOAD_BYTES = 256L * 1024

    @Volatile
    private var databaseProvider: DatabaseProvider? = null

    @Volatile
    private var simpleCache: SimpleCache? = null

    @Synchronized
    fun getDatabaseProvider(context: Context): DatabaseProvider {
        return databaseProvider ?: StandaloneDatabaseProvider(context.applicationContext).also {
            databaseProvider = it
        }
    }

    @Synchronized
    fun getCache(context: Context): Cache {
        simpleCache?.let { return it }
        val cacheDir = File(FileUtils.getExternalCachePath(), "exo-video-cache")
        if (!cacheDir.exists()) cacheDir.mkdirs()
        return SimpleCache(
            cacheDir,
            LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
            getDatabaseProvider(context)
        ).also {
            simpleCache = it
        }
    }

    /** 播放器可能仍持有该实例；不能直接删除它的目录或 release 后再复用。 */
    @Synchronized
    fun clearActiveCache(directory: File): Boolean {
        val cache = simpleCache ?: return false
        if (!SimpleCache.isCacheFolderLocked(directory)) return false
        cache.keys.forEach(cache::removeResource)
        return true
    }

    private fun baseOkHttpClient(): OkHttpClient {
        return try {
            com.quick.tvbox.util.OkGoHelper.exoClient
                ?: OkGo.getInstance().okHttpClient
                ?: OkHttp.client()
        } catch (_: Throwable) {
            OkHttp.client()
        }
    }

    private fun buildExtractorsFactory(): ExtractorsFactory {
        return DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
            .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 3)
    }

    private fun defaultUserAgent(context: Context) = Util.getUserAgent(context, context.applicationInfo.name ?: "TVBox")

    /** 只接受与当前媒体同域、无参数和鉴权信息的简单直链，不解析网页、脚本或代理地址。 */
    internal fun preloadHost(current: String, next: String): String? {
        if (current == next) return null
        fun host(url: String): String? {
            if (url.length > 1024 || !url.matches(Regex("https://[a-z0-9.-]+/[A-Za-z0-9_./-]+\\.(mp4|m3u8)")) ||
                url.contains("proxy", true) || ".." in url || url.contains(".mpd", true)) return null
            val parsed = HttpUrl.parse(url) ?: return null
            return parsed.host().takeIf { '.' in it && it.last().isLetter() && !it.endsWith(".local") && parsed.toString() == url }
        }
        return host(next)?.takeIf { it == host(current) }
    }

    internal fun safePrefix(response: Response): Boolean {
        val range = response.checkedRange() ?: return false
        val cache = response.cacheControl()
        if (range.start != 0L || range.end != PRELOAD_BYTES - 1 || range.total <= PRELOAD_BYTES ||
            response.header("Content-Type")?.substringBefore(';') != "video/mp4" ||
            response.header("Content-Encoding", "identity") != "identity" || response.header("Vary") != null ||
            response.header("Set-Cookie") != null || cache.noStore() || cache.noCache() || cache.isPrivate() ||
            cache.maxAgeSeconds() == 0) return false
        val body = response.body() ?: return false
        return body.contentLength() == PRELOAD_BYTES && body.source().request(PRELOAD_BYTES) &&
            body.source().rangeEquals(4, "ftyp".encodeUtf8())
    }

    /** IO 调用。绑定已验证的非计费网络；仅用播放器已启用的缓存及原 URI 键，不共享认证、连接或取消队列。 */
    internal suspend fun preloadNext(context: Context, current: String, next: String) {
        val host = preloadHost(current, next) ?: return
        if (!DefaultConfig.isVideoFormat(next) || Hawk.get(HawkConfig.PROXY_SERVER, "").isNotBlank() ||
            Hawk.get(HawkConfig.DOH_URL, 0) != 0) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val network = cm.activeNetwork ?: return
        fun hasCapacity(): Boolean {
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return cm.activeNetwork == network && cm.defaultProxy == null && caps.linkDownstreamBandwidthKbps >= 8_000 &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        if (!hasCapacity()) return
        // 缓存关闭或 HLS 时只预热系统 DNS，不另建缓存、不下载清单。
        val addresses = network.getAllByName(host).toList()
        if (!HawkUtils.getIJKCache() || !next.endsWith(".mp4") || next.contains("m3u8", true) ||
            addresses.any { it.isAnyLocalAddress || it.isLoopbackAddress || it.isLinkLocalAddress ||
                it.isSiteLocalAddress || it.isMulticastAddress || (it.address[0].toInt() and 0xfe) == 0xfc }) return
        val cache = simpleCache ?: return
        if (cache.getCachedSpans(next).isNotEmpty()) return
        coroutineScope {
            ensureActive()
            val client = OkHttpClient.Builder().socketFactory(network.socketFactory).proxy(Proxy.NO_PROXY)
                .dns { addresses }.retryOnConnectionFailure(false).followRedirects(false).callTimeout(4, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    // CacheWriter 打开失败会改试无界请求；禁止整文件重试与部分错误响应落盘。
                    if (!isActive || chain.request().header("Range") != "bytes=0-${PRELOAD_BYTES - 1}" || !hasCapacity()) {
                        throw IOException("Preload skipped")
                    }
                    val response = chain.proceed(chain.request())
                    try {
                        if (!safePrefix(response) || !isActive || !hasCapacity()) throw IOException("Unsafe video prefix")
                        response
                    } catch (e: Exception) {
                        response.close()
                        throw e
                    }
                }.build()
            val upstream = OkHttpDataSource.Factory(client).setUserAgent(defaultUserAgent(context))
            val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream).createDataSource()
            val spec = DataSpec.Builder().setUri(next).setLength(PRELOAD_BYTES).build()
            val writer = CacheWriter(source, spec, null, null)
            val transfer = launch {
                suspendCancellableCoroutine<Unit> { continuation ->
                    continuation.invokeOnCancellation { writer.cancel(); client.dispatcher().cancelAll() }
                    continuation.resumeWith(runCatching { writer.cache() })
                }
            }
            while (transfer.isActive) {
                delay(300)
                if (!hasCapacity()) transfer.cancel()
            }
        }
    }

    fun buildHttpDataSourceFactory(
        context: Context,
        headers: Map<String, String>?,
        socksProxy: Pair<String, Int>? = null
    ): OkHttpDataSource.Factory {
        val defaultUa = defaultUserAgent(context.applicationContext)
        val client = if (socksProxy != null) {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksProxy.first, socksProxy.second))
            baseOkHttpClient().newBuilder().proxy(proxy).build()
        } else {
            baseOkHttpClient()
        }

        var customUa: String? = null
        val cleanHeaders = LinkedHashMap<String, String>()
        headers?.forEach { (k, v) ->
            val trimmedVal = v.trim()
            if (k.equals("User-Agent", ignoreCase = true)) {
                if (trimmedVal.isNotEmpty()) customUa = trimmedVal
            } else {
                cleanHeaders[k] = trimmedVal
            }
        }

        val factory = OkHttpDataSource.Factory(client)
            .setUserAgent(customUa ?: defaultUa)
        if (cleanHeaders.isNotEmpty()) {
            factory.setDefaultRequestProperties(cleanHeaders)
        }
        return factory
    }

    fun createMediaSource(
        context: Context,
        rawUrl: String,
        headers: Map<String, String>? = null,
        useCache: Boolean = false,
        socksProxy: Pair<String, Int>? = null,
        lastErrorCode: Int = -1
    ): MediaSource {
        val cleanUrl = rawUrl.trim().replace("\\", "")
        val uri = Uri.parse(cleanUrl)
        val scheme = uri.scheme?.lowercase() ?: ""

        if (scheme == "rtmp") {
            return ProgressiveMediaSource.Factory(RtmpDataSource.Factory())
                .createMediaSource(MediaItem.fromUri(uri))
        }
        if (scheme == "rtsp") {
            return RtspMediaSource.Factory()
                .createMediaSource(MediaItem.fromUri(uri))
        }

        val httpFactory = buildHttpDataSourceFactory(context, headers, socksProxy)
        val upstreamFactory: DataSource.Factory = DefaultDataSource.Factory(context.applicationContext, httpFactory)
        val dataSourceFactory: DataSource.Factory = if (useCache && scheme.startsWith("http")) {
            CacheDataSource.Factory()
                .setCache(getCache(context))
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            upstreamFactory
        }

        if (lastErrorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            val item = MediaItem.Builder()
                .setUri(uri)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .build()
            return DefaultMediaSourceFactory(dataSourceFactory, buildExtractorsFactory())
                .createMediaSource(item)
        }

        val lower = cleanUrl.lowercase()
        val contentType = when {
            lower.contains(".mpd") || lower.contains("type=mpd") -> C.TYPE_DASH
            lower.contains("m3u8") -> C.TYPE_HLS
            else -> C.TYPE_OTHER
        }

        return when (contentType) {
            C.TYPE_DASH -> DashMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(uri))
            C.TYPE_HLS -> HlsMediaSource.Factory(upstreamFactory)
                .setAllowChunklessPreparation(true)
                .setExtractorFactory(MyHlsExtractorFactory())
                .createMediaSource(MediaItem.fromUri(uri))
            else -> ProgressiveMediaSource.Factory(dataSourceFactory, buildExtractorsFactory())
                .createMediaSource(MediaItem.fromUri(uri))
        }
    }
}
