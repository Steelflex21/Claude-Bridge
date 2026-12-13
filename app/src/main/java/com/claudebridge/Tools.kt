package com.claudebridge

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class ToolError(msg: String) : Exception(msg)

class ToolOut(val content: JSONArray, val isError: Boolean = false) {
    companion object {
        fun text(s: String, err: Boolean = false) = ToolOut(
            JSONArray().put(JSONObject().put("type", "text").put("text", s.ifEmpty { "(empty)" })), err
        )
    }
}

object Tools {

    private fun str(d: String) = JSONObject().put("type", "string").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)
    private fun num(d: String) = JSONObject().put("type", "number").put("description", d)
    private fun bool(d: String) = JSONObject().put("type", "boolean").put("description", d)
    private fun enumOf(d: String, vararg v: String) = str(d).put("enum", JSONArray(v.toList()))

    private fun props(vararg p: Pair<String, JSONObject>) = JSONObject().apply { p.forEach { put(it.first, it.second) } }

    private fun tool(name: String, desc: String, p: JSONObject = JSONObject(), required: List<String> = emptyList()) =
        JSONObject().put("name", name).put("description", desc).put(
            "input_schema",
            JSONObject().put("type", "object").put("properties", p).put("required", JSONArray(required))
        )

    private val base: JSONArray by lazy {
        JSONArray()
            // ---- screen
            .put(tool("get_screen", "List the visible UI elements on the phone screen (all windows), each with an [index], type, text, id, center coordinates and flags. Call again after every action to see the result."))
            .put(tool("screenshot", "Take a screenshot of the phone screen and look at it. Use when get_screen is unclear (images, maps, web views)."))
            .put(tool("tap", "Tap a UI element by index from the latest get_screen, or tap screen coordinates (pixels).",
                props("index" to int("Element index from get_screen"), "x" to int("Screen x in pixels"), "y" to int("Screen y in pixels"))))
            .put(tool("long_press", "Long-press a UI element by index, or at coordinates.",
                props("index" to int("Element index"), "x" to int("x"), "y" to int("y"))))
            .put(tool("type_text", "Type into a text field. Give the field's index, or omit it to use the focused field. Replaces the field's text unless append is true. submit=true presses the keyboard's enter/send/search key.",
                props("text" to str("Text to type"), "index" to int("Text field index"), "append" to bool("Append instead of replace"), "submit" to bool("Press enter afterwards")),
                listOf("text")))
            .put(tool("scroll", "Scroll a list or page. Uses the scrollable element at index (or its scrollable parent), else the biggest scrollable area.",
                props("direction" to enumOf("Direction to move the content view", "down", "up", "left", "right"), "index" to int("Optional element index")),
                listOf("direction")))
            .put(tool("swipe", "Swipe between two screen points.",
                props("x1" to int("start x"), "y1" to int("start y"), "x2" to int("end x"), "y2" to int("end y"), "duration_ms" to int("default 300")),
                listOf("x1", "y1", "x2", "y2")))
            .put(tool("global_action", "Press a system button or open a system panel.",
                props("action" to enumOf("Action", "back", "home", "recents", "notifications", "quick_settings", "lock_screen", "power_dialog", "take_screenshot")),
                listOf("action")))
            .put(tool("wait", "Wait for the screen to settle or content to load.",
                props("seconds" to num("0.1 to 15, default 1"))))
            // ---- apps and intents
            .put(tool("open_app", "Open an installed app by name (fuzzy) or package name.",
                props("name" to str("App name, e.g. 'Spotify', or package")), listOf("name")))
            .put(tool("list_apps", "List installed launchable apps with package names."))
            .put(tool("launch_intent", "Start an Android activity (or send a broadcast) with an intent. Good for alarms, timers, navigation, dialer, web links, calendar, email, settings pages, deep links.",
                props(
                    "action" to str("Intent action, e.g. android.intent.action.VIEW"),
                    "data" to str("Data URI, e.g. https://..., tel:..., geo:0,0?q=..."),
                    "mime_type" to str("MIME type"),
                    "package" to str("Target package"),
                    "class_name" to str("Target activity class (needs package)"),
                    "categories" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")),
                    "extras" to JSONObject().put("type", "object").put("description", "Extras: string, integer, boolean, number or string-array values"),
                    "broadcast" to bool("Send as broadcast instead of starting an activity")
                )))
            // ---- communication
            .put(tool("find_contact", "Search contacts by name; returns names and phone numbers.",
                props("query" to str("Name or part of it")), listOf("query")))
            .put(tool("send_sms", "Send an SMS text message directly (no UI). 'to' is a phone number or a contact name.",
                props("to" to str("Number or contact name"), "message" to str("Message text")), listOf("to", "message")))
            .put(tool("call", "Place a phone call. 'to' is a number or contact name.",
                props("to" to str("Number or contact name")), listOf("to")))
            .put(tool("get_notifications", "List current notifications (newest first) with key, app, title, text, recent messages and buttons. Use this to read new messages from any app."))
            .put(tool("notification_action", "Act on a notification from get_notifications: reply (inline reply, works for WhatsApp, Messages, Telegram, etc.), open, dismiss, or press a named button.",
                props(
                    "key" to str("Notification key"),
                    "action" to enumOf("What to do", "reply", "open", "dismiss", "press"),
                    "text" to str("Reply text (for reply)"),
                    "button" to str("Button title (for press)")
                ), listOf("key", "action")))
            // ---- device
            .put(tool("media_control", "Control or check whatever is playing (Spotify, YouTube Music, Samsung Music, podcasts...).",
                props("action" to enumOf("Action", "status", "play", "pause", "toggle", "next", "previous", "stop")), listOf("action")))
            .put(tool("set_volume", "Set or adjust a volume stream.",
                props(
                    "stream" to enumOf("Stream, default music", "music", "ring", "notification", "alarm", "call"),
                    "level" to int("0-100 percent"),
                    "change" to enumOf("Relative change instead of level", "up", "down", "mute", "unmute")
                )))
            .put(tool("flashlight", "Turn the flashlight on or off.", props("on" to bool("true = on")), listOf("on")))
            .put(tool("device_info", "Battery, charging, time, network, screen/lock state, do-not-disturb, phone model."))
            .put(tool("get_location", "Current GPS location with an approximate street address."))
            .put(tool("set_clipboard", "Put text on the clipboard.", props("text" to str("Text")), listOf("text")))
    }

    /** Tool list in MCP format (inputSchema instead of input_schema). */
    fun mcpTools(): JSONArray {
        val out = JSONArray()
        for (i in 0 until base.length()) {
            val t = base.getJSONObject(i)
            out.put(
                JSONObject().put("name", t.getString("name"))
                    .put("description", t.getString("description"))
                    .put("inputSchema", t.getJSONObject("input_schema"))
            )
        }
        return out
    }

    private fun JSONObject.intOrNull(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null

    fun execute(ctx: Context, name: String, input: JSONObject): ToolOut = try {
        when (name) {
            "get_screen" -> ToolOut.text(Screen.dump(ctx))
            "screenshot" -> Screen.screenshot(ctx)
            "tap", "long_press" -> {
                val long = name == "long_press"
                val idx = input.intOrNull("index")
                val r = if (idx != null) Screen.tapIndex(ctx, idx, long)
                else Screen.tapXY(ctx, input.getInt("x"), input.getInt("y"), long)
                ToolOut.text(r)
            }
            "type_text" -> ToolOut.text(
                Screen.typeText(ctx, input.intOrNull("index"), input.getString("text"),
                    input.optBoolean("append"), input.optBoolean("submit"))
            )
            "scroll" -> ToolOut.text(Screen.scroll(ctx, input.optString("direction", "down"), input.intOrNull("index")))
            "swipe" -> ToolOut.text(
                Screen.swipe(ctx, input.getInt("x1"), input.getInt("y1"), input.getInt("x2"), input.getInt("y2"),
                    input.optLong("duration_ms", 300))
            )
            "global_action" -> ToolOut.text(Screen.global(ctx, input.getString("action")))
            "wait" -> {
                val s = input.optDouble("seconds", 1.0).let { if (it.isNaN()) 1.0 else it }.coerceIn(0.1, 15.0)
                Thread.sleep((s * 1000).toLong())
                ToolOut.text("Waited ${s}s")
            }
            "open_app" -> ToolOut.text(PhoneOps.openApp(ctx, input.getString("name")))
            "list_apps" -> ToolOut.text(PhoneOps.listApps(ctx))
            "launch_intent" -> ToolOut.text(PhoneOps.launchIntent(ctx, input))
            "find_contact" -> ToolOut.text(PhoneOps.findContact(ctx, input.getString("query")))
            "send_sms" -> ToolOut.text(PhoneOps.sendSms(ctx, input.getString("to"), input.getString("message")))
            "call" -> ToolOut.text(PhoneOps.call(ctx, input.getString("to")))
            "get_notifications" -> ToolOut.text(PhoneOps.notifications(ctx))
            "notification_action" -> ToolOut.text(
                PhoneOps.notificationAction(ctx, input.getString("key"), input.getString("action"),
                    input.optString("text"), input.optString("button"))
            )
            "media_control" -> ToolOut.text(PhoneOps.media(ctx, input.getString("action")))
            "set_volume" -> ToolOut.text(
                PhoneOps.volume(ctx, input.optString("stream", "music"), input.intOrNull("level"),
                    input.optString("change").ifEmpty { null })
            )
            "flashlight" -> ToolOut.text(PhoneOps.torch(ctx, input.getBoolean("on")))
            "device_info" -> ToolOut.text(PhoneOps.deviceInfo(ctx))
            "get_location" -> ToolOut.text(PhoneOps.location(ctx))
            "set_clipboard" -> ToolOut.text(PhoneOps.setClipboard(ctx, input.getString("text")))
            else -> ToolOut.text("Unknown tool: $name", true)
        }
    } catch (e: ToolError) {
        ToolOut.text(e.message ?: "error", true)
    } catch (e: SecurityException) {
        ToolOut.text("Permission missing: ${e.message}. The user must grant it in the Claude Bridge app.", true)
    } catch (e: Exception) {
        ToolOut.text("${e.javaClass.simpleName}: ${e.message}", true)
    }
}
