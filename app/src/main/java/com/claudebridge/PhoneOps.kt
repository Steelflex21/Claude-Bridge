package com.claudebridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

class NotificationWatcher : NotificationListenerService() {
    companion object {
        @Volatile var instance: NotificationWatcher? = null
    }

    override fun onListenerConnected() {
        instance = this
        EventLog.add("Notification access connected")
    }

    override fun onListenerDisconnected() {
        instance = null
    }
}

object PhoneOps {
    private val bg = Executors.newCachedThreadPool()
    private val smsIds = AtomicInteger()

    fun appLabel(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun lockNote(ctx: Context): String = Screen.wakeIfNeeded(ctx)?.let { "\n$it" } ?: ""

    // ------------------------------------------------------------------- apps

    private fun launchables(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(i, 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    fun listApps(ctx: Context): String =
        launchables(ctx).joinToString("\n") { "${it.first} — ${it.second}" }

    fun openApp(ctx: Context, name: String): String {
        val apps = launchables(ctx)
        val q = name.trim().lowercase()
        val hit = apps.firstOrNull { it.second.equals(q, true) }
            ?: apps.firstOrNull { it.first.lowercase() == q }
            ?: apps.firstOrNull { it.first.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) }
            ?: apps.firstOrNull { it.first.length > 2 && q.contains(it.first.lowercase()) }
            ?: throw ToolError("No app matching '$name'. Use list_apps to see what's installed.")
        val note = lockNote(ctx)
        val li = ctx.packageManager.getLaunchIntentForPackage(hit.second)
            ?: throw ToolError("${hit.first} can't be launched")
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        ctx.startActivity(li)
        Thread.sleep(1500)
        return "Opened ${hit.first} (${hit.second})$note"
    }

    fun launchIntent(ctx: Context, inp: JSONObject): String {
        val i = Intent()
        inp.optString("action").takeIf { it.isNotEmpty() }?.let { i.action = it }
        val data = inp.optString("data")
        val type = inp.optString("mime_type")
        when {
            data.isNotEmpty() && type.isNotEmpty() -> i.setDataAndType(Uri.parse(data), type)
            data.isNotEmpty() -> i.data = Uri.parse(data)
            type.isNotEmpty() -> i.type = type
        }
        val pkg = inp.optString("package")
        val cls = inp.optString("class_name")
        if (pkg.isNotEmpty() && cls.isNotEmpty()) i.setClassName(pkg, cls)
        else if (pkg.isNotEmpty()) i.setPackage(pkg)
        inp.optJSONArray("categories")?.let { arr -> for (k in 0 until arr.length()) i.addCategory(arr.getString(k)) }
        inp.optJSONObject("extras")?.let { ex ->
            for (k in ex.keys()) {
                when (val v = ex.get(k)) {
                    is Boolean -> i.putExtra(k, v)
                    is Int -> i.putExtra(k, v)
                    is Long -> i.putExtra(k, v)
                    is Double -> i.putExtra(k, v)
                    is JSONArray -> i.putExtra(k, Array(v.length()) { idx -> v.getString(idx) })
                    else -> i.putExtra(k, v.toString())
                }
            }
        }
        if (inp.optBoolean("broadcast")) {
            ctx.sendBroadcast(i)
            return "Broadcast sent"
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val note = lockNote(ctx)
        try {
            ctx.startActivity(i)
        } catch (e: ActivityNotFoundException) {
            throw ToolError("No app on this phone handles that intent")
        }
        Thread.sleep(1000)
        return ("Started ${i.action ?: ""} ${i.dataString ?: ""}").trim() + note
    }

    // ------------------------------------------------------- calls and texts

    private fun contacts(ctx: Context, q: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val name = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        val number = ContactsContract.CommonDataKinds.Phone.NUMBER
        ctx.contentResolver.query(uri, arrayOf(name, number), "$name LIKE ?", arrayOf("%$q%"), "$name ASC")
            ?.use { c ->
                while (c.moveToNext() && out.size < 20) {
                    val pair = c.getString(0).orEmpty() to c.getString(1).orEmpty()
                    if (out.none { it.second.filter(Char::isDigit) == pair.second.filter(Char::isDigit) }) out.add(pair)
                }
            }
        return out
    }

    fun findContact(ctx: Context, q: String): String {
        val r = contacts(ctx, q)
        return if (r.isEmpty()) "No contacts match '$q'" else r.joinToString("\n") { "${it.first}: ${it.second}" }
    }

    fun resolveNumber(ctx: Context, to: String): Pair<String, String> {
        val t = to.trim()
        if (Regex("^[+\\d\\s().-]{3,}$").matches(t)) return t to t.filter { it.isDigit() || it == '+' }
        val r = contacts(ctx, t)
        if (r.isEmpty()) throw ToolError("No contact named '$to'")
        val names = r.map { it.first }.distinct()
        val exact = r.filter { it.first.equals(t, true) }
        val pick = when {
            exact.size == 1 -> exact[0]
            names.size == 1 && r.size == 1 -> r[0]
            names.size == 1 -> throw ToolError("${names[0]} has several numbers: " + r.joinToString { it.second } + ". Ask which one or pass the number.")
            else -> throw ToolError("Several contacts match '$to': " + r.joinToString { "${it.first} (${it.second})" } + ". Ask which one.")
        }
        return pick.first to pick.second
    }

    /** Sends a text and waits for the phone's radio to say whether it really went out. */
    fun sendSms(ctx: Context, who: String, num: String, message: String): String {
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sms.divideMessage(message)
        val action = "com.claudebridge.SMS_SENT_" + smsIds.incrementAndGet()
        val latch = CountDownLatch(parts.size)
        val failure = AtomicInteger(Activity.RESULT_OK)
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (resultCode != Activity.RESULT_OK) failure.set(resultCode)
                latch.countDown()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rx, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        else ctx.registerReceiver(rx, IntentFilter(action))
        try {
            val sent = ArrayList<PendingIntent>()
            for (k in parts.indices) sent.add(
                PendingIntent.getBroadcast(ctx, k, Intent(action).setPackage(ctx.packageName),
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
            )
            sms.sendMultipartTextMessage(num, null, parts, sent, null)
            val reported = latch.await(25, TimeUnit.SECONDS)
            val code = failure.get()
            if (code != Activity.RESULT_OK) throw ToolError("The text to $who was NOT sent: " + when (code) {
                SmsManager.RESULT_ERROR_NO_SERVICE -> "no cell service"
                SmsManager.RESULT_ERROR_RADIO_OFF -> "airplane mode is on"
                SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "Android's texting limit was reached"
                else -> "error code $code"
            })
            return if (reported) "Text sent to $who" + (if (who == num) "" else " ($num)")
            else "The text to $who was handed to the phone, but it hasn't confirmed sending yet. Don't send it again without checking."
        } finally {
            try { ctx.unregisterReceiver(rx) } catch (_: Exception) {}
        }
    }

    private fun nameFor(ctx: Context, number: String): String = try {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: number
    } catch (_: Exception) {
        number
    }

    private fun ago(ms: Long): String {
        val m = (System.currentTimeMillis() - ms) / 60000
        return when {
            m < 1 -> "now"
            m < 60 -> "${m}m ago"
            m < 48 * 60 -> "${m / 60}h ago"
            else -> "${m / 1440}d ago"
        }
    }

    fun readSms(ctx: Context, from: String?, count: Int): String {
        val num = from?.let { resolveNumber(ctx, it).second }
        val out = ArrayList<String>()
        val names = HashMap<String, String>()
        ctx.contentResolver.query(
            Telephony.Sms.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE),
            null, null, Telephony.Sms.DATE + " DESC"
        )?.use { c ->
            var seen = 0
            while (c.moveToNext() && out.size < count && seen++ < 3000) {
                val addr = c.getString(0).orEmpty()
                @Suppress("DEPRECATION")
                if (num != null && !PhoneNumberUtils.compare(addr, num)) continue
                val who = names.getOrPut(addr) { nameFor(ctx, addr) }
                val dir = if (c.getInt(3) == Telephony.Sms.MESSAGE_TYPE_INBOX) "from $who" else "you to $who"
                out.add("${ago(c.getLong(2))} | $dir: ${c.getString(1).orEmpty().take(400)}")
            }
        }
        return if (out.isEmpty()) "No texts found. Chat (RCS) messages may only show in get_notifications or the Messages app."
        else out.joinToString("\n")
    }

    fun recentCalls(ctx: Context, count: Int): String {
        val out = ArrayList<String>()
        ctx.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
            null, null, CallLog.Calls.DATE + " DESC"
        )?.use { c ->
            while (c.moveToNext() && out.size < count) {
                val kind = when (c.getInt(1)) {
                    CallLog.Calls.INCOMING_TYPE -> "incoming"
                    CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                    CallLog.Calls.MISSED_TYPE -> "MISSED"
                    CallLog.Calls.REJECTED_TYPE -> "declined"
                    else -> "other"
                }
                val n = c.getString(0).orEmpty()
                out.add("${ago(c.getLong(2))} | $kind | ${nameFor(ctx, n)} ($n) | ${c.getLong(3)}s")
            }
        }
        return out.joinToString("\n").ifEmpty { "The call log is empty." }
    }

    fun call(ctx: Context, who: String, num: String): String {
        val i = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(num))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val note = lockNote(ctx)
        ctx.startActivity(i)
        return "Calling $who" + (if (who == num) "" else " ($num)") + note
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun phoneCall(ctx: Context, action: String): String {
        val tm = ctx.getSystemService(TelecomManager::class.java)
        if (ctx.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED)
            throw ToolError("Claude Bridge needs the Phone permission to do that.")
        if (action == "answer") {
            tm.acceptRingingCall()
            return "Answering the ringing call"
        }
        return if (tm.endCall()) "Call ended" else "There was no call to end"
    }

    // ------------------------------------------------------- clock and settings

    private fun startDirect(ctx: Context, i: Intent) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            throw ToolError("No app on this phone handles that")
        }
    }

