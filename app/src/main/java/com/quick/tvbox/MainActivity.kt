package com.quick.tvbox

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import com.orhanobut.hawk.Hawk
import com.quick.tvbox.base.App
import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.ServerEvent
import com.quick.tvbox.player.engine.ExoPlayerEngine
import com.quick.tvbox.player.engine.PlaybackService
import com.quick.tvbox.server.ControlManager
import com.quick.tvbox.ui.compose.navigation.AppNavHost
import com.quick.tvbox.ui.compose.navigation.AppRoutes
import com.quick.tvbox.ui.compose.navigation.NavSessionStore
import com.quick.tvbox.ui.compose.theme.TvBoxTheme
import com.quick.tvbox.util.HawkConfig

/**
 * 全应用唯一单 Activity 宿主（Single Activity + Jetpack Compose Navigation）：
 * - 启动并托管局域网双 NanoHTTPD 服务（9978 远控代理 + 12345 快捷投屏）；
 * - 完整适配 Android 17 (targetSdk 37) Edge-to-Edge 沉浸式全屏、异形屏刘海区、ACCESS_LOCAL_NETWORK 局域网权限；
 * - 统一接管外部广播（SearchReceiver / DetailReceiver）、外部视频 VIEW Intent 及退后台画中画 (PiP) / MediaSessionService 后台音频播放。
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_NAV_TARGET = "extra_nav_target"
        const val TARGET_SEARCH = "search"
        const val TARGET_DETAIL = "detail"
        const val TARGET_DOWNLOADS = "downloads"

        // 恢复存档重建任务栈时，新 Activity 可能先 onCreate，旧实例随后才 onDestroy。
        // 只保存标记而不持有 Activity；旧实例不能停掉新首页的共享播放器和本地代理。
        private var resourceOwner: Any? = null

        fun setLandscapeFullscreen(activity: Activity?, landscapeFullscreen: Boolean) {
            val act = activity ?: return
            if (!BuildConfig.IS_MOBILE) {
                if (act is MainActivity) act.applySystemBarsMode(immersiveHidden = true)
                return
            }
            val desiredOrientation = if (landscapeFullscreen) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            if (act.requestedOrientation != desiredOrientation) {
                act.requestedOrientation = desiredOrientation
            }
            if (act is MainActivity) {
                act.isMobileLandscapeVideo = landscapeFullscreen
                act.applySystemBarsMode(immersiveHidden = landscapeFullscreen)
            }
        }
    }

    private var navControllerRef: NavHostController? = null
    private var isMobileLandscapeVideo: Boolean = false
    private val resourceToken = Any()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        resourceOwner = resourceToken
        applySystemBarsMode(immersiveHidden = !BuildConfig.IS_MOBILE || isMobileLandscapeVideo)
        requestAndroid17LocalNetworkPermissionIfNeeded()

        // 启动双局域网 HTTP 服务
        ControlManager.get().startServer()
        App.startWebserver()

        setContent {
            val navController = rememberNavController()
            navControllerRef = navController
            TvBoxTheme {
                AppNavHost(navController = navController)
            }
        }

        window.decorView.post {
            handleIncomingIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        applySystemBarsMode(immersiveHidden = !BuildConfig.IS_MOBILE || isMobileLandscapeVideo)
        PlaybackService.stopIfRunning()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val engine = ExoPlayerEngine.getShared(this)
        if (!engine.uiState.value.isPlaying) return

        when (Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0)) {
            1 -> {
                // 后台音频服务继续播放
                PlaybackService.startIfNeeded()
            }
            2 -> {
                // 自动进入画中画模式
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        val params = PictureInPictureParams.Builder()
                            .setAspectRatio(Rational(16, 9))
                            .build()
                        enterPictureInPictureMode(params)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (resourceOwner !== resourceToken) return
        val isPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        val allowBg = Hawk.get(HawkConfig.BACKGROUND_PLAY_TYPE, 0) == 1
        if (!isPip && !allowBg) {
            ExoPlayerEngine.getShared(this).pause()
        }
    }

    override fun onDestroy() {
        if (isFinishing && resourceOwner === resourceToken) {
            resourceOwner = null
            PlaybackService.stopIfRunning()
            ExoPlayerEngine.getShared(this).release()
            ControlManager.get().stopServer()
        }
        super.onDestroy()
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return
        val nav = navControllerRef ?: return

        when (incoming.getStringExtra(EXTRA_NAV_TARGET)) {
            TARGET_SEARCH -> {
                val title = incoming.getStringExtra("title").orEmpty()
                val curRoute = nav.currentDestination?.route.orEmpty()
                if (curRoute.startsWith("search")) {
                    AppEventBus.postServer(ServerEvent.SERVER_SEARCH, title)
                } else {
                    nav.navigate(AppRoutes.search(title)) { launchSingleTop = true }
                }
                return
            }
            TARGET_DETAIL -> {
                val id = incoming.getStringExtra("id").orEmpty()
                val sk = incoming.getStringExtra("sourceKey").orEmpty()
                if (id.isNotEmpty()) {
                    nav.navigate(AppRoutes.detail(sk, id))
                }
                return
            }
            TARGET_DOWNLOADS -> {
                nav.navigate(AppRoutes.DOWNLOADS) { launchSingleTop = true }
                return
            }
        }

        // 支持外部文件管理器/浏览器通过 ACTION_VIEW 直接调用 TVBox 播放视频流
        if (incoming.action == Intent.ACTION_VIEW && incoming.data != null) {
            val uriStr = incoming.data.toString()
            if (uriStr.isNotEmpty()) {
                NavSessionStore.prepareDirectPlay(url = uriStr, title = "外部视频播放")
                nav.navigate(AppRoutes.VOD_PLAY) { launchSingleTop = true }
            }
        }
    }

    internal fun applySystemBarsMode(immersiveHidden: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (immersiveHidden) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun requestAndroid17LocalNetworkPermissionIfNeeded() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT >= 36) {
            val lanPerm = "android.permission.ACCESS_LOCAL_NETWORK"
            if (ContextCompat.checkSelfPermission(this, lanPerm) != PackageManager.PERMISSION_GRANTED) {
                perms.add(lanPerm)
            }
        }
        if (perms.isNotEmpty()) {
            try {
                ActivityCompat.requestPermissions(this, perms.toTypedArray(), 1001)
            } catch (_: Throwable) {
            }
        }
    }
}
