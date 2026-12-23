package dev.phonepilot.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon

/** Runs during voice mode only. Android needs it, and its notification, to allow the microphone while other apps are open. */
class VoiceService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_OFF) {
            pilot.stopVoice(closeApp = true)
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.voice_mode), NotificationManager.IMPORTANCE_LOW),
        )
        val off = PendingIntent.getService(this, 0, Intent(this, VoiceService::class.java).setAction(ACTION_OFF), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.voice_on))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_close), getString(R.string.voice_stop), off).build())
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        pilot.voice.value = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        pilot.voice.value = false
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "voice"
        const val ACTION_OFF = "off"
    }
}
