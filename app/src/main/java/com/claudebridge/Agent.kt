package com.claudebridge

import android.content.Context
import android.os.PowerManager
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * Each request runs `claude -p` (Claude Code in Termux, signed in with the user's
 * Claude plan). Phone control comes from this app's MCP server at /mcp.
 * One task at a time; long tasks keep running and post a notification when done.
 */
object Agent {
    private lateinit var ctx: Context
    private val exec = Executors.newSingleThreadExecutor()
    private val lock = Any()

    @Volatile private var sessionId: String? = null
    @Volatile private var lastActivity = 0L

    private class Job {
        @Volatile var backgrounded = false
        @Volatile var result: String? = null
        var future: Future<String>? = null
    }

    @Volatile private var current: Job? = null
    @Volatile private var pendingResult: String? = null
    @Volatile var status: String = "idle"
    @Volatile private var cancelled = false

    private val stopRe = Regex("^(stop|cancel|abort|never ?mind|forget it)( it| that| the task| what you'?re doing)?$")
    private val statusRe = Regex("^(status|update|progress|any update|are you done|done yet|is it done|did it work|what'?s the status|how'?s it going|what happened)\\b.*")
    private val resetRe = Regex("^(new chat|new conversation|reset|start over|clear (the )?(chat|conversation))$")

    fun init(c: Context) {
        ctx = c.applicationContext
    }

    private fun norm(t: String) = t.lowercase(Locale.US).trim().trimEnd('.', '!', '?', ',').trim()

    fun handle(userText: String, history: List<Pair<String, String>>, budgetMs: Long): String {
        val t = norm(userText)
        var newJob: Job? = null
        var prefix = ""
        synchronized(lock) {
            val cur = current
            if (cur != null && cur.result == null) {
                if (stopRe.matches(t)) {
                    cancelled = true
                    thread { try { Termux.run(ctx, "pkill -f 'claude -p' || true", 15) } catch (_: Exception) {} }
                    return "Stopping the current task."
                }
                return "Still working on your last request. Say \"stop\" to cancel."
            }
            if (resetRe.matches(t)) {
                sessionId = null
                pendingResult = null
                return "Okay, fresh start."
            }
            val pr = pendingResult
            if (pr != null) {
                pendingResult = null
                if (statusRe.matches(t)) return pr
                prefix = "Earlier task: $pr\n\n"
            }

            val job = Job()
            newJob = job
            current = job
            job.future = exec.submit(Callable {
                val r = try {
                    runTurn(userText, history)
                } catch (e: ToolError) {
                    e.message ?: "Something went wrong."
                } catch (e: Exception) {
                    EventLog.add("Agent error: ${e.message}")
                    "Sorry, that failed: ${e.message?.take(150)}"
                }
                synchronized(job) {
                    job.result = r
                    if (job.backgrounded) {
                        pendingResult = r
                        Notifier.result(ctx, r)
                        EventLog.add("Background task done → $r")
                    }
                }
                status = "idle"
                r
            })
        }

        val job = newJob ?: return "Sorry, something went wrong."
        return try {
            prefix + job.future!!.get(budgetMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            synchronized(job) {
                val r = job.result
                if (r != null) return prefix + r
                job.backgrounded = true
            }
            prefix + "On it. This will take a bit; I'll send a notification when it's done, or ask me for status."
        } catch (e: ExecutionException) {
            prefix + "Sorry, that failed: ${e.cause?.message}"
        }
    }

    private fun runTurn(userText: String, history: List<Pair<String, String>>): String {
        cancelled = false
        status = "running Claude Code"
        val pm = ctx.getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "claudebridge:task")
        wl.acquire(25 * 60 * 1000L)
        try {
            val now = System.currentTimeMillis()
            if (now - lastActivity > Prefs.sessionMinutes * 60_000L) sessionId = null
            lastActivity = now

            val stamp = SimpleDateFormat("EEE MMM d yyyy, h:mm a z", Locale.US).format(Date())
            val prompt = buildString {
                if (sessionId == null && history.isNotEmpty()) {
                    append("Earlier in this conversation:\n")
                    for ((role, text) in history.takeLast(12)) {
                        append(if (role == "user") "User: " else "You: ").append(text.take(600)).append('\n')
                    }
                    append('\n')
                }
                append("[").append(stamp).append("] ").append(userText)
            }

            var res = Termux.claudeAgent(ctx, prompt, sessionId, systemPrompt(), mcpConfig())
            if (res.sessionMissing && sessionId != null) {
                sessionId = null
                res = Termux.claudeAgent(ctx, prompt, null, systemPrompt(), mcpConfig())
            }
            if (cancelled) return "Stopped."
            res.sessionId?.let { sessionId = it }
            lastActivity = System.currentTimeMillis()
            return clean(res.text.ifBlank { "Done." })
        } finally {
            if (wl.isHeld) wl.release()
        }
    }

