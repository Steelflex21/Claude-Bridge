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
import android.os.Handler
import android.os.Looper
import android.app.NotificationManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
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
    /** Where newCard() puts the next card: the Claude page or the Flight HUD page. */
    private lateinit var target: LinearLayout

    // Side menu + tabs
    private lateinit var flightPage: LinearLayout
    private lateinit var claudeScroll: ScrollView
    private lateinit var flightScroll: ScrollView
    private lateinit var drawer: LinearLayout
    private lateinit var scrim: View
    private lateinit var titleTv: TextView
    private val menuItems = LinkedHashMap<String, TextView>()
    private var tab = "claude"
    private val ui = Handler(Looper.getMainLooper())

    // Flight HUD tab
    private lateinit var fhStateTv: TextView
    private lateinit var fhDetailTv: TextView
    private lateinit var fhTokenTv: TextView
    private lateinit var fhSwitch: Switch
    private val fh get() = FlightHudEngine.get(this)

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
    // Activity (chat) section
    private lateinit var chatScroll: ScrollView
    private lateinit var chatList: LinearLayout
    private lateinit var chatEmpty: TextView
    private lateinit var chatStatus: TextView
    private val rendered = ArrayDeque<Pair<Long, View>>()
    private val clock = SimpleDateFormat("h:mm a", Locale.US)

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
            setPadding(dp(14), dp(6), dp(14), dp(40))
        }
        flightPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(40))
        }
        claudeScroll = ScrollView(this).apply { setBackgroundColor(cBg); isFillViewport = true; addView(page) }
        flightScroll = ScrollView(this).apply { setBackgroundColor(cBg); isFillViewport = true; addView(flightPage); visibility = View.GONE }
        setContentView(shell())
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        target = page
        serverCard()
        modelCard()
        settingsCard()
        relayCard()
        chatCard()

        target = flightPage
        flightStatusCard()
        flightTokenCard()
        flightKeysCard()
        flightAlertsCard()

        showTab(intent?.getStringExtra("tab") ?: getPreferences(MODE_PRIVATE).getString("tab", "claude") ?: "claude")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("tab")?.let { showTab(it) }
    }

    // ------------------------------------------------------------ side menu

    /** Top bar with a menu button, the two tab pages, and a slide-in side menu over a scrim. */
    private fun shell(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(cBg) }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(8), dp(14), dp(4))
        }
        val menuBtn = TextView(this).apply {
            text = "☰"
            textSize = 24f
            setTextColor(cText)
            gravity = Gravity.CENTER
            contentDescription = "Open menu"
            isClickable = true
            isFocusable = true
            setOnClickListener { openDrawer() }
        }
        bar.addView(menuBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        titleTv = text("Claude", 20f, bold = true)
        bar.addView(titleTv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(6) })
        column.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val content = FrameLayout(this)
        content.addView(claudeScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        content.addView(flightScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        column.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(column, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        scrim = View(this).apply {
            setBackgroundColor(0x99000000.toInt())
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { closeDrawer() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cCard)
            setPadding(dp(12), dp(28), dp(12), dp(12))
            elevation = dp(8).toFloat()
            visibility = View.GONE
            isClickable = true
            addView(text("Claude Bridge", 22f, bold = true).apply { setPadding(dp(8), 0, 0, dp(16)) })
        }
        menuItem("claude", "Claude", "Agent, model, permissions, Termux")
        menuItem("flighthud", "Flight HUD", "Flights + transit for the glasses")
        root.addView(drawer, FrameLayout.LayoutParams(dp(290), MATCH_PARENT, Gravity.START))
        return root
    }

    private fun menuItem(id: String, title: String, sub: String) {
        val item = TextView(this).apply {
            text = "$title\n$sub"
            textSize = 16f
            setTextColor(cText)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            isFocusable = true
            setOnClickListener { showTab(id); closeDrawer() }
        }
        menuItems[id] = item
        drawer.addView(item, lp().apply { bottomMargin = dp(6) })
    }

    private fun showTab(id: String) {
        tab = if (id == "flighthud") "flighthud" else "claude"
        getPreferences(MODE_PRIVATE).edit().putString("tab", tab).apply()
        claudeScroll.visibility = if (tab == "claude") View.VISIBLE else View.GONE
        flightScroll.visibility = if (tab == "flighthud") View.VISIBLE else View.GONE
        titleTv.text = if (tab == "claude") "Claude" else "Flight HUD"
        for ((k, v) in menuItems) {
            val on = k == tab
            v.background = round(if (on) cAccent else cCard, 10)
            v.setTextColor(if (on) Color.WHITE else cText)
        }
        refresh()
    }

    private fun openDrawer() {
        drawer.translationX = -dp(290).toFloat()
        drawer.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        drawer.animate().translationX(0f).setDuration(180).start()
        scrim.animate().alpha(1f).setDuration(180).start()
    }

    private fun closeDrawer() {
        if (drawer.visibility != View.VISIBLE) return
        drawer.animate().translationX(-dp(290).toFloat()).setDuration(160).withEndAction { drawer.visibility = View.GONE }.start()
        scrim.animate().alpha(0f).setDuration(160).withEndAction { scrim.visibility = View.GONE }.start()
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) closeDrawer()
        else if (tab != "claude") showTab("claude")
        else super.onBackPressed()
    }

    // -------------------------------------------------------- Flight HUD tab

    private fun flightStatusCard() {
        newCard("Flight HUD")
        note("Feeds live flight status, gates, delays and nearby transit to the Flight HUD app on your Even G2, and alerts you when something changes.")
        fhStateTv = text("", 20f, bold = true).also { card.addView(it) }
        fhDetailTv = text("", 14f, cSoft).also { card.addView(it) }
        fhSwitch = switch("Flight HUD on", fh.isEnabled)
        fhSwitch.setOnCheckedChangeListener { _, on ->
            fh.setEnabled(on)
            if (on && AgentService.state != AgentService.State.RUNNING) AgentService.start(this)
            ui.postDelayed({ refresh() }, 300)
        }
        note("Runs inside the Claude Bridge service on port ${LocalServer.PORT}, so the server's Stop button pauses it too. You add flights in the Flight HUD app on the glasses side; they show up here.")
    }

    private fun flightTokenCard() {
        newCard("Connect the glasses app")
        note("Open Flight HUD in the Even app and paste this into \"Companion token\".")
        fhTokenTv = text("", 14f, mono = true).also { card.addView(it) }
        row(button("Copy token") { copy(fh.core().token()) }, button("New token") {
            fh.core().store.put("token", FlightHudPrefs.newToken())
            refresh()
            toast("The old token no longer works. Paste the new one into Flight HUD.")
        })
    }

    private fun flightKeysCard() {
        newCard("API keys")
        label("AeroDataBox key (RapidAPI)")
        note("Flight status, gates, delays, baggage belts.")
        val adb = field(fh.core().store.get("adbKey").orEmpty(), "Paste key")
        label("Transitland key")
        note("Nearby bus, subway and train departures. Free.")
        val tl = field(fh.core().store.get("transitKey").orEmpty(), "Paste key")
        row(button("Save keys", true) {
            fh.core().store.put("adbKey", adb.text.toString().trim())
            fh.core().store.put("transitKey", tl.text.toString().trim())
            toast("Saved. Changes are live.")
            refresh()
        })
        row(button("Get AeroDataBox key") { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://rapidapi.com/aedbx-aedbx/api/aerodatabox"))) },
            button("Get Transitland key") { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.transit.land/sign-up"))) })
        note("AeroDataBox's free tier is small: a travel day uses about 100 calls per flight leg.")
    }

    private fun flightAlertsCard() {
        newCard("Alerts on your glasses")
        note("Gate changes, delays, boarding, bag-drop cutoff and \"time to leave\" arrive as Claude Bridge notifications. In the Even app's notification settings, make sure Claude Bridge is turned on so they show on your G2.")
        row(button("Send a test alert", true) {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8)
            } else fh.postAlert("Flight HUD test", "If you see this on your G2, flight alerts are set up.", "test-" + System.currentTimeMillis())
        })
    }

    private fun refreshFlight() {
        val core = fh.core()
        val running = fh.isRunning()
        fhStateTv.text = when {
            !fh.isEnabled -> "○ Off"
            running -> "● Running"
            else -> "○ Waiting for the Claude Bridge server"
        }
        fhStateTv.setTextColor(if (running) cGood else cText)
        if (fhSwitch.isChecked != fh.isEnabled) fhSwitch.isChecked = fh.isEnabled
        val sb = StringBuilder()
        val keysOk = core.store.get("adbKey").orEmpty().isNotBlank() && core.store.get("transitKey").orEmpty().isNotBlank()
        if (!keysOk) sb.append("Add both API keys below.\n")
        val legs = core.loadTrip().arrOrEmpty("legs")
        if (legs.isEmpty()) sb.append("No flight yet. Add one in Flight HUD on the glasses app.")
        else sb.append("Tracking ").append((0 until legs.size).joinToString(", ") { legs.obj(it).str("num") ?: "?" })
        sb.append("\nAPI calls since start: ").append(core.apiCalls)
        core.lastError?.let { sb.append("\nLast error: ").append(it) }
        fh.lastAlert?.let { sb.append("\nLast alert: ").append(it) }
        fhDetailTv.text = sb.toString()
        fhTokenTv.text = core.token()
    }

    private val flightTick = object : Runnable {
        override fun run() {
            if (tab == "flighthud") refreshFlight() else updateChatStatus()
            ui.postDelayed(this, if (tab == "flighthud") 3000 else 1000)
        }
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

    /** Part of Settings. */
    private fun permissionsCard() {
        section("What Claude can control")
        permBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(permBox)
        note("A phone locked with a PIN can't be unlocked by any app. For hands-free use, look for Extend Unlock (Smart Lock) in your lock screen settings and add your glasses as a trusted device.")
    }

    /** Part of Settings. */
    private fun termuxCard() {
        section("Claude Code setup")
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
        newCard("Settings", collapseKey = "settings_collapsed")
        section("Connect the Even app", first = true)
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
        permissionsCard()
        termuxCard()

        section("Behavior")
        val confirm = switch("Ask before sending, calling, buying or deleting", Prefs.confirmActions)
        note("The app holds these until you say yes. A text or call you fully dictate (\"text Sam I'm on my way\") goes straight out.")
        val coding = switch("Let Claude run commands in Termux", Prefs.codingTools)
        note("Needed for coding. The confirmation check can't see inside Termux commands, so turn this off if you don't code by voice.")
        label("Seconds to wait for an answer")
        val budget = field(Prefs.budgetSec.toString(), "30", number = true)
        note("If Claude takes longer, the answer comes as a notification, which the Even app shows on your glasses.")
        val announce = switch("Say \"On it\" when a task takes longer", Prefs.announceWait)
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
            Prefs.announceWait = announce.isChecked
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

    /**
     * Activity: a fixed-height, scrollable chat of your messages (from the Even app or typed here),
     * Claude's full replies, and small system events. "Try it here" sits right below it.
     */
    private fun chatCard() {
        newCard("Activity")
        val tools = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        tools.addView(text("Long-press a message to copy it", 12f, cSoft), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tools.addView(link("Copy all") { copy(EventLog.text()) })
        tools.addView(link("Clear") { EventLog.clear() })
        card.addView(tools, lp())

        chatList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        chatEmpty = text("No messages yet. Talk to Claude through your glasses, or type below.", 14f, cSoft).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(40), dp(12), dp(40))
        }
        chatList.addView(chatEmpty, lp())
        chatScroll = InnerScrollView(this).apply {
            background = round(cBg, 12)
            isVerticalScrollBarEnabled = true
            addView(chatList)
        }
        val height = (resources.displayMetrics.heightPixels * 0.55f).toInt()
        card.addView(chatScroll, LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = dp(6) })
        chatStatus = text("", 13f, cSoft).apply { visibility = View.GONE }
        card.addView(chatStatus, lp())

        label("Try it here")
        val q = field("", "What's on my calendar today?", lines = 2)
        row(button("Send", true) {
            val msg = q.text.toString().trim()
            if (msg.isEmpty()) return@button
            q.setText("")
            val history = chatHistory()
            EventLog.user(msg, "Typed here")
            updateChatStatus()
            thread {
                val r = Agent.handle(msg, history, Prefs.budgetSec * 1000L)
                if (r.isNotBlank()) EventLog.claude(r)
                runOnUiThread { refresh() }
            }
        }, button("Stop task") { if (!Agent.cancel()) toast("Nothing is running.") else updateChatStatus() })
        renderChat()
    }

    /** The last few chat turns, so typed follow-ups ("and tomorrow?") have context. */
    private fun chatHistory(): List<Pair<String, String>> =
        EventLog.snapshot().filter { it.kind != EventLog.Kind.EVENT }.takeLast(8)
            .map { (if (it.kind == EventLog.Kind.USER) "user" else "assistant") to it.text }

    /** Adds new feed entries as views, drops ones the log has forgotten, and keeps you at the bottom. */
    private fun renderChat() {
        val all = EventLog.snapshot()
        val first = all.firstOrNull()?.seq ?: Long.MAX_VALUE
        while (rendered.isNotEmpty() && rendered.first().first < first) chatList.removeView(rendered.removeFirst().second)
        val atBottom = rendered.isEmpty() || chatScroll.scrollY + chatScroll.height >= chatList.height - dp(60)
        val last = rendered.lastOrNull()?.first ?: 0L
        var added = false
        for (e in all) if (e.seq > last) {
            val v = entryView(e)
            chatList.addView(v, lp())
            rendered.addLast(e.seq to v)
            added = true
        }
        chatEmpty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        if (added && atBottom) chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        updateChatStatus()
    }

    private fun entryView(e: EventLog.Entry): View {
        val time = clock.format(Date(e.time))
        if (e.kind == EventLog.Kind.EVENT) {
            return text("$time · ${e.text}", 12f, cSoft).apply {
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(4), dp(12), dp(4))
                setOnLongClickListener { copy(e.text); true }
            }
        }
        val mine = e.kind == EventLog.Kind.USER
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, dp(6), 0, dp(6))
        }
        val who = if (mine) "You" else "Claude"
        val meta = listOf(who, e.via, time).filter { it.isNotBlank() }.joinToString(" · ")
        box.addView(text(meta, 12f, cSoft).apply { setPadding(dp(6), 0, dp(6), dp(2)) }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        val bubble = TextView(this).apply {
            text = e.text
            textSize = 15f
            setTextColor(if (mine) Color.WHITE else cText)
            setLineSpacing(0f, 1.2f)
            background = round(if (mine) cAccent else cCard, 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            maxWidth = (resources.displayMetrics.widthPixels * 0.72f).toInt()
            setOnLongClickListener { copy(e.text); true }
        }
        box.addView(bubble, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        return box
    }

    private fun updateChatStatus() {
        if (!::chatStatus.isInitialized) return
        val st = Agent.status
        chatStatus.visibility = if (st == "Idle") View.GONE else View.VISIBLE
        chatStatus.text = "Claude is working… ${st.removePrefix("Working ")}"
    }

    private fun link(s: String, onClick: () -> Unit) = TextView(this).apply {
        text = s
        textSize = 14f
        setTextColor(cAccent)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(10), dp(8), dp(4), dp(8))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    /** A sub-heading inside a card, with a thin line above it unless it's the first. */
    private fun section(title: String, first: Boolean = false) {
        if (!first) divider()
        card.addView(text(title, 16f, bold = true).apply { setPadding(0, dp(if (first) 6 else 4), 0, dp(4)) })
    }

    private fun divider() {
        card.addView(View(this).apply { setBackgroundColor(cField) }, LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply { topMargin = dp(14); bottomMargin = dp(4) })
    }

    // ------------------------------------------------------------------ state

    override fun onResume() {
        super.onResume()
        EventLog.listener = { runOnUiThread { renderChat() } }
        AgentService.onChange = { runOnUiThread { refresh() } }
        refresh()
        ui.post(flightTick)
    }

    override fun onPause() {
        EventLog.listener = null
        AgentService.onChange = null
        ui.removeCallbacks(flightTick)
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
        renderChat()
        refreshFlight()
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

    /**
     * Starts a new card. With [collapseKey], the title becomes a tap-to-collapse header with an arrow,
     * and the open/closed state is remembered.
     */
    private fun newCard(title: String, collapseKey: String? = null) {
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(cCard, 14)
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }
        target.addView(outer, lp().apply { bottomMargin = dp(12) })
        if (collapseKey == null) {
            outer.addView(text(title, 18f, bold = true))
            card = outer
            return
        }
        val prefs = getPreferences(MODE_PRIVATE)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val arrow = text("", 16f, cSoft)
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(36)
            isClickable = true
            isFocusable = true
        }
        header.addView(text(title, 18f, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        header.addView(arrow)
        fun show(collapsed: Boolean) {
            body.visibility = if (collapsed) View.GONE else View.VISIBLE
            arrow.text = if (collapsed) "▼" else "▲"
            header.contentDescription = "$title, " + if (collapsed) "collapsed, tap to expand" else "expanded, tap to collapse"
        }
        show(prefs.getBoolean(collapseKey, true))
        header.setOnClickListener {
            val collapsed = body.visibility == View.VISIBLE
            prefs.edit().putBoolean(collapseKey, collapsed).apply()
            show(collapsed)
        }
        outer.addView(header, lp())
        outer.addView(body, lp())
        card = body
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

/**
 * A ScrollView that can scroll inside the page's own ScrollView. It claims the swipe as soon as a
 * finger lands anywhere in it (even on a message bubble, which would otherwise take the touch),
 * so the page doesn't steal it. When the box is scrolled to its top or bottom, a swipe further in
 * that direction is handed back to the page.
 */
class InnerScrollView(ctx: android.content.Context) : ScrollView(ctx) {
    private var lastY = 0f

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastY = e.y
                parent?.requestDisallowInterceptTouchEvent(canScrollVertically(1) || canScrollVertically(-1))
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - lastY // > 0: finger moving down, content scrolls toward the top
                lastY = e.y
                val canGo = if (dy > 0) canScrollVertically(-1) else if (dy < 0) canScrollVertically(1) else true
                parent?.requestDisallowInterceptTouchEvent(canGo)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(e)
    }
}

