package com.quick.tvbox.util.live

import android.view.KeyEvent
import com.quick.tvbox.bean.LiveChannelGroup
import com.quick.tvbox.bean.LiveChannelItem

/** 分组只保留密码边界。每张表使用独立线路状态，不改写订阅缓存里的台号和下标。 */
internal data class LiveStation(val group: LiveChannelGroup, val channel: LiveChannelItem) {
    val number: Int get() = channel.channelNum
}

private val cctvName = Regex("""CCTV-?(1[0-7]|[1-9])(\+|PLUS)?(综合|财经|综艺|中文国际|国际|体育赛事|体育|电影|国防军事|军事|电视剧|纪录|科教|戏曲|社会与法|新闻|少儿|音乐|奥林匹克|农业农村)?(HD|高清)?""")

private fun channelKey(name: String): String {
    val normalized = name.uppercase().replace(" ", "").replace('＋', '+')
        .removeSuffix("（亚洲）").removeSuffix("(亚洲)")
    val match = cctvName.matchEntire(normalized) ?: return name.trim()
    val plus = match.groupValues[2].isNotEmpty() || match.groupValues[3] == "体育赛事"
    return "CCTV-${match.groupValues[1]}" + if (plus) "+" else ""
}

internal class LiveChannelGuide(groups: List<LiveChannelGroup>) {
    val all: List<LiveStation>

    init {
        class Entry(val group: LiveChannelGroup, val name: String, val sources: LinkedHashMap<String, String> = linkedMapOf())
        val merged = linkedMapOf<Pair<LiveChannelGroup?, String>, Entry>()
        for (group in groups) for (ch in group.liveChannels.orEmpty()) {
            val name = ch.channelName.orEmpty().trim()
            if (name.isBlank() || ch.channelUrls.isNullOrEmpty()) continue
            val lock = group.takeUnless { it.groupPassword.isNullOrEmpty() }
            val entry = merged.getOrPut(lock to channelKey(name)) { Entry(group, name) }
            ch.channelUrls.forEachIndexed { i, url ->
                if (url.isNotBlank()) entry.sources.getOrPut(url) { ch.channelSourceNames?.getOrNull(i).orEmpty() }
            }
        }
        all = merged.values.filter { it.sources.isNotEmpty() }.mapIndexed { i, entry ->
            // 同台订阅直链在前，官网仍可用左右键切到。同名锁定组绝不并入公开线路。
            val lines = entry.sources.entries.sortedBy { it.key.startsWith("web+") }
            LiveStation(entry.group, LiveChannelItem().apply {
                channelName = entry.name
                channelNum = i + 1
                channelIndex = i
                channelUrls = lines.mapTo(arrayListOf()) { it.key }
                channelSourceNames = lines.mapIndexedTo(arrayListOf()) { idx, line -> line.value.ifBlank { "源${idx + 1}" } }
            })
        }
    }
    private val maxDigits = maxOf(4, all.size.toString().length)

    fun appendDigit(current: LiveNumberEntry?, digit: Int): LiveNumberEntry {
        val prefix = current?.digits.orEmpty().takeIf { it.length < maxDigits }.orEmpty()
        return LiveNumberEntry(prefix + digit)
    }

    /** 遥控器的「数字」键仅预备输入；0–9 可直接开始，不需要先按它。 */
    fun numberKey(code: Int, current: LiveNumberEntry?): LiveNumberEntry? = when (code) {
        KeyEvent.KEYCODE_TV_NUMBER_ENTRY, KeyEvent.KEYCODE_NUM -> LiveNumberEntry()
        else -> liveDigit(code)?.let { appendDigit(current, it) }
    }

    fun byNumber(digits: String): LiveStation? {
        val number = digits.toIntOrNull() ?: return null
        return all.getOrNull(number - 1)?.takeIf { it.number == number }
    }

    /** 只跳过未解锁频道；限播、加载失败均不参与过滤。 */
    fun step(current: LiveStation?, delta: Int, list: List<LiveStation>): LiveStation? {
        if (list.isEmpty()) return null
        val index = if (current == null) -1 else list.binarySearchBy(current.number) { it.number }
        if (index < 0) return if (delta > 0) list.first() else list.last()
        return list[(index + delta + list.size) % list.size]
    }
}

internal fun liveChannelStep(code: Int, reverseArrows: Boolean): Int? = when (code) {
    KeyEvent.KEYCODE_DPAD_UP -> if (reverseArrows) -1 else 1
    KeyEvent.KEYCODE_DPAD_DOWN -> if (reverseArrows) 1 else -1
    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> 1
    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> -1
    else -> null
}

internal enum class LiveInfoAction { CONFIRM_NUMBER, SHOW_INFO, OPEN_CHANNELS }

/** 仅在全屏处理；数字选台优先。已有频道详情（包括限播提示）时，确定直接进入台表。 */
internal fun liveInfoAction(code: Int, enteringNumber: Boolean, detailsVisible: Boolean): LiveInfoAction? = when (code) {
    KeyEvent.KEYCODE_INFO -> if (enteringNumber) null else LiveInfoAction.SHOW_INFO
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> when {
        enteringNumber -> LiveInfoAction.CONFIRM_NUMBER
        detailsVisible -> LiveInfoAction.OPEN_CHANNELS
        else -> LiveInfoAction.SHOW_INFO
    }
    else -> null
}

/** 每次按键生成一次新输入，用作超时任务的标识，空提示超时只收起、不换台。 */
internal class LiveNumberEntry(val digits: String = "") {
    val display = digits.ifEmpty { "---" }
    val timeoutMs = if (digits.isEmpty()) 3000L else 1800L
    fun backspace() = digits.dropLast(1).takeIf { it.isNotEmpty() }?.let(::LiveNumberEntry)
}

private fun liveDigit(code: Int): Int? = when (code) {
    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> code - KeyEvent.KEYCODE_0
    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> code - KeyEvent.KEYCODE_NUMPAD_0
    else -> null
}