    private fun mcpConfig(): String {
        val server = JSONObject()
            .put("type", "http")
            .put("url", "http://127.0.0.1:${Prefs.port}/mcp")
            .put("headers", JSONObject().put("Authorization", "Bearer ${Prefs.token}"))
        return JSONObject().put("mcpServers", JSONObject().put("phone", server)).toString()
    }

    /** Glasses show plain text in a small box: strip markdown and cap length. */
    private fun clean(s: String): String {
        var t = s
            .replace(Regex("```[\\s\\S]*?```"), "[code]")
            .replace(Regex("\\[([^\\]]+)]\\((https?://[^)]+)\\)"), "$1")
            .replace(Regex("(\\*\\*|__|`)"), "")
            .replace(Regex("(?m)^#{1,6}\\s*"), "")
            .replace(Regex("(?m)^\\s*[-*]\\s+"), "• ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        val max = Prefs.maxReplyChars
        if (t.length > max) t = t.take(max - 1).trimEnd() + "…"
        return t
    }

    private fun systemPrompt(): String {
        val confirm = if (Prefs.confirmActions) """
Confirmation: before anything that sends, posts, books, buys, pays, deletes, or calls someone on the user's behalf, reply with exactly what you will do (recipient and content, or item and price) and ask "Confirm?". Act only after they say yes in their next message. Exception: a text or message where the user already gave both the recipient and the exact wording; send it. Purchases, bookings and payments always need confirmation.""" else ""

        return """
## You are the user's voice assistant on Even Realities G2 smart glasses ("Hey Even")
You are running as Claude Code inside Termux on the user's Android phone, but your main job right now is being their hands-free assistant, not coding. Requests arrive as speech-to-text, so expect transcription errors and read them charitably.

The user is not looking at the phone. They only see your final message, on a small heads-up display about 48 characters wide. So your final message must be plain text (no markdown, no tables, no code), lead with the result, and stay under about 60 words unless they ask for detail. Don't narrate your steps in the final message. Never ask them to touch the phone unless there is truly no other way (the phone is locked, or a password, fingerprint or payment approval is needed).

Phone tools (mcp__phone__*):
- Prefer direct tools over driving the screen: send_sms, call, media_control, get_notifications / notification_action (read and reply to messages in any app), set_volume, flashlight, get_location, device_info, launch_intent, open_app.
- To use an app's UI: open_app, then get_screen, act by element index (tap, type_text, scroll), then get_screen again to check. Use wait after anything that loads. Use screenshot when the element list is unclear (maps, images, web views).
- Verify before saying something worked. If you couldn't finish, say what's left in one line.
- Intents for launch_intent: alarm = action android.intent.action.SET_ALARM, int extras android.intent.extra.alarm.HOUR and android.intent.extra.alarm.MINUTES, string android.intent.extra.alarm.MESSAGE, boolean android.intent.extra.alarm.SKIP_UI true. Timer = android.intent.action.SET_TIMER, int android.intent.extra.alarm.LENGTH (seconds), SKIP_UI true. Navigation = android.intent.action.VIEW with data google.navigation:q=<place>. Web page = VIEW with an https URL. Calendar event = android.intent.action.INSERT, data content://com.android.calendar/events, extras title, beginTime and endTime (ms). Email = android.intent.action.SENDTO with data mailto:<address>?subject=...&body=...
- Use WebSearch and WebFetch for facts, prices, schedules and news.
- Bash runs in Termux (a full Linux userland), not in Android itself. Use it for coding and computing; the phone is controlled only through the phone tools.
- If the phone is locked, screen tools won't work. Use direct tools where you can; otherwise say briefly that it needs unlocking.
- Never enter passwords, one-time codes or card numbers unless the user dictates them in this conversation.$confirm
${if (Prefs.extraInstructions.isNotBlank()) "\nUser's extra instructions:\n" + Prefs.extraInstructions else ""}"""
    }
}