    fun setAlarm(ctx: Context, hour: Int, minute: Int, label: String, days: JSONArray?): String {
        if (hour !in 0..23 || minute !in 0..59) throw ToolError("hour must be 0-23 and minute 0-59")
        val i = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        if (days != null && days.length() > 0) {
            val names = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat") // Calendar.SUNDAY is 1
            val list = ArrayList<Int>()
            for (k in 0 until days.length()) {
                val d = names.indexOf(days.getString(k).lowercase().take(3))
                if (d < 0) throw ToolError("Unknown day ${days.getString(k)}")
                list.add(d + 1)
            }
            i.putExtra(AlarmClock.EXTRA_DAYS, list)
        }
        startDirect(ctx, i)
        return "Asked the clock app to set an alarm for %02d:%02d".format(hour, minute)
    }

    fun setTimer(ctx: Context, seconds: Int, label: String): String {
        if (seconds !in 1..86400) throw ToolError("A timer can be 1 second to 24 hours")
        val i = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        if (label.isNotEmpty()) i.putExtra(AlarmClock.EXTRA_MESSAGE, label)
        startDirect(ctx, i)
        return "Asked the clock app to start a $seconds second timer"
    }

    fun setBrightness(ctx: Context, percent: Int?, auto: Boolean?): String {
        if (!Settings.System.canWrite(ctx)) throw ToolError("Claude Bridge needs \"Modify system settings\" (Permissions in the app).")
        val cr = ctx.contentResolver
        if (auto != null) Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
            if (auto) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        if (percent != null) {
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (percent.coerceIn(1, 100) * 255 / 100).coerceAtLeast(1))
        }
        return "Brightness " + (percent?.let { "set to about $it%" } ?: if (auto == true) "is automatic" else "is manual")
    }

    fun soundMode(ctx: Context, mode: String): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) throw ToolError("Claude Bridge needs Do Not Disturb access (Permissions in the app).")
        val am = ctx.getSystemService(AudioManager::class.java)
        when (mode) {
            "normal" -> am.ringerMode = AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> am.ringerMode = AudioManager.RINGER_MODE_VIBRATE
            "silent" -> am.ringerMode = AudioManager.RINGER_MODE_SILENT
            "dnd_on" -> nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            "dnd_off" -> nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            else -> throw ToolError("Unknown mode $mode")
        }
        return "Sound mode: ${mode.replace('_', ' ')}"
    }

    fun openSettings(ctx: Context, page: String): String {
        val a = when (page) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "mobile_data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "airplane_mode" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "main" -> Settings.ACTION_SETTINGS
            else -> throw ToolError("Unknown page $page")
        }
        val note = lockNote(ctx)
        startDirect(ctx, Intent(a))
        Thread.sleep(1000)
        return "Opened $page settings$note"
    }

    // ---------------------------------------------------------- notifications

    private fun watcher(): NotificationWatcher = NotificationWatcher.instance
        ?: throw ToolError("Notification access is off. The user needs to allow it for Claude Bridge.")

    fun notifications(ctx: Context): String {
        val list = (watcher().activeNotifications ?: emptyArray<StatusBarNotification>())
            .filter { it.packageName != ctx.packageName }
            .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .sortedByDescending { it.postTime }
            .take(30)
        if (list.isEmpty()) return "No notifications."
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        for (sbn in list) {
            val ex = sbn.notification.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))
                ?.toString().orEmpty()
            val mins = (now - sbn.postTime) / 60000
            sb.append("key=").append(sbn.key).append(" | ").append(appLabel(ctx, sbn.packageName))
                .append(" | ").append(if (mins < 1) "now" else "${mins}m ago")
            if (sbn.isOngoing) sb.append(" | ongoing")
            sb.append("\n  ").append(title)
            if (text.isNotEmpty()) sb.append(": ").append(text.take(300))
            @Suppress("DEPRECATION")
            val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (msgs != null && msgs.size > 1) {
                for (m in msgs.takeLast(4)) {
                    val b = m as? Bundle ?: continue
                    sb.append("\n    ").append(b.getCharSequence("sender") ?: "").append(": ")
                        .append(b.getCharSequence("text")?.toString()?.take(200) ?: "")
                }
            }
            val actions = sbn.notification.actions
            if (actions != null && actions.isNotEmpty()) {
                sb.append("\n  buttons: ").append(actions.joinToString { a ->
                    a.title.toString() + if (a.remoteInputs?.isNotEmpty() == true) " (reply)" else ""
                })
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    private fun find(key: String): StatusBarNotification =
        (watcher().activeNotifications ?: emptyArray<StatusBarNotification>()).firstOrNull { it.key == key }
            ?: throw ToolError("That notification is gone. Call get_notifications again.")

    /** App name and title (usually the sender) of a notification. */
    fun notificationTitle(ctx: Context, key: String): Pair<String, String> {
        val sbn = find(key)
        return appLabel(ctx, sbn.packageName) to
            sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
    }

    /** The full title of the button that a press would really hit. */
    fun notificationButton(key: String, button: String): String =
        pickButton(find(key).notification.actions ?: emptyArray<Notification.Action>(), button).title.toString()

    private fun pickButton(actions: Array<Notification.Action>, button: String): Notification.Action {
        if (button.isBlank()) throw ToolError("Give the button's title")
        return actions.firstOrNull { it.title?.toString()?.equals(button, true) == true }
            ?: actions.firstOrNull { it.title?.toString()?.contains(button, true) == true }
            ?: throw ToolError("No button '$button'. Buttons: " + actions.joinToString { it.title.toString() })
    }

    /** Newest conversations as sender to text, for the dashboard relay. */
    fun messages(): List<Pair<String, String>> = (NotificationWatcher.instance?.activeNotifications ?: emptyArray<StatusBarNotification>())
        .filter { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
        .filter { it.notification.category == Notification.CATEGORY_MESSAGE || it.notification.extras.containsKey(Notification.EXTRA_MESSAGES) }
        .sortedByDescending { it.postTime }
        .mapNotNull { sbn ->
            val ex = sbn.notification.extras
            val who = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (who.isEmpty() && text.isEmpty()) null else who to text
        }.distinct().take(5)

    private fun sendPi(ctx: Context, pi: PendingIntent, fill: Intent?) {
        val opts: Bundle? = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else null
        pi.send(ctx, 0, fill, null, null, null, opts)
    }

    fun notificationAction(ctx: Context, key: String, action: String, text: String, button: String): String {
        val w = watcher()
        val sbn = find(key)
        val n = sbn.notification
        val actions = n.actions ?: emptyArray<Notification.Action>()
        when (action) {
            "open" -> {
                val pi = n.contentIntent ?: throw ToolError("This notification has nothing to open")
                lockNote(ctx)
                sendPi(ctx, pi, null)
                Thread.sleep(1200)
                return "Opened the ${appLabel(ctx, sbn.packageName)} notification"
            }
            "dismiss" -> {
                w.cancelNotification(key)
                return "Dismissed"
            }
            "reply" -> {
                if (text.isBlank()) throw ToolError("Reply text is empty")
                val a = actions.firstOrNull {
                    it.remoteInputs?.isNotEmpty() == true && it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
                } ?: actions.firstOrNull { it.remoteInputs?.isNotEmpty() == true }
                ?: throw ToolError("This notification has no reply box. Open the app instead.")
                val inputs: Array<RemoteInput> = a.remoteInputs
                val intent = Intent()
                val results = Bundle()
                for (ri in inputs) results.putCharSequence(ri.resultKey, text)
                RemoteInput.addResultsToIntent(inputs, intent, results)
                sendPi(ctx, a.actionIntent, intent)
                return "Replied in ${appLabel(ctx, sbn.packageName)}: \"${text.take(80)}\""
            }
            "press" -> {
                val a = pickButton(actions, button)
                sendPi(ctx, a.actionIntent, null)
                return "Pressed ${a.title}"
            }
        }
        throw ToolError("Unknown action $action")
    }

    // ------------------------------------------------------------------ media

    private fun sessions(ctx: Context): List<MediaController> {
        val msm = ctx.getSystemService(MediaSessionManager::class.java)
        return try {
            msm.getActiveSessions(ComponentName(ctx, NotificationWatcher::class.java))
        } catch (e: SecurityException) {
            throw ToolError("Media control needs notification access for Claude Bridge.")
        }
    }

    /** Title, artist and whether it's playing; null when there is no player. */
    fun nowPlaying(ctx: Context): Triple<String, String, Boolean>? {
        val cs = try { sessions(ctx) } catch (_: ToolError) { return null }
        val c = cs.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: cs.firstOrNull() ?: return null
        val title = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        if (title.isEmpty()) return null
        return Triple(title, c.metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            c.playbackState?.state == PlaybackState.STATE_PLAYING)
    }

    fun media(ctx: Context, action: String): String {
        val cs = sessions(ctx)
        val c = cs.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: cs.firstOrNull()
        if (c == null) {
            if (action == "status") return "Nothing is playing."
            val code = when (action) {
                "play", "toggle" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                else -> KeyEvent.KEYCODE_MEDIA_STOP
            }
            val am = ctx.getSystemService(AudioManager::class.java)
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            return "No active player; sent a media $action key. Open a music app if nothing starts."
        }
        val t = c.transportControls
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        when (action) {
            "play" -> t.play()
            "pause" -> t.pause()
            "toggle" -> if (playing) t.pause() else t.play()
            "next" -> t.skipToNext()
            "previous" -> t.skipToPrevious()
            "stop" -> t.stop()
        }
        if (action != "status") Thread.sleep(700)
        val md = c.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = (md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty()
        val state = when (c.playbackState?.state) {
            PlaybackState.STATE_PLAYING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            PlaybackState.STATE_STOPPED -> "stopped"
            PlaybackState.STATE_BUFFERING -> "buffering"
            else -> "idle"
        }
        return "${appLabel(ctx, c.packageName)} $state: $title${if (artist.isNotEmpty()) " — $artist" else ""}"
    }

    fun volume(ctx: Context, stream: String, level: Int?, change: String?): String {
        val am = ctx.getSystemService(AudioManager::class.java)
        val s = when (stream) {
            "ring" -> AudioManager.STREAM_RING
            "notification" -> AudioManager.STREAM_NOTIFICATION
            "alarm" -> AudioManager.STREAM_ALARM
            "call" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(s)
        when (change) {
            "up" -> am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, 0)
            "down" -> am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, 0)
            "mute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
            "unmute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, 0)
            else -> {
                val l = level ?: throw ToolError("Give level (0-100) or change")
                am.setStreamVolume(s, (max * l.coerceIn(0, 100) / 100.0).roundToInt(), 0)
            }
        }
        return "${stream.ifEmpty { "music" }} volume is ${am.getStreamVolume(s) * 100 / max}%"
    }

    fun torch(ctx: Context, on: Boolean): String {
        val cm = ctx.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: throw ToolError("No flashlight")
        cm.setTorchMode(id, on)
        return "Flashlight ${if (on) "on" else "off"}"
    }

    fun deviceInfo(ctx: Context): String {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            else -> "connected"
        }
        val dnd = when (ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_ALL -> "off"
            else -> "on"
        }
        return """Time: ${ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME)}
Battery: $pct%${if (bm.isCharging) " (charging)" else ""}
Network: $net
Screen: ${if (pm.isInteractive) "on" else "off"}, ${if (km.isKeyguardLocked) "locked" else "unlocked"}
Do not disturb: $dnd
Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}
Screen control: ${if (PhoneA11yService.instance != null) "on" else "OFF"}, notification access: ${if (NotificationWatcher.instance != null) "on" else "OFF"}"""
    }

    @SuppressLint("MissingPermission")
    fun location(ctx: Context): String {
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) throw ToolError("Location permission isn't granted to Claude Bridge.")
        val lm = ctx.getSystemService(LocationManager::class.java)
        var best: Location? = null
        for (p in lm.getProviders(true)) {
            val l = try { lm.getLastKnownLocation(p) } catch (_: Exception) { null } ?: continue
            val b = best
            if (b == null || l.time > b.time) best = l
        }
        val cached = best
        if (cached == null || System.currentTimeMillis() - cached.time > 5 * 60_000) {
            val provider = when {
                Build.VERSION.SDK_INT >= 31 && lm.allProviders.contains(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> LocationManager.GPS_PROVIDER
            }
            val latch = CountDownLatch(1)
            var fresh: Location? = null
            try {
                lm.getCurrentLocation(provider, CancellationSignal(), bg) { l ->
                    fresh = l
                    latch.countDown()
                }
                latch.await(15, TimeUnit.SECONDS)
            } catch (_: Exception) {
            }
            fresh?.let { best = it }
        }
        val loc = best ?: throw ToolError("Location unavailable. Is location turned on?")
        val addr = try {
            @Suppress("DEPRECATION")
            Geocoder(ctx).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.getAddressLine(0)
        } catch (_: Exception) {
            null
        }
        val age = (System.currentTimeMillis() - loc.time) / 1000
        return "Lat ${"%.5f".format(loc.latitude)}, lon ${"%.5f".format(loc.longitude)} " +
            "(±${loc.accuracy.roundToInt()} m, ${age}s old)" + (addr?.let { "\nNear: $it" } ?: "")
    }

    fun setClipboard(ctx: Context, text: String): String {
        onMain {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("claude", text))
        }
        return "Copied to clipboard"
    }
}
