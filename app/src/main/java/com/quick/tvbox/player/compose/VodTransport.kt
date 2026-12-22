package com.quick.tvbox.player.compose

import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.util.HawkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 一次媒体装载共用一个控制状态。切集、重试后旧按键和触摸回调不能影响新媒体。 */
internal class VodTransport(
    val engine: ExoPlayerEngine,
    private val generation: Long,
    private val scope: CoroutineScope
) {
    private val current get() = engine.uiState.value.mediaGeneration == generation
    val canSeek get() = current && engine.uiState.value.isPrepared &&
        engine.getDuration() > 0 && engine.playerOrNull?.isCurrentMediaItemSeekable == true

    var step by mutableIntStateOf(Hawk.get(HawkConfig.PLAY_TIME_STEP, 10).takeIf { it in SEEK_STEPS } ?: 10)
        private set
    var holdSpeed by mutableIntStateOf(Hawk.get(HawkConfig.PLAY_HOLD_SPEED, 2).takeIf { it in HOLD_SPEEDS } ?: 2)
        private set
    var visible by mutableStateOf(true)
    var touchLocked by mutableStateOf(false)
    var interaction by mutableIntStateOf(0)
        private set
    var draggingVideo by mutableStateOf(false)
    var scrubPosition by mutableStateOf<Long?>(null)
    var direction by mutableStateOf<SeekDirection?>(null)
        private set
    var lastJump by mutableStateOf<SeekDirection?>(null)
        private set
    var rate by mutableIntStateOf(holdSpeed)
        private set
    var target by mutableLongStateOf(0L)
        private set

    private var clock: SeekClock? = null
    private var resume = false
    private var ticker: Job? = null
    private var flash: Job? = null
    private var keyTimer: Job? = null
    private var pressedKey: Int? = null

    fun show() {
        interaction++
        visible = true
    }

    fun toggle() {
        if (current && direction == null) {
            engine.togglePlayPause()
            show()
        }
    }

    fun selectStep(value: Int) {
        step = value
        Hawk.put(HawkConfig.PLAY_TIME_STEP, value)
    }

    fun selectSpeed(value: Int) {
        holdSpeed = value
        Hawk.put(HawkConfig.PLAY_HOLD_SPEED, value)
    }

    fun jump(side: SeekDirection) {
        if (canSeek && direction == null && scrubPosition == null) {
            engine.seekTo(side.step(engine.getCurrentPosition(), step, engine.getDuration()))
            flash?.cancel()
            lastJump = side
            flash = scope.launch {
                delay(420)
                lastJump = null
            }
            show()
        }
    }

    fun begin(side: SeekDirection): Boolean {
        if (!canSeek || direction != null || scrubPosition != null || draggingVideo) return false
        direction = side
        rate = holdSpeed
        target = engine.getCurrentPosition()
        show()
        // 正向播放直接变速。Media3 不支持负倍速，反向及已暂停的视频按绝对时间抽帧预览。
        val playing = engine.playerOrNull?.playWhenReady == true && !engine.uiState.value.isEnded
        if (side == SeekDirection.FORWARD && playing) {
            engine.setTempSpeedBoost(true, rate)
        } else {
            resume = playing
            if (playing) engine.pause()
            clock = SeekClock(side, engine.getDuration(), target, rate, SystemClock.uptimeMillis())
        }
        ticker = scope.launch {
            var lastPreview = SystemClock.uptimeMillis()
            while (isActive && current) {
                delay(60)
                if (!current) break
                val now = SystemClock.uptimeMillis()
                target = clock?.advance(now) ?: engine.getCurrentPosition()
                // 网络媒体上一帧尚未就绪时只更新游标，避免重复打断缓冲。
                if (clock != null && now - lastPreview >= 360 && !engine.uiState.value.isBuffering &&
                    target != engine.getCurrentPosition()) {
                    engine.seekTo(target)
                    lastPreview = now
                }
            }
        }
        return true
    }

    fun changeRate(index: Int) {
        val value = HOLD_SPEEDS[index.coerceIn(HOLD_SPEEDS.indices)]
        if (!current || direction == null || rate == value) return
        rate = value
        val scan = clock
        if (scan == null) engine.setTempSpeedBoost(true, value) else scan.advance(SystemClock.uptimeMillis(), value)
    }

    fun finish(commit: Boolean = false) {
        keyTimer?.cancel()
        pressedKey = null
        if (direction == null) return
        ticker?.cancel()
        if (current) {
            val scan = clock
            if (scan == null) {
                engine.setTempSpeedBoost(false)
            } else {
                if (commit && canSeek) engine.seekTo(scan.advance(SystemClock.uptimeMillis()))
                if (resume) engine.play()
            }
        }
        direction = null
        clock = null
        resume = false
        show()
    }

    /** 短按在抬起时只跳一次；长按由计时器触发，不依赖不同遥控器的 repeatCount 频率。 */
    fun seekKey(event: KeyEvent, side: SeekDirection) {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (pressedKey != null || direction != null || event.repeatCount > 0) return
            pressedKey = event.keyCode
            show()
            keyTimer = scope.launch {
                delay(ViewConfiguration.getLongPressTimeout().toLong())
                begin(side)
            }
        } else if (event.action == KeyEvent.ACTION_UP && pressedKey == event.keyCode) {
            if (!event.isCanceled && direction == null) jump(side)
            finish(commit = !event.isCanceled)
        }
    }
}

/** 长按前让手势检测器正常处理点击、双击与拖动；长按后优先接管移动及抬起，避免额外跳转。 */
internal fun Modifier.scanOnHold(transport: VodTransport, side: SeekDirection? = null) =
    pointerInput(transport, side) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val direction = side ?: if (down.position.x < size.width / 2f) SeekDirection.BACK else SeekDirection.FORWARD
            if (!transport.begin(direction)) return@awaitEachGesture
            val startIndex = HOLD_SPEEDS.indexOf(transport.holdSpeed)
            var released = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.singleOrNull()?.takeIf { it.id == hold.id } ?: break
                    released = pointer.changedToUp()
                    pointer.consume()
                    if (!pointer.pressed) break
                    val steps = ((hold.position.y - pointer.position.y) / 32.dp.toPx()).roundToInt()
                    transport.changeRate(startIndex + steps)
                }
            } finally {
                transport.finish(commit = released)
            }
        }
    }
