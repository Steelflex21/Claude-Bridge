package com.claudebridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Sends agenda, tasks, messages and music to the user's own Cloudflare Worker for the Dashboard B widget.
 * Only sends when something changed, and at most every 90 s, to stay inside the Worker's free daily writes.
 */
object Relay {
    private const val CHECK_SEC = 30L
    private const val MIN_GAP_MS = 90_000L
    private const val REFRESH_MS = 30 * 60_000L

    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var job: ScheduledFuture<*>? = null
    private var lastBody = ""
    private var lastSent = 0L
    private var retryAt = 0L
    private var fails = 0

    @Volatile private var ctx: Context? = null
    @Volatile private var last = "Nothing sent yet"
    val status: String get() = if (Prefs.relayUrl.isBlank()) "Off" else last

    @Synchronized
    fun start(c: Context) {
        ctx = c.applicationContext
        if (job == null) job = exec.scheduleWithFixedDelay({ tick(false) }, 3, CHECK_SEC, TimeUnit.SECONDS)
    }

    @Synchronized
    fun stop() {
        job?.cancel(false)
        job = null
    }

    /** Check for changes soon, e.g. right after adding a task. */
    fun poke() {
        if (job != null) exec.schedule({ tick(false) }, 1, TimeUnit.SECONDS)
    }

    fun sendNow(c: Context, done: (String) -> Unit) {
        ctx = c.applicationContext
        exec.execute {
            tick(true)
            done(status)
        }
    }

    private fun snapshot(c: Context): JSONObject {
        fun part(f: () -> List<String>): List<String> = try { f() } catch (_: Exception) { emptyList() }
        val agenda = part { Planner.agenda(c) }
        val tasks = part { Planner.openTasks() }
        val messages = if (Prefs.relayMessages) part { PhoneOps.messages().map { "${it.first}: ${it.second}".take(90) } } else emptyList()
        val np = try { PhoneOps.nowPlaying(c) } catch (_: Exception) { null }
        return JSONObject()
            .put("agenda", agenda.joinToString("\n").ifEmpty { "Nothing coming up" })
            .put("tasks", tasks.joinToString("\n") { "• $it" }.ifEmpty { "No tasks" })
            .put("messages", messages.joinToString("\n").ifEmpty { "No new messages" })
            .put("now_playing", np?.let { it.first + (if (it.second.isEmpty()) "" else " - " + it.second) } ?: "Nothing playing")
            .put("title", np?.first.orEmpty())
            .put("artist", np?.second.orEmpty())
            .put("playing", np?.third ?: false)
            .put("agenda_list", JSONArray(agenda))
            .put("tasks_list", JSONArray(tasks))
            .put("messages_list", JSONArray(messages))
    }

    private fun tick(force: Boolean) {
        val c = ctx ?: return
        val base = Prefs.relayUrl
        if (base.isBlank()) return
        try {
            if (!base.startsWith("https://")) {
                last = "The relay address must start with https://"
                return
            }
            val now = System.currentTimeMillis()
            val snap = snapshot(c)
            val body = snap.toString()
            val due = (body != lastBody && now - lastSent >= MIN_GAP_MS) || now - lastSent >= REFRESH_MS
            if (!force && (!due || now < retryAt)) return
            snap.put("updated", now)
            val h = URL("$base/push").openConnection() as HttpURLConnection
            try {
                h.requestMethod = "POST"
                h.connectTimeout = 10_000
                h.readTimeout = 10_000
                h.instanceFollowRedirects = false
                h.doOutput = true
                h.setRequestProperty("Content-Type", "application/json")
                h.setRequestProperty("Authorization", "Bearer " + Prefs.relayWriteKey)
                h.outputStream.use { it.write(snap.toString().toByteArray()) }
                val code = h.responseCode
                if (code !in 200..299) throw Exception(
                    when (code) {
                        401, 403 -> "the Worker rejected the write key"
                        404 -> "no relay Worker at that address"
                        else -> "the Worker answered HTTP $code"
                    }
                )
            } finally {
                h.disconnect()
            }
            lastBody = body
            lastSent = now
            fails = 0
            retryAt = 0
            last = "Last sent " + SimpleDateFormat("h:mm:ss a", Locale.US).format(Date())
        } catch (e: Exception) {
            fails++
            retryAt = System.currentTimeMillis() + minOf(30, 1 shl minOf(fails, 5)) * 60_000L
            val msg = "Failed: ${e.message}"
            if (msg != last) EventLog.add("Relay $msg")
            last = msg
        }
    }
}
