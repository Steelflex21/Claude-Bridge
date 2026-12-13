package com.claudebridge

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import fi.iki.elonen.NanoHTTPD

/** Foreground service that keeps the local API server alive. */
class AgentService : Service() {

    companion object {
        @Volatile var server: ApiServer? = null
        @Volatile var lastError: String? = null

        val running: Boolean get() = server?.isAlive == true

        fun start(c: Context) {
            c.startForegroundService(Intent(c, AgentService::class.java))
        }

        fun restart(c: Context) {
            c.startForegroundService(Intent(c, AgentService::class.java).setAction("restart"))
        }

        fun stop(c: Context) {
            c.startForegroundService(Intent(c, AgentService::class.java).setAction("stop"))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        goForeground("Starting…")
        when (intent?.action) {
            "stop" -> {
                stopServer()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            "restart" -> {
                stopServer()
                startServer()
            }
            else -> if (server?.isAlive != true) startServer()
        }
        val text = if (running) "Listening on port ${Prefs.port}" else "Server error: ${lastError ?: "unknown"}"
        getSystemService(NotificationManager::class.java)
            .notify(1, Notifier.serviceNotification(this, text))
        return START_STICKY
    }

    private fun goForeground(text: String) {
        val n = Notifier.serviceNotification(this, text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    private fun startServer() {
        try {
            val host = if (Prefs.lanAccess) "0.0.0.0" else "127.0.0.1"
            val s = ApiServer(applicationContext, host, Prefs.port)
            s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
            server = s
            lastError = null
            EventLog.add("Server listening on $host:${Prefs.port}")
        } catch (e: Exception) {
            lastError = e.message
            EventLog.add("Server failed to start: ${e.message}")
        }
    }

    private fun stopServer() {
        try {
            server?.stop()
        } catch (_: Exception) {
        }
        server = null
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }
}
