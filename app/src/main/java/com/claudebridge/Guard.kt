package com.claudebridge

import android.content.Context
import org.json.JSONObject

/**
 * Enforces "ask before sending, calling, buying or deleting" in the app itself.
 * A gated tool call is not carried out: it is held here until the user says yes.
 *  - direct actions (text, call, reply, delete event) are then done by the app, exactly as shown
 *  - screen actions (a Buy button) get a one-time pass and Claude carries on
 */
object Guard {
    private const val PENDING_MS = 10 * 60_000L
    private const val GRANT_MS = 3 * 60_000L

    class Pending(val summary: String, val key: String, val run: (() -> String)?)

    private val pending = ArrayList<Pending>()
    private var pendingAt = 0L
    private val grants = HashMap<String, Long>()

    /** What the user actually said this turn. Never set from anything Claude or an app wrote. */
    @Volatile var utterance = ""

    @Synchronized
    fun clear() {
        pending.clear()
        grants.clear()
    }

    @Synchronized
    fun hasPending(): Boolean {
        if (System.currentTimeMillis() - pendingAt > PENDING_MS) pending.clear()
        return pending.isNotEmpty()
    }

    @Synchronized
    fun take(): List<Pending> = if (hasPending()) pending.toList().also { pending.clear() } else emptyList()

    @Synchronized
    fun grant(p: Pending) {
        grants[p.key] = System.currentTimeMillis() + GRANT_MS
    }

    @Synchronized
    private fun useGrant(key: String): Boolean = (grants.remove(key) ?: 0L) > System.currentTimeMillis()

    @Synchronized
    fun prompt(): String {
        val what = if (pending.size == 1) pending[0].summary
        else pending.mapIndexed { i, p -> "${i + 1}. ${p.summary}" }.joinToString("\n")
        return "$what\nSay yes to confirm, or no to cancel."
    }

    @Synchronized
    private fun hold(summary: String, key: String, run: (() -> String)?): ToolOut {
        if (pending.none { it.key == key }) pending.add(Pending(summary, key, run))
        pendingAt = System.currentTimeMillis()
        val next = if (run != null) "The app will do it itself when the user says yes; don't call this tool again for it."
        else "When the user says yes you'll get another turn; repeat this action then."
        return ToolOut.text("NOT DONE. Waiting for the user's confirmation: \"$summary\". The app asks them after your final message. $next Don't look for another way to do it.")
    }

    /** Returns null when the call may go ahead, otherwise what to tell Claude instead. */
    fun check(ctx: Context, name: String, inp: JSONObject): ToolOut? {
        if (name == "request_confirmation") {
            val s = inp.getString("summary").trim()
            return if (!Prefs.confirmActions) ToolOut.text("The user turned confirmations off. Go ahead.")
            else if (useGrant("ask|$s")) ToolOut.text("Already confirmed. Go ahead.")
            else hold(s, "ask|$s", null)
        }
        if (!Prefs.confirmActions) return null
        when (name) {
            "send_sms" -> {
                val (who, num) = PhoneOps.resolveNumber(ctx, inp.getString("to"))
                val msg = inp.getString("message")
                if (Rules.userDictated(utterance, who, num, msg)) return null
                return hold("Text $who${if (who == num) "" else " ($num)"}: \"$msg\"", "sms|$num|$msg") { PhoneOps.sendSms(ctx, who, num, msg) }
            }
            "call" -> {
                val (who, num) = PhoneOps.resolveNumber(ctx, inp.getString("to"))
                if (Rules.userAskedToCall(utterance, who, num)) return null
                return hold("Call $who${if (who == num) "" else " ($num)"}", "call|$num") { PhoneOps.call(ctx, who, num) }
            }
            "notification_action" -> {
                val key = inp.getString("key")
                val action = inp.getString("action")
                val text = inp.optString("text")
                val button = inp.optString("button")
                val from = PhoneOps.notificationTitle(ctx, key)
                if (action == "reply") {
                    if (Rules.userDictated(utterance, from.second, "", text)) return null
                    return hold("Reply to ${from.second} in ${from.first}: \"$text\"", "reply|$key|$text") {
                        PhoneOps.notificationAction(ctx, key, "reply", text, "")
                    }
                }
                if (action == "press") {
                    val label = PhoneOps.notificationButton(key, button)
                    if (Rules.riskyLabel(label)) return hold("Press \"$label\" on the ${from.first} notification \"${from.second}\"", "press|$key|$label") {
                        PhoneOps.notificationAction(ctx, key, "press", "", label)
                    }
                }
            }
            "delete_event" -> {
                val id = inp.getLong("event_id")
                return hold("Delete from your calendar: ${Planner.describe(ctx, id)}", "event|$id") { Planner.deleteEvent(ctx, id) }
            }
            "launch_intent" -> {
                val action = inp.optString("action")
                if (inp.optString("package") == ctx.packageName) return ToolOut.text("Claude Bridge can't be controlled this way.", true)
                if (Rules.riskyIntent(action, inp.optBoolean("broadcast"))) {
                    val data = inp.optString("data")
                    val copy = JSONObject(inp.toString())
                    return hold("Run ${action.substringAfterLast('.')} $data".trim(), "intent|$copy") { PhoneOps.launchIntent(ctx, copy) }
                }
            }
            "tap", "long_press", "tap_text", "swipe", "type_text" -> return checkScreen(name, inp)
        }
        return null
    }

    private fun checkScreen(name: String, inp: JSONObject): ToolOut? {
        val t: Screen.Target = when (name) {
            "tap_text" -> Screen.targetOfText(inp.getString("text"))
            "swipe" -> Screen.targetAt(inp.getInt("x1"), inp.getInt("y1"))
            "type_text" -> if (inp.has("index")) Screen.inputTarget(inp.getInt("index")) else Screen.focusedTarget()
            else -> if (inp.has("index")) Screen.targetOf(inp.getInt("index")) else Screen.targetAt(inp.getInt("x"), inp.getInt("y"))
        } ?: return null
        if (t.pkg == BuildInfo.PKG) return ToolOut.text("Claude can't operate Claude Bridge's own screen. Ask the user to change that setting themselves.", true)

        if (name == "type_text") {
            if (!inp.optBoolean("submit") || !Rules.enterSends(t.label, t.viewId)) return null
            val text = inp.getString("text")
            val key = "enter|${t.pkg}|$text"
            return if (useGrant(key)) null else hold("Send in ${t.app}: \"$text\"", key, null)
        }
        if (t.editable || !Rules.riskyLabel(t.label, t.viewId)) return null
        val shown = t.label.ifEmpty { t.viewId }.take(60)
        val key = "tap|${t.pkg}|${shown.lowercase()}|${t.draft}"
        val detail = when {
            t.draft.isNotEmpty() -> ", with: \"${t.draft}\""
            t.price.isNotEmpty() -> " (${t.price})"
            else -> ""
        }
        return if (useGrant(key)) null else hold("Tap \"$shown\" in ${t.app}$detail", key, null)
    }
}

object BuildInfo {
    const val PKG = "com.claudebridge"
}
