package com.quick.tvbox.player.compose

internal val HOLD_SPEEDS = listOf(2, 3, 4, 8)
internal val SEEK_STEPS = listOf(5, 10, 15, 30, 60)

internal enum class SeekDirection(val sign: Int, val label: String) {
    BACK(-1, "快退"), FORWARD(1, "快进");

    fun step(position: Long, seconds: Int, duration: Long): Long =
        (position + sign * seconds * 1000L).coerceIn(0L, duration)
}

/** 按单调时钟累计位移，不依赖解码、刷新率或遥控器重复事件。变速只影响下一段。 */
internal class SeekClock(
    private val direction: SeekDirection,
    private val duration: Long,
    position: Long,
    speed: Int,
    now: Long
) {
    var position = position
        private set
    var speed = speed
        private set
    private var last = now

    fun advance(now: Long, newSpeed: Int = speed): Long {
        // 暂停扫片不要因正好定位到 EOF 触发连播。
        position = (position + direction.sign * (now - last) * speed).coerceIn(0L, (duration - 1).coerceAtLeast(0))
        last = now
        speed = newSpeed
        return position
    }
}
