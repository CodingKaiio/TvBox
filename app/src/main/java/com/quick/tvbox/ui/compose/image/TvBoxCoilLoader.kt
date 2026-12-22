package com.quick.tvbox.ui.compose.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.allowRgb565
import coil3.request.bitmapConfig
import coil3.request.crossfade
import coil3.request.maxBitmapSize
import coil3.size.Scale
import coil3.size.Size
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.quick.tvbox.catvod.net.OkHttp
import com.quick.tvbox.ui.compose.theme.LocalLowMemoryMode
import com.quick.tvbox.util.DefaultConfig
import com.quick.tvbox.util.UA
import kotlinx.coroutines.Dispatchers
import okhttp3.Request
import okio.Buffer
import java.net.URL
import java.net.URLDecoder

private val LOW_MEMORY_POSTER_SIZE = Size(160, 224)

/**
 * 专为 TVBox 定制的 Coil 3 图片加载引擎：
 * 1. 复用项目带 DoH / Conscrypt TLS / SSL 信任及重定向能力的 OkHttp3 客户端（无需引入 OkHttp4 冲突）；
 * 2. 100% 兼容爬虫图片 URL 内嵌 @Headers= / @Referer= / @User-Agent= / @Cookie= 以及豆瓣海报防盗链；
 * 3. 支持 data:image/...;base64 内联海报；
 * 4. 默认开启 RGB_565 显存减半优化与无动画直出，消除低配电视盒子列表滚动卡顿。
 */
data class TvBoxImageUrl(val rawUrl: String, val lowMemoryMode: Boolean = false)

object TvBoxCoilLoader {
    private val lowMemoryIo by lazy { Dispatchers.IO.limitedParallelism(3) }

    @JvmStatic
    fun init(appContext: Context) {
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .allowRgb565(true)
                .bitmapConfig(Bitmap.Config.RGB_565)
                .crossfade(false)
                .components {
                    add(TvBoxImageFetcher.Factory())
                }
                .build()
        }
    }

    @Composable
    fun wrapModel(url: String?): Any? {
        val context = LocalContext.current
        val lowMemoryMode = LocalLowMemoryMode.current
        return remember(context, url, lowMemoryMode) {
            val model = imageData(url, lowMemoryMode)
            if (model == null || !lowMemoryMode) return@remember model
            // 仅限制解码上限，不放大续看等小缩略图；显示时仍由 AsyncImage 按原布局裁剪。
            ImageRequest.Builder(context)
                .data(model)
                .maxBitmapSize(LOW_MEMORY_POSTER_SIZE)
                .scale(Scale.FIT)
                .memoryCacheKeyExtra("tv_low_memory", "true")
                .fetcherCoroutineContext(lowMemoryIo)
                .decoderCoroutineContext(lowMemoryIo)
                .build()
        }
    }

    private fun imageData(url: String?, lowMemoryMode: Boolean): Any? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("clan://", ignoreCase = true) ||
            trimmed.contains("@")
        ) {
            TvBoxImageUrl(trimmed, lowMemoryMode)
        } else {
            trimmed
        }
    }
}

private class TvBoxImageFetcher(
    private val data: TvBoxImageUrl,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        var raw = data.rawUrl.trim()
        if (raw.isEmpty()) return null

        if (raw.startsWith("data:", ignoreCase = true)) {
            val commaIndex = raw.indexOf(',')
            if (commaIndex > 0) {
                val base64Part = raw.substring(commaIndex + 1)
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                if (data.lowMemoryMode) {
                    // 交给 Coil 采样解码，不能先创建原分辨率 Bitmap。
                    return SourceFetchResult(
                        source = ImageSource(source = Buffer().write(bytes), fileSystem = options.fileSystem),
                        mimeType = raw.substring(5, commaIndex).substringBefore(';'),
                        dataSource = DataSource.MEMORY
                    )
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                return ImageFetchResult(
                    image = bmp.asImage(),
                    isSampled = false,
                    dataSource = DataSource.MEMORY
                )
            }
            return null
        }

        raw = DefaultConfig.checkReplaceProxy(raw)

        var headerJson: String? = null
        var referer: String? = null
        var ua: String? = UA.random()
        var cookie: String? = null

        if (raw.contains("doubanio.com") && !raw.contains("@Referer=") && !raw.contains("@User-Agent=")) {
            raw += "@Referer=https://api.douban.com/@User-Agent=$ua"
        }
        if (raw.contains("@Headers=")) {
            headerJson = raw.substringAfter("@Headers=").substringBefore("@")
            try {
                headerJson = URLDecoder.decode(headerJson, "UTF-8")
            } catch (_: Exception) {
            }
        }
        if (raw.contains("@Cookie=")) cookie = raw.substringAfter("@Cookie=").substringBefore("@")
        if (raw.contains("@User-Agent=")) ua = raw.substringAfter("@User-Agent=").substringBefore("@")
        if (raw.contains("@Referer=")) referer = raw.substringAfter("@Referer=").substringBefore("@")

        val cleanUrl = raw.substringBefore("@").trim()
        if (cleanUrl.isEmpty()) return null

        val reqBuilder = Request.Builder().url(cleanUrl)
        if (!headerJson.isNullOrEmpty()) {
            try {
                val jsonObj = Gson().fromJson(headerJson, JsonObject::class.java)
                for (key in jsonObj.keySet()) {
                    reqBuilder.header(key, jsonObj.get(key).asString)
                }
            } catch (_: Exception) {
            }
        } else {
            if (!cookie.isNullOrEmpty()) reqBuilder.header("Cookie", cookie)
            reqBuilder.header(
                "User-Agent",
                if (!ua.isNullOrEmpty()) ua else "Dalvik/2.1.0 (Linux; U; Android 13; M2102J2SC Build/TKQ1.220829.002)"
            )
            if (!referer.isNullOrEmpty()) reqBuilder.header("Referer", referer)
        }
        try {
            val host = URL(cleanUrl).host
            if (!host.isNullOrEmpty()) reqBuilder.header("Host", host)
        } catch (_: Exception) {
        }

        val response = OkHttp.client().newCall(reqBuilder.build()).execute()
        if (!response.isSuccessful) {
            response.close()
            throw IllegalStateException("HTTP ${response.code()} for $cleanUrl")
        }
        val body = response.body() ?: run {
            response.close()
            return null
        }
        if (data.lowMemoryMode) {
            // 由 Coil 负责关闭响应流，避免先完整读取字节数组再复制到 Buffer。
            return SourceFetchResult(
                source = ImageSource(source = body.source(), fileSystem = options.fileSystem),
                mimeType = body.contentType()?.toString(),
                dataSource = DataSource.NETWORK
            )
        }
        val bytes = try {
            body.bytes()
        } finally {
            response.close()
        }
        val buffer = Buffer().write(bytes)
        val contentType = body.contentType()?.toString()
        return SourceFetchResult(
            source = ImageSource(source = buffer, fileSystem = options.fileSystem),
            mimeType = contentType,
            dataSource = DataSource.NETWORK
        )
    }

    class Factory : Fetcher.Factory<TvBoxImageUrl> {
        override fun create(
            data: TvBoxImageUrl,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher {
            return TvBoxImageFetcher(data, options)
        }
    }
}
