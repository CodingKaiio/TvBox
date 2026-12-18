package com.quick.tvbox.player.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.Util
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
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
import com.quick.tvbox.catvod.net.OkHttp
import com.quick.tvbox.player.exo.MyHlsExtractorFactory
import com.quick.tvbox.util.FileUtils
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * 全局共享 Media3 媒体缓存与数据源工厂：
 * 1. 维护全局唯一 SimpleCache + StandaloneDatabaseProvider（为后续接入 Media3 DownloadManager 离线下载预留同一缓存底座）；
 * 2. 支持动态请求头（User-Agent / Referer / Cookie / Origin）、SOCKS 代理回退、HLS 伪装 TS 切片容错（MyHlsExtractorFactory）、DASH、RTSP、RTMP。
 */
@SuppressLint("UnsafeOptInUsageError")
object MediaCacheManager {

    private const val MAX_CACHE_BYTES = 512L * 1024L * 1024L // 512 MB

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

    fun buildHttpDataSourceFactory(
        context: Context,
        headers: Map<String, String>?,
        socksProxy: Pair<String, Int>? = null
    ): OkHttpDataSource.Factory {
        val appCtx = context.applicationContext
        val defaultUa = Util.getUserAgent(appCtx, appCtx.applicationInfo.name ?: "TVBox")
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
