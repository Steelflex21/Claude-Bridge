package com.claudebridge

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var col: LinearLayout
    private lateinit var statusTv: TextView
    private lateinit var endpointBox: LinearLayout
    private lateinit var tokenTv: TextView
    private lateinit var permBox: LinearLayout
    private lateinit var logTv: TextView

    private lateinit var modelEt: EditText
    private lateinit var portEt: EditText
    private lateinit var budgetEt: EditText
    private lateinit var maxCharsEt: EditText
    private lateinit var ccFlagsEt: EditText
    private lateinit var extraEt: EditText
    private lateinit var relayEt: EditText
    private lateinit var relayStatusTv: TextView
    private lateinit var confirmSw: Switch
    private lateinit var lanSw: Switch
    private lateinit var autoSw: Switch

    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        AgentService.start(this)

        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt(), (40 * dp).toInt())
        }
        setContentView(ScrollView(this).apply { addView(col) })

        title("Claude Bridge")
        statusTv = text("")
        col.addView(statusTv)

        header("1. Put these in the Even app")
        col.addView(text("Even app → Settings → Even AI → custom agent (Add Agent / Agent Configuration). Use the first URL; this app and the Even app are on the same phone.", small = true))
        endpointBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(endpointBox)
        col.addView(text("Token / API key", bold = true))
        tokenTv = text(Prefs.token, mono = true)
        col.addView(tokenTv)
        row(
            button("Copy token") { copy(Prefs.token) },
            button("New token") {
                Prefs.token = Prefs.newToken()
                refresh()
                toast("New token made; update it in the Even app")
            }
        )

        header("2. Set up Claude Code (uses your Claude Pro plan)")
        col.addView(text("Install Termux from F-Droid (not the Play Store), open it, and run these one at a time:", small = true))
        val setup = "pkg update && pkg install -y nodejs git ripgrep\n" +
            "npm install -g @anthropic-ai/claude-code@2.1.112\n" +
            "echo 'export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0' >> ~/.bashrc && source ~/.bashrc\n" +
            "echo allow-external-apps=true >> ~/.termux/termux.properties\n" +
            "termux-reload-settings\n" +
            "claude"
        col.addView(text(setup, mono = true, small = true))
        row(button("Copy commands") { copy(setup) }, button("Open Termux") {
            packageManager.getLaunchIntentForPackage(Termux.PKG)?.let { startActivity(it) }
                ?: toast("Termux isn't installed")
        })
        col.addView(text("The last command starts Claude Code: choose \"Claude account with subscription\", log in with your Pro account, then type /exit. Version 2.1.112 is pinned on purpose: it's the last release that runs on Android. Don't set an ANTHROPIC_API_KEY in Termux, or it would bill the API instead of your plan. Then grant \"Run Claude Code in Termux\" in step 4 and use step 5 to test.", small = true))

        header("Claude settings")
        col.addView(text("Model (sonnet, opus or haiku; usage counts against your plan's limits)", small = true))
        modelEt = edit(Prefs.model, "sonnet")
        col.addView(text("Seconds to wait before answering \"on it\" (long tasks keep going and notify you)", small = true))
        budgetEt = edit(Prefs.budgetSec.toString(), "25", number = true)
        col.addView(text("Longest reply in characters", small = true))
        maxCharsEt = edit(Prefs.maxReplyChars.toString(), "600", number = true)
        confirmSw = switch("Ask before sending, calling, buying or deleting", Prefs.confirmActions)
        col.addView(text("Extra instructions for Claude (optional)", small = true))
        extraEt = edit(Prefs.extraInstructions, "e.g. My wife is Sam. I prefer Delta flights.", multiline = true)

        header("3. Server")
        col.addView(text("Port", small = true))
        portEt = edit(Prefs.port.toString(), "8787", number = true)
        lanSw = switch("Also listen on Wi-Fi / Tailscale (other devices can reach it with the token)", Prefs.lanAccess)
        autoSw = switch("Start when the phone boots", Prefs.autostart)
        col.addView(text("Claude Code flags (lets it use the phone tools and Termux without asking each time)", small = true))
        ccFlagsEt = edit(Prefs.claudeCodeFlags, Prefs.DEFAULT_CC_FLAGS)
        header("Dashboard B widget relay")
        col.addView(text("Address of your Cloudflare relay Worker. Claude Bridge sends your agenda, messages and music there so the Dashboard B widget can show them. Leave empty to turn this off.", small = true))
        relayEt = edit(Prefs.relayUrl, "https://dashboard-relay.yourname.workers.dev")
        relayStatusTv = text("", small = true)
        col.addView(relayStatusTv)
        row(button("Save & restart") { save() }, button("Stop server") {
            AgentService.stop(this)
            col.postDelayed({ refresh() }, 600)
        })

        header("4. Let Claude control the phone")
        permBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(permBox)

        header("5. Try it here")
        val testEt = edit("", "e.g. what's playing? / text Sam I'm 5 min out", multiline = true)
        val testOut = text("", mono = true)
        row(button("Send") {
            val q = testEt.text.toString().trim()
            if (q.isEmpty()) return@button
            testEt.setText("")
            testOut.text = "…"
            thread {
                val r = Agent.handle(q, emptyList(), Prefs.budgetSec * 1000L)
                runOnUiThread { testOut.text = r }
            }
        })
        col.addView(testOut)

        header("Activity")
        logTv = text("", mono = true, small = true)
        col.addView(logTv)
    }

    override fun onResume() {
        super.onResume()
        EventLog.listener = { runOnUiThread { logTv.text = EventLog.text() } }
        refresh()
        col.postDelayed({ refresh() }, 800)
    }

    override fun onPause() {
        super.onPause()
        EventLog.listener = null
    }

    // ------------------------------------------------------------------ state

    private fun save() {
        Prefs.model = modelEt.text.toString()
        Prefs.port = portEt.text.toString().toIntOrNull()?.coerceIn(1024, 65535) ?: 8787
        Prefs.budgetSec = budgetEt.text.toString().toIntOrNull() ?: 25
        Prefs.maxReplyChars = maxCharsEt.text.toString().toIntOrNull() ?: 600
        Prefs.confirmActions = confirmSw.isChecked
        Prefs.lanAccess = lanSw.isChecked
        Prefs.autostart = autoSw.isChecked
        Prefs.claudeCodeFlags = ccFlagsEt.text.toString()
        Prefs.extraInstructions = extraEt.text.toString()
        Prefs.relayUrl = relayEt.text.toString()
        AgentService.restart(this)
        toast("Saved")
        col.postDelayed({ refresh() }, 800)
    }

    private fun refresh() {
        val running = AgentService.running
        statusTv.text = when {
            running && !Termux.installed(this) -> "● Server running — install Termux and Claude Code (step 2)"
            running -> "● Running on port ${Prefs.port}"
            else -> "○ Server stopped" + (AgentService.lastError?.let { " — $it" } ?: "")
        }
        statusTv.setTextColor(if (running) Color.rgb(46, 160, 67) else Color.rgb(220, 80, 60))
        tokenTv.text = Prefs.token

        endpointBox.removeAllViews()
        val urls = ArrayList<Pair<String, String>>()
        urls.add("On this phone (use this)" to "http://127.0.0.1:${Prefs.port}/v1/chat/completions")
        if (Prefs.lanAccess) ipv4s().forEach { (nic, ip) ->
            urls.add("Over $nic" to "http://$ip:${Prefs.port}/v1/chat/completions")
        }
        for ((label, url) in urls) {
            endpointBox.addView(text(label, bold = true))
            endpointBox.addView(text(url, mono = true))
            endpointBox.addView(button("Copy URL") { copy(url) })
        }

        permBox.removeAllViews()
        permRow("Screen control (Accessibility)", a11yOn(),
            "If Android says \"restricted setting\": open App info, ⋮ menu → Allow restricted settings, then try again.") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        permRow("Read & reply to notifications, media control", notifOn(), null) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permRow("Open apps from the background (Display over other apps)", Settings.canDrawOverlays(this), null) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        val pm = getSystemService(PowerManager::class.java)
        permRow("Keep running (no battery restriction)", pm.isIgnoringBatteryOptimizations(packageName),
            "On Samsung also set Battery → Unrestricted in App info.") {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        val runtime = mutableListOf(
            Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) runtime.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = runtime.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        permRow("Texts, calls, contacts, calendar, location, notifications", missing.isEmpty(), null) {
            requestPermissions(missing.toTypedArray(), 1)
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            permRow("Location while screen is off (Allow all the time)",
                checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED, null) {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
            }
        }
        if (Termux.installed(this)) {
            permRow("Run Claude Code in Termux (required)", checkSelfPermission(Termux.PERMISSION) == PackageManager.PERMISSION_GRANTED,
                "If no prompt appears: App info → Permissions → Additional permissions → Run commands in Termux.") {
                requestPermissions(arrayOf(Termux.PERMISSION), 3)
            }
        } else {
            permRow("Termux installed (required, see step 2)", false, null) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/")))
            }
        }
        permBox.addView(button("Open App info") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })

        logTv.text = EventLog.text()
        relayStatusTv.text = "Relay: " + Relay.status
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    private fun a11yOn(): Boolean {
        if (PhoneA11yService.instance != null) return true
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.contains("$packageName/")
    }

    private fun notifOn(): Boolean {
        val s = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return s.contains("$packageName/")
    }

    private fun ipv4s(): List<Pair<String, String>> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { nic ->
                nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map {
                    val name = when {
                        nic.name.startsWith("wlan") -> "Wi-Fi"
                        nic.name.startsWith("tun") || it.hostAddress.orEmpty().startsWith("100.") -> "Tailscale/VPN"
                        else -> nic.name
                    }
                    name to it.hostAddress.orEmpty()
                }
            }
    } catch (_: Exception) {
        emptyList()
    }

    // --------------------------------------------------------------- widgets

    private fun copy(s: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("claude-bridge", s))
        toast("Copied")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun title(s: String) {
        col.addView(TextView(this).apply {
            text = s
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        })
    }

    private fun header(s: String) {
        col.addView(TextView(this).apply {
            text = s
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (22 * dp).toInt(), 0, (6 * dp).toInt())
        })
    }

    private fun text(s: String, bold: Boolean = false, mono: Boolean = false, small: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = if (small) 13f else 15f
            setTextIsSelectable(true)
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (3 * dp).toInt(), 0, (3 * dp).toInt())
        }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
    }

    private fun row(vararg views: View) {
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            views.forEach {
                addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        })
    }

    private fun edit(value: String, hint: String, password: Boolean = false, number: Boolean = false, multiline: Boolean = false) =
        EditText(this).apply {
            setText(value)
            this.hint = hint
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                number -> InputType.TYPE_CLASS_NUMBER
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (multiline) {
                minLines = 2
                gravity = Gravity.TOP or Gravity.START
            }
        }.also { col.addView(it) }

    @Suppress("DEPRECATION")
    private fun switch(label: String, on: Boolean) = Switch(this).apply {
        text = label
        isChecked = on
        setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
    }.also { col.addView(it) }

    private fun permRow(label: String, ok: Boolean, note: String?, fix: () -> Unit) {
        permBox.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = (if (ok) "✓  " else "✗  ") + label
                textSize = 15f
                setTextColor(if (ok) Color.rgb(46, 160, 67) else Color.rgb(220, 80, 60))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (!ok) addView(Button(this@MainActivity).apply {
                text = "Allow"
                isAllCaps = false
                setOnClickListener { fix() }
            })
        })
        if (!ok && note != null) permBox.addView(text(note, small = true))
    }
}
