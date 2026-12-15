package com.quick.tvbox.player.engine

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.quick.tvbox.base.App

/**
 * 基于 AndroidX Media3 MediaSessionService 的后台媒体播放服务：
 * 自动托管系统媒体通知栏、锁屏播控、蓝牙耳机媒体按键及 Android 14~17 FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK 合规生命周期。
 */
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayerEngine.getShared(this).getOrCreatePlayer()
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionBuilder = MediaSession.Builder(this, player)
        if (launchIntent != null) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            sessionBuilder.setSessionActivity(pendingIntent)
        }
        mediaSession = sessionBuilder.build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    companion object {
        @JvmStatic
        fun startIfNeeded() {
            val ctx = App.getInstance()
            try {
                ctx.startService(Intent(ctx, PlaybackService::class.java))
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun stopIfRunning() {
            val ctx = App.getInstance()
            try {
                ctx.stopService(Intent(ctx, PlaybackService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
