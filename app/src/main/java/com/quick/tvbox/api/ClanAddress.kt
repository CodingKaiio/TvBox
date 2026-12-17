package com.quick.tvbox.api

import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl
import java.io.File

/** 一个订阅一份地址上下文。clan 入口带主机，旧配置里的 clan://目录/文件 则相对文件服务根目录。 */
internal class ClanAddress(address: String, localServer: String) {
    private val localRoot = localServer.trimEnd('/') + "/file/"
    private val source = address.trim().substringBefore(";pk;").trim()
    val url: String = when {
        source.startsWith("content://") -> source
        isLocal(source) -> {
            val path = when {
                isClan(source) -> source.drop(7).substringAfter('/')
                source.startsWith("file://") -> source.drop(7).removePrefix("localhost/")
                else -> source.removePrefix("./")
            }.trimStart('/').removePrefix("sdcard/").removePrefix("storage/emulated/0/")
            fileUrl(localRoot, path)
        }
        isClan(source) -> remoteUrl(source.drop(7))
        else -> HttpUrl.parse(if ("://" in source) source else "http://$source")?.toString()
            ?: throw SubscriptionLoader.Failure("地址格式不正确，请检查协议和路径")
    }
    private val http = HttpUrl.parse(url)
    // 内置直播地址可能已经在点播配置里转成 /file/，仍须保留原来的文件根目录。
    private val fileRoot = http?.takeIf { it.encodedPath().startsWith("/file/") }?.resolve("/file/")?.toString()
    val localFile: Boolean get() = url.startsWith(localRoot)

    fun fileUnder(storage: File): File {
        check(localFile)
        val root = storage.canonicalFile
        val file = File(root, checkNotNull(http).pathSegments().drop(1).joinToString("/")).canonicalFile
        if (!file.path.startsWith(root.path + File.separator)) throw SubscriptionLoader.Failure("文件必须位于主存储目录内")
        return file
    }

    fun reference(value: String): String = if (value.startsWith("img+")) "img+" + resolvePath(value.drop(4)) else resolvePath(value)

    private fun resolvePath(value: String): String {
        if (isClan(value)) {
            val body = value.drop(7)
            val first = body.substringBefore('/')
            return when {
                isLocal(value) -> fileUrl(fileRoot ?: localRoot, body.substringAfter('/').trimStart('/'))
                fileRoot == null || ':' in first || ipv4.matches(first) -> remoteUrl(body)
                else -> fileUrl(fileRoot, body)
            }
        }
        if (value.startsWith("./") || value.startsWith("../")) {
            val base = http ?: throw SubscriptionLoader.Failure("配置引用了同目录文件，请使用「本地目录」选择配置并授权访问")
            val path = if (fileRoot != null) encodePlus(value) else value
            val resolved = base.resolve(path)?.toString() ?: throw SubscriptionLoader.Failure("相对资源路径无效")
            if (fileRoot != null && !resolved.startsWith(fileRoot)) throw SubscriptionLoader.Failure("资源超出文件服务目录")
            return resolved
        }
        return value
    }

    /** 处理解密后的 JSON 字符串值（包括转义斜杠、嵌套 ext），而不是全文替换主机名。 */
    fun fixConfig(node: JsonElement) {
        when {
            node.isJsonObject -> for (entry in node.asJsonObject.entrySet()) {
                fixValue(entry.value)?.let { entry.setValue(it) }
            }
            node.isJsonArray -> for ((i, item) in node.asJsonArray.withIndex()) {
                fixValue(item)?.let { node.asJsonArray.set(i, it) }
            }
        }
    }

    private fun fixValue(node: JsonElement): JsonPrimitive? {
        if (!node.isJsonPrimitive) {
            fixConfig(node)
            return null
        }
        if (!node.asJsonPrimitive.isString) return null
        val value = node.asString.trim()
        // proxy 的 ext 可能经过 URL/Base64 编码，交给 ApiConfig 解码后再解析。
        if (value.startsWith("proxy://")) return null
        val fixed = if (!isClan(value) && value.contains("clan://", true)) replaceEmbedded(value) else reference(value)
        return if (fixed == value) null else JsonPrimitive(fixed)
    }

    fun replaceEmbedded(text: String): String = embedded.replace(text) { match ->
        try { reference(match.value) } catch (_: SubscriptionLoader.Failure) { match.value }
    }

    private fun remoteUrl(body: String): String {
        val host = body.substringBefore('/')
        if ('/' !in body || host.isBlank() || host.any { it in "@?#\\" }) throw SubscriptionLoader.Failure("clan 地址应为 clan://主机:端口/文件路径")
        return fileUrl("http://$host/file/", body.substringAfter('/'))
    }

    private fun fileUrl(root: String, path: String): String {
        val url = HttpUrl.parse(root + encodePlus(path))
        if (url == null || !url.encodedPath().startsWith("/file/") || url.encodedPath() == "/file/") {
            throw SubscriptionLoader.Failure("clan 文件路径无效，请检查目录和文件名")
        }
        return url.toString()
    }

    companion object {
        private val ipv4 = Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")
        private val embedded = Regex("""(?i)clan://[^\r\n"'\\,;|#$]+""")

        // NanoHTTPD 按表单规则解码路径：裸加号会变空格。仅编码路径，不能二次编码 %xx 或改写查询参数。
        private fun encodePlus(value: String): String {
            if ('+' !in value) return value
            val path = value.substringBefore('?')
            return path.replace("+", "%2B") + value.substring(path.length)
        }

        @JvmStatic fun isClan(value: String) = value.startsWith("clan://", ignoreCase = true)

        fun isLocal(value: String) = value.startsWith("/") || value.startsWith("./") || value.startsWith("file://") ||
            value.startsWith("clan://localhost/", true) || value.startsWith("clan://127.0.0.1/", true) || value.startsWith("clan:///", true)
    }
}
