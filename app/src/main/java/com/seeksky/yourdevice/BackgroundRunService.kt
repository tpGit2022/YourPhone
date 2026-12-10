package com.seeksky.yourdevice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit

class BackgroundRunService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val preferences = preferences(this)
        if (intent?.action == ACTION_STOP) {
            preferences.edit { putBoolean(ENABLED, false) }
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        // Fulfill the foreground start even if a stop request was queued before this callback.
        startForeground(NOTIFICATION_ID, buildNotification())
        if (intent?.action == ACTION_ENABLE) {
            preferences.edit { putBoolean(ENABLED, true) }
        }
        if (preferences.getBoolean(ENABLED, false)) return START_STICKY

        stopSelfResult(startId)
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "后台运行", NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openAction = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
        val stop = Intent(this, BackgroundRunService::class.java).setAction(ACTION_STOP)
        val stopAction = PendingIntent.getService(this, 0, stop, PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_yourdevice)
            .setContentTitle("YourDevice 正在后台运行")
            .setContentIntent(openAction)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true)
            .addAction(0, "停止", stopAction)
            .build()
    }

    companion object {
        internal const val CHANNEL = "background_run"
        internal const val ENABLED = "enabled"
        private const val NOTIFICATION_ID = 205
        private const val TAG = "BackgroundRunService"
        private const val ACTION_ENABLE = "com.seeksky.yourdevice.background.ENABLE"
        private const val ACTION_STOP = "com.seeksky.yourdevice.background.STOP"

        internal fun preferences(context: Context) = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE)

        internal fun canShowNotification(context: Context): Boolean =
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                context.getSystemService(NotificationManager::class.java)
                    .getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

        internal fun restore(context: Context) {
            if (preferences(context).getBoolean(ENABLED, false)) start(context)
        }

        internal fun setEnabled(context: Context, enabled: Boolean) {
            if (enabled) {
                start(context, ACTION_ENABLE)
            } else {
                val intent = Intent(context, BackgroundRunService::class.java).setAction(ACTION_STOP)
                context.startService(intent)
            }
        }

        private fun start(context: Context, action: String? = null) {
            val intent = Intent(context, BackgroundRunService::class.java).setAction(action)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (error: IllegalStateException) {
                showStartFailure(context, error)
            } catch (error: SecurityException) {
                showStartFailure(context, error)
            }
        }

        private fun showStartFailure(context: Context, error: RuntimeException) {
            Log.w(TAG, "Could not start background operation", error)
            Toast.makeText(context, "无法启动后台运行", Toast.LENGTH_SHORT).show()
        }
    }
}
