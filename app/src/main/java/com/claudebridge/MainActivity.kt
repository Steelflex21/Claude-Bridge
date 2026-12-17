package com.claudebridge

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.app.NotificationManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var page: LinearLayout
    private lateinit var card: LinearLayout

    private lateinit var stateTv: TextView
    private lateinit var detailTv: TextView
    private lateinit var restartBanner: LinearLayout
    private lateinit var startBtn: TextView
    private lateinit var stopBtn: TextView
    private lateinit var restartBtn: TextView
    private val modelBtns = HashMap<Model, TextView>()
    private lateinit var modelTv: TextView
    private lateinit var urlBox: LinearLayout
    private lateinit var tokenTv: TextView
    private lateinit var permBox: LinearLayout
    private lateinit var relayTv: TextView
    private lateinit var logTv: TextView

    private val night get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val cBg get() = if (night) 0xFF1A1917.toInt() else 0xFFF6F4EF.toInt()
    private val cCard get() = if (night) 0xFF262522.toInt() else Color.WHITE
    private val cField get() = if (night) 0xFF33312D.toInt() else 0xFFEFECE5.toInt()
    private val cText get() = if (night) 0xFFF1EEE7.toInt() else 0xFF24221E.toInt()
    private val cSoft get() = if (night) 0xFFB5B0A5.toInt() else 0xFF68635A.toInt()
    private val cAccent = 0xFFB5532F.toInt()
    private val cGood get() = if (night) 0xFF7CC08A.toInt() else 0xFF2C7A40.toInt()
    private val cBad get() = if (night) 0xFFF0907C.toInt() else 0xFFB3341D.toInt()

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (Prefs.serverOn && AgentService.state != AgentService.State.RUNNING) AgentService.start(this)

        page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(40))
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
            addView(page)
        })
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        serverCard()
        modelCard()
        tryCard()
        evenCard()
        permissionsCard()
        termuxCard()
        settingsCard()
        relayCard()
        logCard()
    }

    // ----------------------------------------------------------------- cards

    private fun serverCard() {
        newCard("Claude Bridge")
        stateTv = text("", 20f, bold = true).also { card.addView(it) }
        detailTv = text("", 14f, cSoft).also { card.addView(it) }
        restartBanner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(cField, 10)
            setPadding(dp(12), dp(8), dp(12), dp(12))
            addView(text("Your new port or network setting isn't live yet. Restart the server to use it.", 14f))
            addView(button("Restart now", true) { AgentService.restart(this@MainActivity) })
        }
        card.addView(restartBanner, lp().apply { topMargin = dp(8) })
        startBtn = button("Start", true) { AgentService.start(this) }
        stopBtn = button("Stop") { AgentService.stop(this) }
        restartBtn = button("Restart") { AgentService.restart(this) }
        row(startBtn, stopBtn, restartBtn)
        note("Stop also cancels what Claude is doing, and stays stopped until you press Start or restart the phone. You can also use the notification, the Quick Settings tile, or say \"restart the bridge\".")
    }

    private fun modelCard() {
        newCard("Model")
        for (m in Model.entries) modelBtns[m] = button(m.label) { Agent.switchModel(m); refresh() }
        row(*Model.entries.map { modelBtns.getValue(it) }.toTypedArray())
        modelTv = text("", 14f, cSoft).also { card.addView(it) }
        note("Changes apply to your next request, with no restart. By voice: \"switch to Opus\", \"use Haiku\", \"which model\".")
    }

    private fun tryCard() {
        newCard("Try it here")
        val q = field("", "What's on my calendar today?", lines = 2)
        val out = text("", 15f)
        row(button("Send", true) {
            val s = q.text.toString().trim()
            if (s.isEmpty()) return@button
            q.setText("")
            out.text = "Working…"
            thread {
                val r = Agent.handle(s, emptyList(), Prefs.budgetSec * 1000L)
                runOnUiThread { out.text = r; refresh() }
            }
        }, button("Stop task") { out.text = if (Agent.cancel()) "Stopped." else "Nothing is running." })
        card.addView(out)
    }

    private fun evenCard() {
        newCard("Connect the Even app")
        note("In the Even app, open the custom agent settings in Even AI and enter this URL and token.")
        urlBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(urlBox)
        label("Token")
        tokenTv = text("", 14f, mono = true).also { card.addView(it) }
        row(button("Copy token") { copy(Prefs.token) }, button("New token") {
            Prefs.token = Prefs.newToken("cb_")
            refresh()
            toast("The old token no longer works. Put the new one in the Even app.")
        })
    }

    private fun permissionsCard() {
        newCard("What Claude can control")
        permBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(permBox)
        note("A phone locked with a PIN can't be unlocked by any app. For hands-free use, look for Extend Unlock (Smart Lock) in your lock screen settings and add your glasses as a trusted device.")
    }

    private fun termuxCard() {
        newCard("Claude Code setup")
        note("Uses your Claude plan. Install Termux from F-Droid, open it, and run these one at a time:")
        val setup = "pkg update && pkg install -y nodejs git ripgrep procps\n" +
            "npm install -g @anthropic-ai/claude-code@2.1.112\n" +
            "echo 'export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0' >> ~/.bashrc\n" +
            "mkdir -p ~/.termux && echo allow-external-apps=true >> ~/.termux/termux.properties\n" +
            "termux-reload-settings\n" +
            "claude"
        card.addView(text(setup, 12f, mono = true).apply { background = round(cField, 8); setPadding(dp(10), dp(8), dp(10), dp(8)) })
        val result = text("", 14f)
        row(button("Copy") { copy(setup) }, button("Open Termux") {
            packageManager.getLaunchIntentForPackage(Termux.PKG)?.let { startActivity(it) } ?: toast("Termux isn't installed")
        }, button("Check", true) {
            result.text = "Checking…"
            thread { val r = Termux.check(applicationContext); runOnUiThread { result.text = r } }
        })
        card.addView(result)
        note("The last command opens Claude Code: log in with your Claude subscription, then type /exit. Version 2.1.112 is the last one that runs directly on Android. Don't set an ANTHROPIC_API_KEY.")
    }

    private fun settingsCard() {
        newCard("Settings")
        val confirm = switch("Ask before sending, calling, buying or deleting", Prefs.confirmActions)
        note("The app holds these until you say yes. A text or call you fully dictate (\"text Sam I'm on my way\") goes straight out.")
        val coding = switch("Let Claude run commands in Termux", Prefs.codingTools)
        note("Needed for coding. The confirmation check can't see inside Termux commands, so turn this off if you don't code by voice.")
        label("Seconds to wait before answering \"On it\"")
        val budget = field(Prefs.budgetSec.toString(), "30", number = true)
        label("Longest reply, in characters")
        val maxChars = field(Prefs.maxReplyChars.toString(), "600", number = true)
        label("Extra instructions for Claude")
        val extra = field(Prefs.extraInstructions, "My wife is Sam. I prefer Delta.", lines = 2)

        label("Port (needs a restart)")
        val port = field(Prefs.port.toString(), "8787", number = true)
        val lan = switch("Allow other devices on Wi-Fi or VPN (needs a restart)", Prefs.lanAccess)
        note("The connection isn't encrypted, so only use this on a network you trust.")
        val auto = switch("Start when the phone boots", Prefs.autostart)

        label("Exact model names (optional)")
        note("Leave blank to use Claude Code's own choice for each button.")
        val ids = Model.entries.associateWith { field(Prefs.modelId(it), "${it.label}: blank = automatic") }
        label("Extra Claude Code flags (optional)")
        val flags = field(Prefs.extraFlags, "")

        row(button("Save", true) {
            val p = port.text.toString().toIntOrNull()
            if (p == null || p !in 1024..65535) return@button toast("The port must be between 1024 and 65535")
            Prefs.confirmActions = confirm.isChecked
            Prefs.codingTools = coding.isChecked
            Prefs.budgetSec = budget.text.toString().toIntOrNull() ?: 30
            Prefs.maxReplyChars = maxChars.text.toString().toIntOrNull() ?: 600
            Prefs.extraInstructions = extra.text.toString()
            Prefs.port = p
            Prefs.lanAccess = lan.isChecked
            Prefs.autostart = auto.isChecked
            ids.forEach { (m, f) -> Prefs.setModelId(m, f.text.toString()) }
            Prefs.extraFlags = flags.text.toString()
            refresh()
            if (AgentService.needsRestart) {
                toast("Saved. Restart the server to use the new port or network setting.")
                (page.parent as ScrollView).smoothScrollTo(0, 0)
            } else toast("Saved. Changes are live.")
        })
    }

    private fun relayCard() {
        newCard("Dashboard widget relay")
        note("Sends your agenda, tasks, messages and music to your own Cloudflare Worker for the Dashboard B widget. Leave the address blank to turn it off.")
        val url = field(Prefs.relayUrl, "https://dashboard-relay.yourname.workers.dev")
        val msgs = switch("Include message previews", Prefs.relayMessages)
        relayTv = text("", 14f).also { card.addView(it) }
        row(button("Save and send now", true) {
            Prefs.relayUrl = url.text.toString()
            Prefs.relayMessages = msgs.isChecked
            relayTv.text = "Sending…"
            Relay.sendNow(this) { s -> runOnUiThread { relayTv.text = s } }
        })
        row(button("Copy write key") { copy(Prefs.relayWriteKey) }, button("Copy read key") { copy(Prefs.relayReadKey) })
    }

    private fun logCard() {
        newCard("Activity")
        logTv = text("", 12f, mono = true).also { card.addView(it) }
    }

    // ------------------------------------------------------------------ state

    override fun onResume() {
        super.onResume()
        EventLog.listener = { runOnUiThread { logTv.text = EventLog.text() } }
        AgentService.onChange = { runOnUiThread { refresh() } }
        refresh()
    }

    override fun onPause() {
        EventLog.listener = null
        AgentService.onChange = null
        super.onPause()
    }

    private fun refresh() {
        val st = AgentService.state
        val running = st == AgentService.State.RUNNING
        stateTv.text = when (st) {
            AgentService.State.RUNNING -> "● Running"
            AgentService.State.STARTING -> "Starting…"
            AgentService.State.STOPPING -> "Stopping…"
            AgentService.State.STOPPED -> "○ Stopped"
            AgentService.State.ERROR -> "○ Couldn't start"
        }
        stateTv.setTextColor(if (running) cGood else if (st == AgentService.State.ERROR) cBad else cText)
        detailTv.text = when (st) {
            AgentService.State.RUNNING -> "Port ${AgentService.activePort}, started " +
                SimpleDateFormat("h:mm:ss a", Locale.US).format(Date(AgentService.startedAt)) + "\n${Agent.status}"
            AgentService.State.ERROR -> AgentService.lastError.orEmpty()
            AgentService.State.STOPPED -> "Claude can't hear you until you press Start."
            else -> ""
        }
        restartBanner.visibility = if (AgentService.needsRestart) View.VISIBLE else View.GONE
        val moving = st == AgentService.State.STARTING || st == AgentService.State.STOPPING
        enable(startBtn, !running && !moving)
        enable(stopBtn, running || st == AgentService.State.STARTING)
        enable(restartBtn, !moving)

        for ((m, b) in modelBtns) {
            val on = m == Prefs.model
            b.background = round(if (on) cAccent else cField, 10)
            b.setTextColor(if (on) Color.WHITE else cText)
            b.contentDescription = m.label + if (on) ", selected" else ""
        }
        modelTv.text = "${Prefs.model.label}: ${Prefs.model.blurb}." + (Agent.lastModel?.let { "\nLast answer came from $it." } ?: "")

        tokenTv.text = Prefs.token
        urlBox.removeAllViews()
        val port = if (running) AgentService.activePort else Prefs.port
        val urls = arrayListOf("On this phone" to "127.0.0.1")
        if (Prefs.lanAccess) urls.addAll(ipv4s())
        for ((name, ip) in urls) {
            val u = "http://$ip:$port/v1/chat/completions"
            urlBox.addView(text(name, 14f, cSoft))
            urlBox.addView(text(u, 14f, mono = true))
            urlBox.addView(button("Copy URL") { copy(u) }, lp().apply { topMargin = dp(6); bottomMargin = dp(6) })
        }
        permissions()
        relayTv.text = Relay.status
        logTv.text = EventLog.text()
    }

    private fun permissions() {
        permBox.removeAllViews()
        fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        fun page(action: String) = Intent(action, Uri.parse("package:$packageName"))
        fun group(name: String, code: Int, vararg p: String) {
            val missing = p.filterNot { has(it) }.toTypedArray()
            perm(name, missing.isEmpty()) {
                // Android stops showing the prompt after two refusals; then App info is the only way.
                if (asked.contains(code) && missing.none { shouldShowRequestPermissionRationale(it) }) open(page(Settings.ACTION_APPLICATION_DETAILS_SETTINGS))
                else { asked.add(code); requestPermissions(missing, code) }
            }
        }
        if (Termux.installed(this)) group("Run Claude Code in Termux (required)", 1, Termux.PERMISSION)
        else perm("Termux installed (required)", false) { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/"))) }
        val a11y = PhoneA11yService.instance != null
        perm("See and tap the screen", a11y, "Accessibility → Claude Bridge phone control. If it says \"restricted setting\", use App info → ⋮ → Allow restricted settings first.") {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val notif = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().contains("$packageName/")
        perm("Notifications and media", notif) { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        perm("Open apps from the background", Settings.canDrawOverlays(this)) { open(page(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        val pm = getSystemService(PowerManager::class.java)
        perm("Keep running", pm.isIgnoringBatteryOptimizations(packageName), "On Samsung, also set Battery to Unrestricted in App info.") {
            open(page(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS))
        }
        group("Texts", 2, Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS)
        group("Calls", 3, Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CALL_LOG)
        group("Contacts", 4, Manifest.permission.READ_CONTACTS)
        group("Calendar", 5, Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        group("Location", 6, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (has(Manifest.permission.ACCESS_FINE_LOCATION)) group("Location with the screen off", 7, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) group("Show results as notifications", 8, Manifest.permission.POST_NOTIFICATIONS)
        perm("Brightness", Settings.System.canWrite(this)) { open(page(Settings.ACTION_MANAGE_WRITE_SETTINGS)) }
        perm("Silent mode and Do Not Disturb", getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) {
            open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        permBox.addView(button("App info") { open(page(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)) }, lp().apply { topMargin = dp(8) })
    }

    private val asked = HashSet<Int>()

    private fun open(i: Intent) {
        try { startActivity(i) } catch (_: Exception) { toast("This phone doesn't have that settings page") }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun ipv4s(): List<Pair<String, String>> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { nic ->
            nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map {
                val ip = it.hostAddress.orEmpty()
                (if (nic.name.startsWith("wlan")) "Wi-Fi" else if (nic.name.startsWith("tun")) "VPN" else nic.name) to ip
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    // --------------------------------------------------------------- widgets

    private fun lp(w: Int = MATCH_PARENT) = LinearLayout.LayoutParams(w, WRAP_CONTENT)

    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun newCard(title: String) {
        card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(cCard, 14)
            setPadding(dp(16), dp(14), dp(16), dp(16))
            addView(text(title, 18f, bold = true))
        }
        page.addView(card, lp().apply { bottomMargin = dp(12) })
    }

    private fun text(s: String, size: Float = 15f, color: Int = cText, bold: Boolean = false, mono: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(color)
        setTextIsSelectable(mono)
        if (mono) typeface = Typeface.MONOSPACE
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun note(s: String) = card.addView(text(s, 13f, cSoft))
    private fun label(s: String) = card.addView(text(s, 14f, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) })

    private fun button(s: String, main: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = s
        textSize = 15f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (main) Color.WHITE else cText)
        background = round(if (main) cAccent else cField, 10)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun enable(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.4f
    }

    private fun row(vararg views: View) {
        val r = LinearLayout(this)
        views.forEachIndexed { i, v ->
            r.addView(v, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (i > 0) marginStart = dp(8) })
        }
        card.addView(r, lp().apply { topMargin = dp(8); bottomMargin = dp(6) })
    }

    private fun field(value: String, hint: String, number: Boolean = false, lines: Int = 1) = EditText(this).apply {
        setText(value)
        this.hint = hint
        textSize = 15f
        setTextColor(cText)
        setHintTextColor(cSoft)
        background = round(cField, 8)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        inputType = when {
            number -> InputType.TYPE_CLASS_NUMBER
            lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        minLines = lines
    }.also { card.addView(it, lp().apply { bottomMargin = dp(4) }) }

    @Suppress("DEPRECATION")
    private fun switch(label: String, on: Boolean) = Switch(this).apply {
        text = label
        textSize = 15f
        setTextColor(cText)
        isChecked = on
        minHeight = dp(48)
    }.also { card.addView(it, lp()) }

    private fun perm(name: String, ok: Boolean, help: String? = null, fix: () -> Unit) {
        val r = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        r.addView(text((if (ok) "✓  " else "✗  ") + name, 15f, if (ok) cGood else cBad), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (!ok) r.addView(button("Allow") { fix() }, LinearLayout.LayoutParams(dp(84), WRAP_CONTENT))
        permBox.addView(r, lp().apply { topMargin = dp(4) })
        if (!ok && help != null) permBox.addView(text(help, 13f, cSoft))
    }

    private fun copy(s: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("claude-bridge", s))
        toast("Copied")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
