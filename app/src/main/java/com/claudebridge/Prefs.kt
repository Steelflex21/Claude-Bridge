package com.claudebridge

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private lateinit var sp: SharedPreferences

    @Synchronized
    fun init(c: Context) {
        if (!::sp.isInitialized) sp = c.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        if (token.isEmpty()) token = newToken("cb_")
        if (relayWriteKey.isEmpty()) relayWriteKey = newToken("w_")
        if (relayReadKey.isEmpty()) relayReadKey = newToken("r_")
    }

    fun newToken(prefix: String): String {
        val b = ByteArray(24)
        SecureRandom().nextBytes(b)
        return prefix + b.joinToString("") { "%02x".format(it) }
    }

    private fun s(k: String, d: String) = sp.getString(k, d) ?: d
    private fun put(k: String, v: String) = sp.edit().putString(k, v).apply()
    private fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun putB(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun i(k: String, d: Int) = sp.getInt(k, d)
    private fun putI(k: String, v: Int) = sp.edit().putInt(k, v).apply()

    var token: String
        get() = s("token", "")
        set(v) = put("token", v)

    /** The chosen model. Takes effect on the next request; no restart needed. */
    var model: Model
        get() = Model.of(s("model2", "sonnet"))
        set(v) = put("model2", v.key)

    /** Optional exact model name for a choice; blank means Claude Code's own alias. */
    fun modelId(m: Model): String = s("modelId_${m.key}", "")
    fun setModelId(m: Model, id: String) = put("modelId_${m.key}", id.trim())
    val modelArg: String get() = model.let { modelId(it).ifEmpty { it.key } }

    /** False after the user presses Stop, so opening the app doesn't start the server again. */
    var serverOn: Boolean
        get() = b("serverOn", true)
        set(v) = putB("serverOn", v)
    var port: Int
        get() = i("port", 8787)
        set(v) = putI("port", v.coerceIn(1024, 65535))
    var lanAccess: Boolean
        get() = b("lanAccess", false)
        set(v) = putB("lanAccess", v)
    var autostart: Boolean
        get() = b("autostart", true)
        set(v) = putB("autostart", v)

    /** How long a request waits for the answer before it's sent later as a notification instead. */
    var budgetSec: Int
        get() = i("budgetSec", 30)
        set(v) = putI("budgetSec", v.coerceIn(5, 120))
    /** Off (default): a long task replies with nothing and the answer arrives as a notification. On: replies "On it…". */
    var announceWait: Boolean
        get() = b("announceWait", false)
        set(v) = putB("announceWait", v)
    var maxReplyChars: Int
        get() = i("maxReplyChars", 600)
        set(v) = putI("maxReplyChars", v.coerceIn(80, 5000))
    var sessionMinutes: Int
        get() = i("sessionMinutes", 30)
        set(v) = putI("sessionMinutes", v.coerceIn(1, 1440))
    var confirmActions: Boolean
        get() = b("confirmActions", true)
        set(v) = putB("confirmActions", v)
    var codingTools: Boolean
        get() = b("codingTools", true)
        set(v) = putB("codingTools", v)
    var extraFlags: String
        get() = s("extraFlags", "")
        set(v) = put("extraFlags", v.trim())
    var extraInstructions: String
        get() = s("extra", "")
        set(v) = put("extra", v.trim())

    var relayUrl: String
        get() = s("relayUrl", "")
        set(v) = put("relayUrl", v.trim().trimEnd('/'))
    var relayWriteKey: String
        get() = s("relayWriteKey", "")
        set(v) = put("relayWriteKey", v)
    var relayReadKey: String
        get() = s("relayReadKey", "")
        set(v) = put("relayReadKey", v)
    var relayMessages: Boolean
        get() = b("relayMessages", true)
        set(v) = putB("relayMessages", v)

    var tasksJson: String
        get() = s("tasks", "[]")
        set(v) = put("tasks", v)
}

/**
 * The Activity feed: your messages, Claude's replies (in full) and system events, oldest first.
 * add() is for system events; user() and claude() are chat messages.
 */
object EventLog {
    enum class Kind { USER, CLAUDE, EVENT }
    class Entry(val seq: Long, val time: Long, val kind: Kind, val text: String, val via: String)

    private val entries = ArrayDeque<Entry>()
    private var seq = 0L
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    @Volatile var listener: (() -> Unit)? = null

    private fun push(kind: Kind, text: String, via: String = "") {
        synchronized(entries) {
            entries.addLast(Entry(++seq, System.currentTimeMillis(), kind, text, via))
            while (entries.size > 200) entries.removeFirst()
        }
        listener?.invoke()
    }

    /** A system event (server started, tool used, errors). Kept short. */
    fun add(msg: String) = push(Kind.EVENT, msg.trim().take(500))

    /** Something you said or typed. [via] is where it came from, e.g. "Even app" or "Typed here". */
    fun user(msg: String, via: String) = push(Kind.USER, msg.trim().take(8000), via)

    /** Claude's reply, in full. */
    fun claude(msg: String, via: String = "") = push(Kind.CLAUDE, msg.trim().take(20000), via)

    fun snapshot(): List<Entry> = synchronized(entries) { entries.toList() }

    fun clear() {
        synchronized(entries) { entries.clear() }
        listener?.invoke()
    }

    /** Plain-text copy of the whole feed, oldest first. */
    fun text(): String = snapshot().joinToString("\n\n") {
        val who = when (it.kind) { Kind.USER -> "You"; Kind.CLAUDE -> "Claude"; Kind.EVENT -> "·" }
        "${fmt.format(Date(it.time))} $who: ${it.text}"
    }
}
