package com.linkinlt.tubelite

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * Nghe nền: giữ YouTube Lite chạy khi thoát ra màn hình chính / tắt màn hình.
 * Hiện thông báo có nút Trước / Phát-Dừng / Tiếp / Đóng, nhận phím tai nghe / màn hình khoá.
 * Trình phát vẫn nằm trong PlayerActivity; dịch vụ này chỉ giữ app sống + điều khiển qua [Ctl].
 */
class PlaybackService : Service() {

    /** PlayerActivity đăng ký vào đây để thông báo điều khiển được trình phát. */
    interface Controller {
        val npTitle: String
        val npSub: String
        val npPlaying: Boolean
        fun togglePlay()
        fun next()
        fun prev()
        fun stopAll()
    }

    object Ctl {
        @Volatile var controller: Controller? = null
    }

    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "TubeLite").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { Ctl.controller?.let { if (!it.npPlaying) it.togglePlay() }; refresh() }
                override fun onPause() { Ctl.controller?.let { if (it.npPlaying) it.togglePlay() }; refresh() }
                override fun onSkipToNext() { Ctl.controller?.next() }
                override fun onSkipToPrevious() { Ctl.controller?.prev() }
                override fun onStop() { Ctl.controller?.stopAll() }
            })
            @Suppress("DEPRECATION")
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACT_TOGGLE -> Ctl.controller?.togglePlay()
            ACT_NEXT -> Ctl.controller?.next()
            ACT_PREV -> Ctl.controller?.prev()
            ACT_STOP -> { Ctl.controller?.stopAll(); stopSelfNow(); return START_NOT_STICKY }
        }
        if (Ctl.controller == null) { stopSelfNow(); return START_NOT_STICKY }
        val n = build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
        updateSession()
        return START_NOT_STICKY
    }

    private fun stopSelfNow() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    private fun refresh() {
        if (Ctl.controller == null) return
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build())
        updateSession()
    }

    private fun updateSession() {
        val c = Ctl.controller ?: return
        val s = session ?: return
        val state = if (c.npPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build())
        s.setMetadata(android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, c.npTitle)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, c.npSub)
            .build())
    }

    private fun pi(action: String, code: Int): PendingIntent {
        val i = Intent(this, PlaybackService::class.java).setAction(action)
        val f = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(this, code, i, f)
        else PendingIntent.getService(this, code, i, f)
    }

    @Suppress("DEPRECATION")
    private fun build(): Notification {
        val c = Ctl.controller
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(NotificationChannel(CH, "Nghe nền", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                })
            }
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else Notification.Builder(this)
        val open = Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(this, 9, open,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val playing = c?.npPlaying == true
        b.setSmallIcon(R.drawable.ic_bg)
            .setContentTitle(c?.npTitle ?: "YouTube Lite")
            .setContentText(c?.npSub ?: "")
            .setContentIntent(openPi)
            .setOngoing(playing)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(Notification.Action(R.drawable.ic_prev, "Trước", pi(ACT_PREV, 1)))
            .addAction(Notification.Action(if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                if (playing) "Tạm dừng" else "Phát", pi(ACT_TOGGLE, 2)))
            .addAction(Notification.Action(R.drawable.ic_next, "Tiếp", pi(ACT_NEXT, 3)))
            .addAction(Notification.Action(R.drawable.ic_close, "Đóng", pi(ACT_STOP, 4)))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1, 2))
        return b.build()
    }

    companion object {
        private const val ID = 7301
        private const val CH = "tubelite_bg"
        const val ACT_TOGGLE = "tl.toggle"
        const val ACT_NEXT = "tl.next"
        const val ACT_PREV = "tl.prev"
        const val ACT_STOP = "tl.stop"
        const val ACT_SHOW = "tl.show"

        /** Bật / cập nhật thông báo nghe nền. */
        fun show(ctx: Context) {
            val i = Intent(ctx, PlaybackService::class.java).setAction(ACT_SHOW)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) {
            }
        }

        fun hide(ctx: Context) {
            try { ctx.stopService(Intent(ctx, PlaybackService::class.java)) } catch (_: Exception) {}
        }
    }
}
