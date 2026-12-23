package com.quick.tvbox.viewmodel

import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.R
import com.quick.tvbox.api.ApiConfig
import com.quick.tvbox.api.ClanAddress
import com.quick.tvbox.api.SubscriptionLoader
import com.quick.tvbox.base.App
import com.quick.tvbox.bean.SourceBean
import com.quick.tvbox.event.AppEvent
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.util.HawkConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.SocketTimeoutException

/** 由导航宿主持有一次。设置页和首页不会分别消费同一个换源请求。 */
class SubscriptionViewModel : ViewModel() {
    enum class Dialog { NONE, EDIT, HISTORY, PROGRESS }

    var config by mutableStateOf(ApiConfig.get())
        private set
    var home by mutableStateOf(config.homeSourceBean)
        private set
    var dialog by mutableStateOf(Dialog.NONE)
        private set
    var draft by mutableStateOf("")
        private set
    var progress by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var startupError by mutableStateOf<String?>(null)
        private set
    private val startInLive = Hawk.get(HawkConfig.HOME_DEFAULT_SHOW, false)
    private val hasLiveSubscription = Hawk.get(HawkConfig.LIVE_URL, "").isNotBlank()
    var autoEnterLive by mutableStateOf(startInLive && (hasLiveSubscription || config.loadedApiUrl.isNotEmpty() || address.isBlank()))
    private var loader: SubscriptionLoader? = null
    private var job: Job? = null

    val address: String get() = config.loadedApiUrl.ifEmpty {
        Hawk.get(HawkConfig.API_URL, App.getRes().getString(R.string.app_source)).trim()
    }

    init {
        if (config.loadedApiUrl.isEmpty() && address.isNotBlank()) load(address, startup = true)
    }

    fun selectSite(site: SourceBean) {
        config.setSourceBean(site)
        home = site
    }

    fun updateDraft(value: String) {
        draft = value
        error = null
    }

    fun edit(history: Boolean = false) {
        if (dialog == Dialog.NONE) {
            draft = address
            error = null
        }
        dialog = if (history) Dialog.HISTORY else Dialog.EDIT
    }

    fun dismiss() {
        if (dialog == Dialog.PROGRESS) {
            job?.cancel()
            loader?.cancel()
            progress = null
            dialog = Dialog.EDIT
        } else {
            dialog = Dialog.NONE
        }
    }

    fun load(input: String, startup: Boolean = false) {
        val url = input.trim()
        if (url.isBlank()) {
            error = "请输入订阅地址或选择本地文件"
            return
        }
        job?.cancel()
        loader?.cancel()
        val request = SubscriptionLoader()
        loader = request
        if (!startup) {
            draft = url
            dialog = Dialog.PROGRESS
        }
        error = null
        progress = if (url.startsWith("content://") || ClanAddress.isLocal(url)) "正在读取本地订阅" else "正在加载订阅配置"
        job = viewModelScope.launch {
            try {
                val candidate = request.load(url, startup) { progress = "正在加载站点引擎" }
                candidate.activate()
                config = candidate
                home = candidate.homeSourceBean
                startupError = null
                if (!startup) {
                    Hawk.put(HawkConfig.API_URL, url)
                    val history = Hawk.get<ArrayList<String>>(HawkConfig.API_HISTORY, arrayListOf())
                    Hawk.put(HawkConfig.API_HISTORY, ArrayList((listOf(url) + history).distinct().take(20)))
                    dialog = Dialog.NONE
                }
                AppEventBus.post(AppEvent.WallpaperChanged())
                if (!startup || request.warning != null) {
                    val count = candidate.sourceBeanList.count { it.hide == 0 }
                    Toast.makeText(App.getInstance(), request.warning ?: "已加载 $count 个站点 · ${home.name}", Toast.LENGTH_SHORT).show()
                }
                // 独立直播订阅无需等待点播启动，更不能在点播返回时第二次抢走界面。
                if (startup && !hasLiveSubscription && startInLive) autoEnterLive = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val message = when (e) {
                    is SubscriptionLoader.Failure -> e.message
                    is SocketTimeoutException -> "加载超时，请检查网络后重试"
                    is SecurityException, is java.io.FileNotFoundException -> "文件不可读，请重新选择或检查授权"
                    is IllegalArgumentException -> "订阅或站点引擎地址格式不正确"
                    else -> "加载失败，请检查地址和网络连接"
                }
                if (startup) startupError = message else {
                    error = message
                    dialog = Dialog.EDIT
                }
            } finally {
                if (loader === request) {
                    progress = null
                    loader = null
                }
            }
        }
    }

    override fun onCleared() {
        loader?.cancel()
    }
}
