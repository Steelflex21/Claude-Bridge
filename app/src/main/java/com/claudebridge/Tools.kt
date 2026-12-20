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
            .put(tool("get_screen", "List the visible UI elements on the phone screen (all windows), each with an [index], type, text, id, center coordinates and flags. Tapping, typing and scrolling already return the new screen."))
            .put(tool("screenshot", "Take a screenshot of the phone screen and look at it. Use when get_screen is unclear (images, maps, web views)."))
            .put(tool("tap", "Tap a UI element by index from the latest get_screen, or tap screen coordinates (pixels).",
                props("index" to int("Element index from get_screen"), "x" to int("Screen x in pixels"), "y" to int("Screen y in pixels"), "show_screen" to bool("Return the new screen afterwards, default true"))))
            .put(tool("long_press", "Long-press a UI element by index, or at coordinates.",
                props("index" to int("Element index"), "x" to int("x"), "y" to int("y"), "show_screen" to bool("Return the new screen afterwards, default true"))))
            .put(tool("type_text", "Type into a text field. Give the field's index, or omit it to use the focused field. Replaces the field's text unless append is true. submit=true presses the keyboard's enter/send/search key.",
                props("text" to str("Text to type"), "index" to int("Text field index"), "append" to bool("Append instead of replace"), "submit" to bool("Press enter afterwards"), "show_screen" to bool("Return the new screen afterwards, default true")),
                listOf("text")))
            .put(tool("scroll", "Scroll a list or page. Uses the scrollable element at index (or its scrollable parent), else the biggest scrollable area.",
                props("direction" to enumOf("Direction to move the content view", "down", "up", "left", "right"), "index" to int("Optional element index"), "show_screen" to bool("Return the new screen afterwards, default true")),
                listOf("direction")))
            .put(tool("swipe", "Swipe between two screen points.",
                props("x1" to int("start x"), "y1" to int("start y"), "x2" to int("end x"), "y2" to int("end y"), "duration_ms" to int("default 300"), "show_screen" to bool("Return the new screen afterwards, default true")),
                listOf("x1", "y1", "x2", "y2")))
            .put(tool("global_action", "Press a system button or open a system panel.",
                props("action" to enumOf("Action", "back", "home", "recents", "notifications", "quick_settings", "lock_screen", "power_dialog", "take_screenshot"), "show_screen" to bool("Return the new screen afterwards, default true")),
                listOf("action")))
            .put(tool("tap_text", "Tap the element with this visible text or description. Quickest way to press a known button.",
                props("text" to str("Exact or partial text"), "show_screen" to bool("Return the new screen afterwards, default true")), listOf("text")))
            .put(tool("wait_for_text", "Wait until this text shows on screen (for loading pages), then return the screen.",
                props("text" to str("Text to wait for"), "seconds" to int("Longest wait, 1 to 30, default 10")), listOf("text")))
            .put(tool("request_confirmation", "Ask the user to confirm something that spends money, sends or deletes when the button itself has no clear label. Wait for their yes before acting.",
                props("summary" to str("Exactly what will happen, with item, recipient and total price")), listOf("summary")))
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
            .put(tool("read_sms", "Read recent text messages, newest first, optionally only with one person. Works while locked.",
                props("from" to str("Contact name or number"), "count" to int("1 to 50, default 10"))))
            .put(tool("phone_call", "Answer the ringing call, or hang up / decline the current one.",
                props("action" to enumOf("Action", "answer", "hang_up")), listOf("action")))
            .put(tool("recent_calls", "Recent and missed calls.", props("count" to int("1 to 50, default 10"))))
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
            .put(tool("sound_mode", "Ringer mode and Do Not Disturb.",
                props("mode" to enumOf("Mode", "normal", "vibrate", "silent", "dnd_on", "dnd_off")), listOf("mode")))
            .put(tool("set_brightness", "Screen brightness.",
                props("percent" to int("1-100"), "auto" to bool("Automatic brightness on or off"))))
            .put(tool("open_settings", "Open a system settings page, to change it on screen.",
                props("page" to enumOf("Page", "main", "wifi", "bluetooth", "mobile_data", "airplane_mode", "hotspot", "location", "display", "sound", "battery", "apps", "nfc")), listOf("page")))
            // ---- time and plans
            .put(tool("set_alarm", "Set an alarm in the clock app.",
                props("hour" to int("0-23"), "minute" to int("0-59"), "label" to str("Name"),
                    "days" to JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "Repeat days: mon, tue, ...")),
                listOf("hour", "minute")))
            .put(tool("set_timer", "Start a countdown timer.", props("seconds" to int("Length"), "label" to str("Name")), listOf("seconds")))
            .put(tool("calendar_events", "List calendar events with their event_id.",
                props("start" to str("First day, YYYY-MM-DD, default today"), "days" to int("How many days, default 1"))))
            .put(tool("create_event", "Add an event to the phone's calendar. Times are local.",
                props("title" to str("Title"), "start" to str("YYYY-MM-DDTHH:MM, or YYYY-MM-DD if all_day"), "end" to str("Same format"),
                    "duration_minutes" to int("If no end, default 60"), "all_day" to bool("All-day event"), "location" to str("Place"),
                    "notes" to str("Notes"), "reminder_minutes" to int("Alert this many minutes before"), "calendar" to str("Calendar name, default the main one")),
                listOf("title", "start")))
            .put(tool("delete_event", "Delete a calendar event (all repeats of it).", props("event_id" to int("From calendar_events")), listOf("event_id")))
            .put(tool("tasks", "The user's to-do list, also shown on their glasses dashboard.",
                props("action" to enumOf("Action", "list", "add", "done", "reopen", "remove"), "text" to str("Task text, or words to find it by"), "id" to int("Task id")),
                listOf("action")))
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

    private fun JSONObject.boolOrNull(k: String): Boolean? = if (has(k) && !isNull(k)) optBoolean(k) else null

    /** After an action, hand back the new screen so Claude doesn't need another round trip. */
    private fun acted(ctx: Context, input: JSONObject, msg: String): ToolOut {
        if (!input.optBoolean("show_screen", true)) return ToolOut.text(msg)
        val screen = try { Screen.dump(ctx) } catch (e: ToolError) { return ToolOut.text(msg) }
        return ToolOut.text("$msg\n\nScreen now:\n$screen")
    }

    /** One action at a time, so two taps never race each other. */
    @Synchronized
    fun execute(ctx: Context, name: String, input: JSONObject): ToolOut = try {
        Guard.check(ctx, name, input) ?: run(ctx, name, input)
    } catch (e: ToolError) {
        ToolOut.text(e.message ?: "error", true)
    } catch (e: SecurityException) {
        ToolOut.text("Permission missing: ${e.message}. The user must grant it in the Claude Bridge app.", true)
    } catch (e: Exception) {
        ToolOut.text("${e.javaClass.simpleName}: ${e.message}", true)
    }

    private fun run(ctx: Context, name: String, input: JSONObject): ToolOut = when (name) {
        "get_screen" -> ToolOut.text(Screen.dump(ctx))
        "screenshot" -> Screen.screenshot(ctx)
        "tap", "long_press" -> {
            val long = name == "long_press"
            val idx = input.intOrNull("index")
            acted(ctx, input, if (idx != null) Screen.tapIndex(ctx, idx, long)
            else Screen.tapXY(ctx, input.getInt("x"), input.getInt("y"), long))
        }
        "tap_text" -> acted(ctx, input, Screen.tapText(ctx, input.getString("text")))
        "wait_for_text" -> acted(ctx, input, Screen.waitForText(input.getString("text"), input.intOrNull("seconds") ?: 10))
        "type_text" -> acted(ctx, input, Screen.typeText(ctx, input.intOrNull("index"), input.getString("text"),
            input.optBoolean("append"), input.optBoolean("submit")))
        "scroll" -> acted(ctx, input, Screen.scroll(ctx, input.optString("direction", "down"), input.intOrNull("index")))
        "swipe" -> acted(ctx, input, Screen.swipe(ctx, input.getInt("x1"), input.getInt("y1"), input.getInt("x2"), input.getInt("y2"),
            input.optLong("duration_ms", 300)))
        "global_action" -> acted(ctx, input, Screen.global(ctx, input.getString("action")))
        "wait" -> {
            val s = input.optDouble("seconds", 1.0).let { if (it.isNaN()) 1.0 else it }.coerceIn(0.1, 15.0)
            Thread.sleep((s * 1000).toLong())
            ToolOut.text("Waited ${s}s")
        }
        "open_app" -> acted(ctx, input, PhoneOps.openApp(ctx, input.getString("name")))
        "open_settings" -> acted(ctx, input, PhoneOps.openSettings(ctx, input.getString("page")))
        else -> ToolOut.text(
            when (name) {
                "list_apps" -> PhoneOps.listApps(ctx)
                "launch_intent" -> PhoneOps.launchIntent(ctx, input)
                "find_contact" -> PhoneOps.findContact(ctx, input.getString("query"))
                "send_sms" -> PhoneOps.resolveNumber(ctx, input.getString("to")).let { PhoneOps.sendSms(ctx, it.first, it.second, input.getString("message")) }
                "read_sms" -> PhoneOps.readSms(ctx, input.optString("from").ifBlank { null }, (input.intOrNull("count") ?: 10).coerceIn(1, 50))
                "call" -> PhoneOps.resolveNumber(ctx, input.getString("to")).let { PhoneOps.call(ctx, it.first, it.second) }
                "phone_call" -> PhoneOps.phoneCall(ctx, input.getString("action"))
                "recent_calls" -> PhoneOps.recentCalls(ctx, (input.intOrNull("count") ?: 10).coerceIn(1, 50))
                "get_notifications" -> PhoneOps.notifications(ctx)
                "notification_action" -> PhoneOps.notificationAction(ctx, input.getString("key"), input.getString("action"),
                    input.optString("text"), input.optString("button"))
                "media_control" -> PhoneOps.media(ctx, input.getString("action"))
                "set_volume" -> PhoneOps.volume(ctx, input.optString("stream", "music"), input.intOrNull("level"),
                    input.optString("change").ifEmpty { null })
                "sound_mode" -> PhoneOps.soundMode(ctx, input.getString("mode"))
                "set_brightness" -> PhoneOps.setBrightness(ctx, input.intOrNull("percent"), input.boolOrNull("auto"))
                "flashlight" -> PhoneOps.torch(ctx, input.getBoolean("on"))
                "set_alarm" -> PhoneOps.setAlarm(ctx, input.getInt("hour"), input.getInt("minute"), input.optString("label"), input.optJSONArray("days"))
                "set_timer" -> PhoneOps.setTimer(ctx, input.getInt("seconds"), input.optString("label"))
                "calendar_events" -> Planner.list(ctx, input.optString("start"), input.intOrNull("days") ?: 1)
                "create_event" -> Planner.create(ctx, input)
                "delete_event" -> Planner.deleteEvent(ctx, input.getLong("event_id"))
                "tasks" -> Planner.tasks(input)
                "device_info" -> PhoneOps.deviceInfo(ctx)
                "get_location" -> PhoneOps.location(ctx)
                "set_clipboard" -> PhoneOps.setClipboard(ctx, input.getString("text"))
                else -> throw ToolError("Unknown tool: $name")
            }
        )
    }
}
