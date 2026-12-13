package com.claudebridge

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

class BridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Agent.init(this)
        Notifier.createChannels(this)
    }
}

object Notifier {
    const val CH_SERVICE = "service"
    const val CH_RESULT = "results"

    fun createChannels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Server running", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_RESULT, "Task results", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun serviceNotification(c: Context, text: String): Notification {
        val pi = PendingIntent.getActivity(
            c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(c, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Claude Bridge")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    /** Posts a finished background task's answer; the Even app can mirror it to the glasses. */
    fun result(c: Context, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val n = Notification.Builder(c, CH_RESULT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Claude")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        c.getSystemService(NotificationManager::class.java)
            .notify(1000 + (System.currentTimeMillis() % 100000).toInt(), n)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Prefs.init(context)
        if (Prefs.autostart) {
            try {
                AgentService.start(context)
            } catch (e: Exception) {
                EventLog.add("Autostart failed: ${e.message}")
            }
        }
    }
}
