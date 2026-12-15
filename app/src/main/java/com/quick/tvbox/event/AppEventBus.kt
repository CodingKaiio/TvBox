package com.quick.tvbox.event

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

sealed interface AppEvent {
    data class Refresh(val type: Int, val obj: Any? = null) : AppEvent
    data class Server(val type: Int, val obj: Any? = null) : AppEvent
    data class RemoteInput(val text: String) : AppEvent
    data class LogMsg(val text: String) : AppEvent
    data class HistoryState(val type: Int) : AppEvent
    data class TopState(val type: Int) : AppEvent
    data class ThemeChanged(val themeIndex: Int) : AppEvent
    data class WallpaperChanged(val timestamp: Long = System.currentTimeMillis()) : AppEvent
    data class LocaleChanged(val localeIndex: Int) : AppEvent
}

object AppEventBus {
    private val _events = MutableSharedFlow<AppEvent>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events: SharedFlow<AppEvent> = _events.asSharedFlow()

    @JvmStatic
    fun post(event: AppEvent) {
        _events.tryEmit(event)
    }

    @JvmStatic
    @JvmOverloads
    fun postRefresh(type: Int, obj: Any? = null) {
        _events.tryEmit(AppEvent.Refresh(type, obj))
    }

    @JvmStatic
    @JvmOverloads
    fun postServer(type: Int, obj: Any? = null) {
        _events.tryEmit(AppEvent.Server(type, obj))
    }

    @JvmStatic
    fun postInput(text: String?) {
        if (!text.isNullOrEmpty()) {
            _events.tryEmit(AppEvent.RemoteInput(text))
        }
    }

    @JvmStatic
    fun postLog(text: String?) {
        if (!text.isNullOrEmpty()) {
            _events.tryEmit(AppEvent.LogMsg(text))
        }
    }
}
