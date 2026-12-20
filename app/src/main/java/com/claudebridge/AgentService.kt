package com.claudebridge

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flighthud.companion.FlightHudEngine
import fi.iki.elonen.NanoHTTPD
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

/** Foreground service that owns the local server. Start, stop and restart all go through here. */
class AgentService : Service() {

    enum class State { STOPPED, STARTING, RUNNING, STOPPING, ERROR }

    companion object {
        @Volatile var state = State.STOPPED
            private set
        @Volatile var lastError: String? = null
            private set
        @Volatile var startedAt = 0L
            private set
        @Volatile var activePort = 8787
            private set
        @Volatile private var activeLan = false
        @Volatile private var instance: AgentService? = null
        @Volatile private var server: ApiServer? = null
        private val ctl = Executors.newSingleThreadExecutor()

        /** Set by the visible screen so it updates the moment anything changes. */
        @Volatile var onChange: (() -> Unit)? = null

        /** True when a saved setting only takes effect after a restart. */
        val needsRestart: Boolean
            get() = state == State.RUNNING && (Prefs.port != activePort || Prefs.lanAccess != activeLan)

        fun start(c: Context) = send(c, "start")
        fun restart(c: Context) = send(c, "restart")

        fun stop(c: Context) {
            Prefs.serverOn = false
            val s = instance
            if (s != null) s.shutDown() else set(State.STOPPED)
        }

        fun refreshNotification() {
            instance?.updateNotification()
            onChange?.invoke()
        }

        private fun send(c: Context, action: String) {
            Prefs.serverOn = true
            try {
                c.startForegroundService(Intent(c, AgentService::class.java).setAction(action))
            } catch (e: Exception) {
                lastError = "Android wouldn't start the service: ${e.message}"
                EventLog.add(lastError!!)
                set(State.ERROR)
            }
        }

        private fun set(s: State) {
            state = s
            onChange?.invoke()
        }

        private fun close() {
            Relay.stop()
            try { server?.shutDown() } catch (_: Exception) {}
            server = null
        }

        /** Asks the server over its real port, rather than trusting a flag. */
        private fun answers(port: Int): Boolean {
            repeat(10) {
                try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", port), 1000)
                        s.soTimeout = 2000
                        s.getOutputStream().write("GET /health HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray())
                        if (s.getInputStream().bufferedReader().readText().contains("claude-bridge-ok")) return true
                    }
                } catch (_: Exception) {
                }
                Thread.sleep(200)
            }
            return false
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Prefs.init(this)
        instance = this
        goForeground()
        if (intent?.action != "stop") startFlightHud()
        when (intent?.action) {
            "stop" -> stop(this)
            "next_model" -> Agent.switchModel(Prefs.model.next())
            "restart" -> {
                Agent.cancel()
                ctl.execute {
                    set(State.STOPPING)
                    close()
                    open()
                }
            }
            else -> ctl.execute { if (state != State.RUNNING || server?.isAlive != true) { close(); open() } }
        }
        return if (Prefs.serverOn) START_STICKY else START_NOT_STICKY
    }

    /** Flight HUD (flights + transit for the glasses) rides along in this service on its own port. */
    private fun startFlightHud() {
        try {
            FlightHudEngine.get(this).start()
        } catch (e: Exception) {
            EventLog.add("Flight HUD couldn't start: ${e.message}")
        }
    }

    private fun open() {
        if (!Prefs.serverOn) return
        set(State.STARTING)
        val port = Prefs.port
        val lan = Prefs.lanAccess
        try {
            server = bind(if (lan) "0.0.0.0" else "127.0.0.1", port)
            if (!answers(port)) throw Exception("it started but isn't answering on port $port")
            activePort = port
            activeLan = lan
            startedAt = System.currentTimeMillis()
            lastError = null
            Relay.start(applicationContext)
            EventLog.add("Server started on port $port")
            set(State.RUNNING)
        } catch (e: Exception) {
            close()
            val m = e.message.orEmpty()
            lastError = if (m.contains("EADDRINUSE") || m.contains("in use")) "Port $port is used by another app. Change the port, then press Restart." else m
            EventLog.add("Server failed to start: $m")
            set(State.ERROR)
        }
        updateNotification()
    }

    /** Right after a stop, the system can hold on to the port for a moment, so keep trying for about 6 seconds. */
    private fun bind(host: String, port: Int): ApiServer {
        var tries = 0
        while (true) {
            val s = ApiServer(applicationContext, host, port)
            try {
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                return s
            } catch (e: java.io.IOException) {
                try { s.shutDown() } catch (_: Exception) {}
                if (++tries >= 20 || !Prefs.serverOn) throw e
                Thread.sleep(300)
            }
        }
    }

    private fun shutDown() {
        Agent.cancel()
        set(State.STOPPING)
        ctl.execute {
            close()
            if (Prefs.serverOn) return@execute // Start was pressed meanwhile
            FlightHudEngine.get(this).stop()
            EventLog.add("Server stopped")
            instance = null
            set(State.STOPPED)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            ctl.execute {
                if (instance == null) {
                    close()
                    FlightHudEngine.get(applicationContext).stop()
                    set(State.STOPPED)
                }
            }
        }
        super.onDestroy()
    }

    private fun pi(code: Int, action: String) = PendingIntent.getService(
        this, code, Intent(this, AgentService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun notification(): Notification {
        val text = when (state) {
            State.RUNNING -> "Running on port $activePort · ${Prefs.model.label}"
            State.ERROR -> "Not running: ${lastError ?: "unknown error"}"
            State.STOPPING, State.STOPPED -> "Restarting…"
            State.STARTING -> "Starting…"
        }
        val icon = Icon.createWithResource(this, R.drawable.ic_stat)
        fun act(title: String, p: PendingIntent) = Notification.Action.Builder(icon, title, p).build()
        return Notification.Builder(this, Notifier.CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Claude Bridge")
            .setContentText(text)
            .setContentIntent(Notifier.openApp(this))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(act("Restart", pi(1, "restart")))
            .addAction(act("Stop", pi(2, "stop")))
            .addAction(act("Use ${Prefs.model.next().label}", pi(3, "next_model")))
            .build()
    }

    private fun goForeground() {
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, notification())
    }

    private fun updateNotification() {
        if (instance === this) getSystemService(NotificationManager::class.java).notify(1, notification())
    }
}

/** Quick Settings tile: tap to start or stop the server without opening the app. */
class ServerTile : TileService() {
    override fun onStartListening() = show()

    override fun onClick() {
        Prefs.init(this)
        if (AgentService.state == AgentService.State.RUNNING) AgentService.stop(this) else AgentService.start(this)
        android.os.Handler(mainLooper).postDelayed({ show() }, 1200)
    }

    private fun show() {
        val t = qsTile ?: return
        val on = AgentService.state == AgentService.State.RUNNING
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Claude Bridge"
        t.subtitle = if (on) "Running" else "Stopped"
        t.updateTile()
    }
}
