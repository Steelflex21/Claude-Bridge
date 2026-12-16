package com.claudebridge

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        if (!::sp.isInitialized) {
            sp = c.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)
        }
        if (token.isEmpty()) token = newToken()
    }

    fun newToken(): String {
        val b = ByteArray(24)
        SecureRandom().nextBytes(b)
        return "cb_" + b.joinToString("") { "%02x".format(it) }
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
    var model: String
        get() = s("model2", "sonnet")
        set(v) = put("model2", v.trim().ifEmpty { "sonnet" })
    var port: Int
        get() = i("port", 8787)
        set(v) = putI("port", v)
    /** How long a request waits for the answer before replying "working on it". */
    var budgetSec: Int
        get() = i("budgetSec", 30)
        set(v) = putI("budgetSec", v.coerceIn(5, 120))
    var maxReplyChars: Int
        get() = i("maxReplyChars", 600)
        set(v) = putI("maxReplyChars", v.coerceIn(80, 5000))
    var sessionMinutes: Int
        get() = i("sessionMinutes", 30)
        set(v) = putI("sessionMinutes", v.coerceIn(1, 1440))
    var confirmActions: Boolean
        get() = b("confirmActions", true)
        set(v) = putB("confirmActions", v)
    var lanAccess: Boolean
        get() = b("lanAccess", false)
        set(v) = putB("lanAccess", v)
    var autostart: Boolean
        get() = b("autostart", true)
        set(v) = putB("autostart", v)
    var claudeCodeFlags: String
        get() = s("ccFlags2", DEFAULT_CC_FLAGS)
        set(v) = put("ccFlags2", v.trim())

    const val DEFAULT_CC_FLAGS = "--allowedTools mcp__phone,WebSearch,WebFetch,Bash,Read,Write,Edit,Glob,Grep"
    var extraInstructions: String
        get() = s("extra", "")
        set(v) = put("extra", v)
    var relayUrl: String
        get() = s("relayUrl", "")
        set(v) = put("relayUrl", v.trim())
}

object Relay {
    val status: String get() = if (Prefs.relayUrl.isBlank()) "off" else "on"
}

object EventLog {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    @Volatile var listener: (() -> Unit)? = null

    fun add(msg: String) {
        synchronized(lines) {
            lines.addLast(fmt.format(Date()) + "  " + msg.replace('\n', ' ').take(300))
            while (lines.size > 150) lines.removeFirst()
        }
        listener?.invoke()
    }

    fun text(): String = synchronized(lines) { lines.reversed().joinToString("\n") }
}
