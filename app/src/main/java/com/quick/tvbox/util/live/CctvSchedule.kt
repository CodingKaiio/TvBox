package com.quick.tvbox.util.live

import com.google.gson.JsonParser
import com.quick.tvbox.util.OkGoHelper
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

internal data class CctvProgramme(val start: Long, val end: Long, val title: String) {
    fun contains(time: Long) = time >= start && time < end
    val slot: String get() = "${CctvSchedule.time(start)}–${CctvSchedule.time(end)}"
}

/** 节目表给出的是节目起止而非网络播出许可。只有直播页明确提示限播，才展示限播卡片。 */
internal object CctvSchedule {
    private val official = Regex("""https://tv\.cctv\.com/live/(cctv(?:[1-8]|1[0-35-7]|5plus|child|jilu|europe|america))/(?:index\.shtml)?""")
    fun channel(page: String?) = page?.let { official.matchEntire(it)?.groupValues?.get(1) }

    private fun format(pattern: String, millis: Long) = SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Shanghai")
    }.format(Date(millis))

    fun time(millis: Long) = format("HH:mm", millis)
    fun date(millis: Long) = format("yyyyMMdd", millis)

    fun parse(id: String, json: String): List<CctvProgramme> {
        val rows = runCatching {
            JsonParser.parseString(json).asJsonObject.getAsJsonObject("data").getAsJsonObject(id).getAsJsonArray("list")
        }.getOrNull() ?: return emptyList()
        return rows.mapNotNull { row ->
            runCatching {
                val item = row.asJsonObject
                val start = item["startTime"].asLong * 1000L
                val end = item["endTime"].asLong * 1000L
                val title = item["title"].asString.trim()
                if (start > 0 && end > start && title.isNotEmpty()) CctvProgramme(start, end, title) else null
            }.getOrNull()
        }.sortedBy { it.start }
    }

    /** 仅在 IO 调用。部分频道首档凌晨一点才开始，跨午夜的节目可能列在前一天。 */
    fun load(id: String, now: Long): List<CctvProgramme> {
        fun day(at: Long): List<CctvProgramme> = try {
            val url = "https://api.cntv.cn/epg/getEpgInfoByChannelNew?c=$id&serviceId=tvcctv&d=${date(at)}&t=json"
            val call = OkGoHelper.getDefaultClient().newCall(Request.Builder().url(url).build())
            call.timeout().timeout(6, TimeUnit.SECONDS)
            call.execute().use { if (it.isSuccessful) parse(id, it.body()?.string().orEmpty()) else emptyList() }
        } catch (_: Exception) { emptyList() }

        val today = day(now)
        if (today.isEmpty()) return today
        val dayMs = 86_400_000L
        return when {
            now < today.first().start -> day(now - dayMs).filter { it.contains(now) } + today
            now >= today.last().start -> today + day(now + dayMs).filter { it.start >= today.last().end }
            else -> today
        }
    }
}
