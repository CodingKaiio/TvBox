package com.quick.tvbox.player.engine

import java.util.Locale

/** 下标只在当前媒体的 Tracks 中有效，不写入持久化配置。 */
data class LiveVideoTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val width: Int,
    val height: Int,
    val bitrate: Int
) {
    internal val pixels: Long get() = if (width > 0 && height > 0) width.toLong() * height else 0L

    val label: String get() = listOfNotNull(
        if (pixels > 0) "$width × $height" else null,
        when {
            bitrate >= 1_000_000 -> String.format(Locale.ROOT, "%.2f Mbps", bitrate / 1_000_000.0)
            bitrate > 0 -> "${bitrate / 1000} kbps"
            else -> null
        }
    ).joinToString(" · ").ifEmpty { "视频轨道 ${groupIndex + 1}-${trackIndex + 1}" }
}

data class LiveQuality(
    val preferHighest: Boolean,
    val tracks: List<LiveVideoTrack> = emptyList(),
    val fixed: LiveVideoTrack? = null
) {
    // 先比较实际像素，同尺寸再比较码率；不把播放器的自适应候选误当作正在解码的分辨率。
    fun withTracks(supported: List<LiveVideoTrack>): LiveQuality {
        val sorted = supported.sortedWith(compareByDescending<LiveVideoTrack> { it.pixels }.thenByDescending { it.bitrate })
            .distinctBy { it.label }
        return copy(tracks = sorted, fixed = fixed?.takeIf { it in sorted && sorted.size > 1 })
    }

    val overrideTrack: LiveVideoTrack? get() = fixed ?: tracks.firstOrNull()?.takeIf {
        preferHighest && tracks.size > 1 && (it.pixels > 0 || it.bitrate > 0)
    }
    val modeName: String get() = when {
        fixed != null -> if (fixed.pixels > 0) "${fixed.width} × ${fixed.height}" else "手动"
        preferHighest -> "最高优先"
        else -> "自动"
    }
}
