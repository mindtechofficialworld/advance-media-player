package com.mindtechofficialworld.advancemediaplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.support.v4.media.session.MediaSessionCompat
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle

class MediaPlaybackService : Service() {

    companion object {
        const val CHANNEL_ID = "amp_playback_channel"
        const val NOTIF_ID = 1001
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_PLAYING = "extra_playing"

        const val ACTION_PREV = "com.mindtechofficialworld.advancemediaplayer.ACTION_PREV"
        const val ACTION_PLAY_PAUSE = "com.mindtechofficialworld.advancemediaplayer.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "com.mindtechofficialworld.advancemediaplayer.ACTION_NEXT"
        const val ACTION_CLOSE = "com.mindtechofficialworld.advancemediaplayer.ACTION_CLOSE"

        var onServiceAction: ((Int) -> Unit)? = null

        fun startOrUpdate(context: Context, title: String, isPlaying: Boolean) {
            val intent = Intent(context, MediaPlaybackService::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_PLAYING, isPlaying)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stopService(context: Context) {
            runCatching {
                context.stopService(Intent(context, MediaPlaybackService::class.java))
            }
        }
    }

    private var compatSession: MediaSessionCompat? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        compatSession = MediaSessionCompat(this, "AdvanceMediaPlayerNotif").apply {
            isActive = true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        compatSession?.release()
        compatSession = null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PREV -> sendMediaKeyBroadcast(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            ACTION_PLAY_PAUSE -> sendMediaKeyBroadcast(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            ACTION_NEXT -> sendMediaKeyBroadcast(KeyEvent.KEYCODE_MEDIA_NEXT)
            ACTION_CLOSE -> {
                sendMediaKeyBroadcast(KeyEvent.KEYCODE_MEDIA_STOP)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Advance Media Player"
        val isPlaying = intent?.getBooleanExtra(EXTRA_PLAYING, false) ?: false
        val notif = buildNotification(title, isPlaying)
        runCatching {
            startForeground(NOTIF_ID, notif)
        }
        return START_STICKY
    }

    private fun sendMediaKeyBroadcast(keyCode: Int) {
        onServiceAction?.invoke(keyCode)
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            setPackage(packageName)
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        }
        sendBroadcast(intent)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Media Playback",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Background playback controls"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun servicePendingIntent(action: String, reqCode: Int): PendingIntent {
        val i = Intent(this, MediaPlaybackService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this, reqCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(title: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val ppIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val ppLabel = if (isPlaying) "Pause" else "Play"

        val style = MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        compatSession?.sessionToken?.let { style.setMediaSession(it) }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(if (isPlaying) "Playing in background" else "Paused")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(isPlaying)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Previous", servicePendingIntent(ACTION_PREV, 1))
            .addAction(ppIcon, ppLabel, servicePendingIntent(ACTION_PLAY_PAUSE, 2))
            .addAction(android.R.drawable.ic_media_next, "Next", servicePendingIntent(ACTION_NEXT, 3))
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", servicePendingIntent(ACTION_CLOSE, 4))
            .setStyle(style)
            .build()
    }
}
