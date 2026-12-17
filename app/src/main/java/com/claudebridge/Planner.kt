package com.claudebridge

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Calendar events (the phone's own calendars, which sync as usual) and a simple task list. */
object Planner {
    private val time = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val day = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)

    class Event(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean,
                val location: String, val calendar: String) {
        val date: LocalDate get() = Instant.ofEpochMilli(begin).atZone(if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()).toLocalDate()
        private fun t(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(time)
        val clock: String get() = if (allDay) "all day" else t(begin)
        val span: String get() = if (allDay) "all day" else "${t(begin)} to ${t(end)}"
    }

    fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun need(ctx: Context) {
        if (!allowed(ctx) || ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED)
            throw ToolError("Claude Bridge needs the Calendar permission.")
    }

    fun events(ctx: Context, from: Long, to: Long): List<Event> {
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, to)
        }.build()
        val cols = arrayOf(
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME
        )
        val out = ArrayList<Event>()
        ctx.contentResolver.query(uri, cols, CalendarContract.Instances.VISIBLE + "=1", null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext() && out.size < 100) out.add(
                Event(c.getLong(0), c.getString(1) ?: "(no title)", c.getLong(2), c.getLong(3), c.getInt(4) == 1,
                    c.getString(5).orEmpty(), c.getString(6).orEmpty())
            )
        }
        return out
    }

    private fun date(s: String): LocalDate = try {
        LocalDate.parse(s.take(10))
    } catch (_: Exception) {
        throw ToolError("Dates must look like 2026-12-31, not '$s'")
    }

    private fun dateTime(s: String): LocalDateTime = try {
        LocalDateTime.parse(s.trim().replace(' ', 'T').take(19))
    } catch (_: Exception) {
        throw ToolError("Times must look like 2026-12-31T15:30 (local time), not '$s'")
    }

    fun list(ctx: Context, start: String, days: Int): String {
        need(ctx)
        val first = if (start.isEmpty()) LocalDate.now() else date(start)
        val last = first.plusDays(days.coerceIn(1, 90).toLong())
        val z = ZoneId.systemDefault()
        val ev = events(ctx, first.atStartOfDay(z).toInstant().toEpochMilli(), last.atStartOfDay(z).toInstant().toEpochMilli() - 1)
            .filter { it.date >= first || !it.allDay }
        if (ev.isEmpty()) return "No events from $first for $days day(s)."
        return ev.joinToString("\n") {
            "event_id=${it.id} | ${it.date.format(day)}, ${it.span} | ${it.title}" +
                (if (it.location.isEmpty()) "" else " @ ${it.location}") + " [${it.calendar}]"
        }
    }

    private fun pickCalendar(ctx: Context, name: String): Pair<Long, String> {
        val cols = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CalendarContract.Calendars.IS_PRIMARY)
        val all = ArrayList<Triple<Long, String, Boolean>>()
        ctx.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI, cols,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + ">=" + CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR +
                " AND " + CalendarContract.Calendars.VISIBLE + "=1", null, null
        )?.use { c -> while (c.moveToNext()) all.add(Triple(c.getLong(0), c.getString(1).orEmpty(), c.getInt(2) == 1)) }
        if (all.isEmpty()) throw ToolError("There is no calendar on this phone that can be written to.")
        val hit = if (name.isNotEmpty()) all.firstOrNull { it.second.contains(name, true) }
            ?: throw ToolError("No calendar '$name'. Calendars: " + all.joinToString { it.second })
        else all.firstOrNull { it.third } ?: all[0]
        return hit.first to hit.second
    }

    fun create(ctx: Context, inp: JSONObject): String {
        need(ctx)
        val title = inp.getString("title")
        val allDay = inp.optBoolean("all_day")
        val (cal, calName) = pickCalendar(ctx, inp.optString("calendar"))
        val begin: Long
        val end: Long
        if (allDay) {
            val d = date(inp.getString("start"))
            val e = inp.optString("end").let { if (it.isEmpty()) d else date(it) }.let { if (it < d) d else it }
            begin = d.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            end = e.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        } else {
            val z = ZoneId.systemDefault()
            val s = dateTime(inp.getString("start"))
            val e = inp.optString("end").let { if (it.isEmpty()) s.plusMinutes(inp.optLong("duration_minutes", 60)) else dateTime(it) }
            if (!e.isAfter(s)) throw ToolError("The end must be after the start")
            begin = s.atZone(z).toInstant().toEpochMilli()
            end = e.atZone(z).toInstant().toEpochMilli()
        }
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, cal)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DTSTART, begin)
            put(CalendarContract.Events.DTEND, end)
            put(CalendarContract.Events.ALL_DAY, if (allDay) 1 else 0)
            put(CalendarContract.Events.EVENT_TIMEZONE, if (allDay) "UTC" else ZoneId.systemDefault().id)
            inp.optString("location").takeIf { it.isNotEmpty() }?.let { put(CalendarContract.Events.EVENT_LOCATION, it) }
            inp.optString("notes").takeIf { it.isNotEmpty() }?.let { put(CalendarContract.Events.DESCRIPTION, it) }
        }
        val uri = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: throw ToolError("The calendar refused the event")
        val id = ContentUris.parseId(uri)
        val remind = inp.optInt("reminder_minutes", -1)
        if (remind >= 0) ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, ContentValues().apply {
            put(CalendarContract.Reminders.EVENT_ID, id)
            put(CalendarContract.Reminders.MINUTES, remind)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        })
        Relay.poke()
        val e = Event(id, title, begin, end, allDay, "", calName)
        return "Added \"$title\", ${e.date.format(day)}, ${e.span}, to $calName (event_id=$id)"
    }

    fun describe(ctx: Context, id: Long): String {
        need(ctx)
        ctx.contentResolver.query(
            ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
            arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.ALL_DAY, CalendarContract.Events.RRULE),
            null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                val e = Event(id, c.getString(0) ?: "(no title)", c.getLong(1), c.getLong(1), c.getInt(2) == 1, "", "")
                return if (c.getString(3).isNullOrEmpty()) "${e.title}, ${e.date.format(day)} ${e.clock}" else "${e.title} (every repeat of it)"
            }
        }
        throw ToolError("There is no event $id. Use calendar_events.")
    }

    fun deleteEvent(ctx: Context, id: Long): String {
        val what = describe(ctx, id)
        val n = ctx.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null)
        Relay.poke()
        return if (n > 0) "Deleted $what" else throw ToolError("The calendar didn't delete it")
    }

    /** Short lines for the next day, for the dashboard. */
    fun agenda(ctx: Context): List<String> {
        if (!allowed(ctx)) return emptyList()
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        return events(ctx, now, now + 24 * 3600_000L).filter { !it.allDay || it.date == today }.take(6)
            .map { (if (it.date > today) "Tmrw " else "") + "${it.clock} ${it.title}" }
    }

    // ------------------------------------------------------------------ tasks

    @Synchronized
    fun tasks(inp: JSONObject): String {
        val arr = JSONArray(Prefs.tasksJson)
        val all = (0 until arr.length()).map { arr.getJSONObject(it) }.toMutableList()
        fun pick(): JSONObject {
            if (inp.has("id")) return all.firstOrNull { it.getInt("id") == inp.getInt("id") } ?: throw ToolError("No task ${inp.getInt("id")}")
            val q = inp.optString("text")
            val hits = if (q.isEmpty()) emptyList() else all.filter { it.getString("text").contains(q, true) && !it.optBoolean("done") }
            return hits.singleOrNull() ?: throw ToolError(if (hits.isEmpty()) "No open task matches '$q'" else "Several match: " + hits.joinToString { it.getString("text") })
        }
        val msg = when (inp.getString("action")) {
            "list" -> ""
            "add" -> {
                val text = inp.optString("text").trim().ifEmpty { throw ToolError("Give the task's text") }
                all.add(JSONObject().put("id", (all.maxOfOrNull { it.getInt("id") } ?: 0) + 1).put("text", text).put("done", false))
                "Added \"$text\".\n"
            }
            "done" -> pick().let { it.put("done", true); "Finished \"${it.getString("text")}\".\n" }
            "reopen" -> {
                if (!inp.has("id")) throw ToolError("Give the task's id")
                pick().let { it.put("done", false); "Reopened \"${it.getString("text")}\".\n" }
            }
            "remove" -> pick().let { all.remove(it); "Removed \"${it.getString("text")}\".\n" }
            else -> throw ToolError("Unknown action")
        }
        // Keep the last 20 finished ones.
        val done = all.filter { it.optBoolean("done") }
        if (done.size > 20) all.removeAll(done.dropLast(20).toSet())
        Prefs.tasksJson = JSONArray(all).toString()
        if (msg.isNotEmpty()) Relay.poke()
        val list = all.joinToString("\n") { "id=${it.getInt("id")} [${if (it.optBoolean("done")) "x" else " "}] ${it.getString("text")}" }
        return msg + list.ifEmpty { "The task list is empty." }
    }

    @Synchronized
    fun openTasks(): List<String> {
        val arr = JSONArray(Prefs.tasksJson)
        return (0 until arr.length()).map { arr.getJSONObject(it) }.filter { !it.optBoolean("done") }.map { it.getString("text") }.take(6)
    }
}
