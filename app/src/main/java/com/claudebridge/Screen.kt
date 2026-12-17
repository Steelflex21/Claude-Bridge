package com.claudebridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

class PhoneA11yService : AccessibilityService() {
    companion object {
        @Volatile var instance: PhoneA11yService? = null
    }

    override fun onServiceConnected() {
        instance = this
        EventLog.add("Accessibility service connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }
}

/** Runs a block on the main thread and waits for its result. */
fun <T> onMain(block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    val latch = CountDownLatch(1)
    var result: Result<T>? = null
    Handler(Looper.getMainLooper()).post {
        result = runCatching(block)
        latch.countDown()
    }
    latch.await(10, TimeUnit.SECONDS)
    return (result ?: throw ToolError("Main thread timed out")).getOrThrow()
}

object Screen {
    private const val MAX_NODES = 350
    private val lastNodes = ArrayList<AccessibilityNodeInfo>()
    private var wakeLock: PowerManager.WakeLock? = null

    private fun svc(): PhoneA11yService = PhoneA11yService.instance
        ?: throw ToolError("Screen control is off. The user needs to turn on Claude Bridge in Settings > Accessibility.")

    @Suppress("DEPRECATION")
    private fun screenLock(pm: PowerManager): PowerManager.WakeLock = wakeLock ?: pm.newWakeLock(
        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
        "claudebridge:wake"
    ).also { it.setReferenceCounted(false); wakeLock = it }

    /** Turns the screen on if it is off. Returns a warning if the phone is locked. */
    fun wakeIfNeeded(ctx: Context): String? {
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            screenLock(pm).acquire(60_000)
            Thread.sleep(700)
        }
        // Keep the screen from timing out in the middle of a task.
        if (Agent.busy) screenLock(pm).acquire(60_000)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        if (!km.isKeyguardLocked) return null
        // No PIN needed right now (swipe lock, or Extend Unlock trusts a nearby device): swipe the lock screen away.
        if (!km.isDeviceLocked && PhoneA11yService.instance != null) {
            val p = screenSize()
            val up = Path().apply { moveTo(p.x / 2f, p.y * 0.85f); lineTo(p.x / 2f, p.y * 0.2f) }
            gesture(up, 250)
            Thread.sleep(800)
            if (!km.isKeyguardLocked) return null
        }
        return "NOTE: the phone is locked, so only the lock screen is reachable. Use direct tools, or tell the user it needs unlocking."
    }

    fun screenSize(): Point {
        val b = svc().getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        return Point(b.width(), b.height())
    }

    // ------------------------------------------------------------------ reading

    fun dump(ctx: Context): String {
        val s = svc()
        val note = wakeIfNeeded(ctx)
        val sb = StringBuilder()
        note?.let { sb.append(it).append('\n') }
        val active = s.rootInActiveWindow
        sb.append("Foreground app: ").append(active?.packageName ?: "unknown")
        val size = screenSize()
        sb.append(" | screen ").append(size.x).append('x').append(size.y).append('\n')

        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            for (w in s.windows) w.root?.let { roots.add(it) }
        } catch (_: Exception) {
        }
        if (roots.isEmpty() && active != null) roots.add(active)

        synchronized(lastNodes) {
            lastNodes.clear()
            for (r in roots) walk(r, sb, 0)
            if (lastNodes.isEmpty()) sb.append("(no readable elements; try screenshot)\n")
            if (lastNodes.size >= MAX_NODES) sb.append("(list truncated; scroll or screenshot for more)\n")
        }
        return sb.toString()
    }

    private fun walk(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 60 || lastNodes.size >= MAX_NODES) return
        if (!n.isVisibleToUser) return
        val text = if (n.isPassword) "(password)" else n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        val showingHint = n.isShowingHintText
        val interesting = text.isNotEmpty() || desc.isNotEmpty() || n.isClickable || n.isEditable ||
            n.isScrollable || n.isCheckable || n.isLongClickable
        if (interesting) {
            val idx = lastNodes.size
            lastNodes.add(n)
            val r = Rect()
            n.getBoundsInScreen(r)
            sb.append('[').append(idx).append("] ")
            sb.append(n.className?.toString()?.substringAfterLast('.') ?: "View")
            if (text.isNotEmpty()) {
                sb.append(if (showingHint) " hint=\"" else " \"").append(text.take(140)).append('"')
            }
            if (desc.isNotEmpty() && desc != text) sb.append(" desc=\"").append(desc.take(100)).append('"')
            n.viewIdResourceName?.let { sb.append(" id=").append(it.substringAfter(":id/")) }
            sb.append(" @").append(r.centerX()).append(',').append(r.centerY())
            val f = ArrayList<String>()
            if (n.isClickable) f.add("click")
            if (n.isLongClickable) f.add("longclick")
            if (n.isEditable) f.add("edit")
            if (n.isScrollable) f.add("scroll")
            if (n.isCheckable) f.add(if (n.isChecked) "checked" else "unchecked")
            if (n.isSelected) f.add("selected")
            if (n.isFocused) f.add("focused")
            if (!n.isEnabled) f.add("disabled")
            if (f.isNotEmpty()) sb.append(" [").append(f.joinToString(",")).append(']')
            sb.append('\n')
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            walk(c, sb, depth + 1)
        }
    }

    private fun node(i: Int): AccessibilityNodeInfo {
        val n = synchronized(lastNodes) { lastNodes.getOrNull(i) }
            ?: throw ToolError("No element [$i]. Call get_screen first.")
        if (!n.refresh()) throw ToolError("Element [$i] is gone. Call get_screen again.")
        return n
    }

    // ------------------------------------------------- what would this press?

    /** The thing an action is about to touch, for the confirmation check. */
    class Target(val label: String, val viewId: String, val pkg: String, val app: String,
                 val editable: Boolean, val draft: String, val price: String)

    private fun ownLabel(n: AccessibilityNodeInfo): String =
        n.text?.toString()?.trim().orEmpty().ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }

    private fun label(n: AccessibilityNodeInfo): String {
        ownLabel(n).let { if (it.isNotEmpty()) return it }
        val parts = ArrayList<String>()
        fun dig(x: AccessibilityNodeInfo, depth: Int) {
            if (depth > 6 || parts.size >= 4) return
            for (i in 0 until x.childCount) {
                val c = x.getChild(i) ?: continue
                ownLabel(c).let { if (it.isNotEmpty()) parts.add(it) }
                dig(c, depth + 1)
            }
        }
        dig(n, 0)
        return parts.joinToString(" ").take(120)
    }

    private fun visit(n: AccessibilityNodeInfo, left: IntArray, f: (AccessibilityNodeInfo) -> Unit) {
        if (left[0]-- <= 0 || !n.isVisibleToUser) return
        f(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, left, f) }
    }

    private fun roots(): List<AccessibilityNodeInfo> {
        val s = svc()
        val r = try { s.windows.mapNotNull { it.root } } catch (_: Exception) { emptyList() }
        return r.ifEmpty { listOfNotNull(s.rootInActiveWindow) }
    }

    private fun target(n: AccessibilityNodeInfo): Target {
        val pkg = n.packageName?.toString().orEmpty()
        var draft = ""
        var price = ""
        svc().rootInActiveWindow?.let { root ->
            visit(root, intArrayOf(1500)) { x ->
                val t = x.text?.toString()?.trim().orEmpty()
                if (t.isEmpty() || x.isPassword) return@visit
                if (x.isEditable) {
                    if (!x.isShowingHintText && draft.isEmpty()) draft = t.take(300)
                } else if (t.length < 60 && Regex("[$€£]\\s?\\d").containsMatchIn(t) &&
                    (price.isEmpty() || t.contains("total", true))) price = t
            }
        }
        // A picture or text inside a button presses the button, so judge the button too.
        var press: AccessibilityNodeInfo? = n
        while (press != null && !press.isClickable && !press.isEditable) press = press.parent
        val own = label(n)
        val outer = press?.takeIf { it != n }?.let { label(it) }.orEmpty()
        val name = if (own.isEmpty() || (outer.isNotEmpty() && Rules.riskyLabel(outer) && !Rules.riskyLabel(own))) outer else own
        return Target(name, (n.viewIdResourceName ?: press?.viewIdResourceName)?.substringAfter(":id/").orEmpty(), pkg,
            PhoneOps.appLabel(svc(), pkg), n.isEditable, draft, price)
    }

    fun targetOf(i: Int): Target = target(node(i))

    fun targetOfText(text: String): Target = target(findText(text))

    fun focusedTarget(): Target? = svc().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { n ->
        val hint = listOfNotNull(n.hintText, n.contentDescription).joinToString(" ")
        target(n).let { Target(hint, it.viewId, it.pkg, it.app, true, it.draft, it.price) }
    }

    fun inputTarget(i: Int): Target {
        val n = node(i)
        val hint = listOfNotNull(n.hintText, n.contentDescription, if (n.isShowingHintText) n.text else null).joinToString(" ")
        return target(n).let { Target(hint, it.viewId, it.pkg, it.app, true, it.draft, it.price) }
    }

    /** Smallest pressable element under a point, or the smallest labelled one. */
    fun targetAt(x: Int, y: Int): Target? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        var bestPress = false
        val r = Rect()
        for (root in roots()) {
            root.getBoundsInScreen(r)
            if (!r.contains(x, y)) continue
            visit(root, intArrayOf(4000)) { n ->
                n.getBoundsInScreen(r)
                if (!r.contains(x, y)) return@visit
                val press = n.isClickable || n.isEditable
                if (!press && ownLabel(n).isEmpty()) return@visit
                val a = r.width().toLong() * r.height()
                if ((press && !bestPress) || (press == bestPress && a <= bestArea)) {
                    best = n; bestArea = a; bestPress = press
                }
            }
            if (best != null) break // windows come topmost first
        }
        return best?.let { target(it) }
    }

    private fun findText(text: String): AccessibilityNodeInfo {
        val q = text.trim()
        val exact = ArrayList<AccessibilityNodeInfo>()
        val part = ArrayList<AccessibilityNodeInfo>()
        for (root in roots()) visit(root, intArrayOf(4000)) { n ->
            val l = listOf(n.text?.toString().orEmpty().trim(), n.contentDescription?.toString().orEmpty().trim())
            if (l.any { it.equals(q, true) }) exact.add(n)
            else if (l.any { it.contains(q, true) }) part.add(n)
        }
        val hits = exact.ifEmpty { part }
        return hits.firstOrNull { it.isClickable } ?: hits.firstOrNull()
            ?: throw ToolError("Nothing on screen says \"$q\". Use get_screen, or scroll.")
    }

    fun tapText(ctx: Context, text: String): String {
        wakeIfNeeded(ctx)
        val n = findText(text)
        var p: AccessibilityNodeInfo? = n
        while (p != null) {
            if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                Thread.sleep(500)
                return "Tapped \"$text\""
            }
            p = p.parent
        }
        val r = Rect()
        n.getBoundsInScreen(r)
        return tapXY(ctx, r.centerX(), r.centerY(), false) + " (\"$text\")"
    }

    fun waitForText(text: String, seconds: Int): String {
        val end = System.currentTimeMillis() + seconds.coerceIn(1, 30) * 1000L
        while (System.currentTimeMillis() < end) {
            try {
                findText(text)
                return "\"$text\" is on screen"
            } catch (_: ToolError) {
            }
            Thread.sleep(400)
        }
        throw ToolError("\"$text\" didn't appear within ${seconds}s")
    }

    // ------------------------------------------------------------------- acting

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(1, 10_000)))
            .build()
        val latch = CountDownLatch(1)
        var ok = false
        val dispatched = svc().dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                ok = true
                latch.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                latch.countDown()
            }
        }, null)
        if (!dispatched) return false
        latch.await(durationMs + 5000, TimeUnit.MILLISECONDS)
        return ok
    }

    fun tapXY(ctx: Context, x: Int, y: Int, long: Boolean): String {
        wakeIfNeeded(ctx)
        val p = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val ok = gesture(p, if (long) 900 else 60)
        Thread.sleep(400)
        return if (ok) "${if (long) "Long-pressed" else "Tapped"} at $x,$y" else throw ToolError("Gesture was cancelled")
    }

    fun tapIndex(ctx: Context, i: Int, long: Boolean): String {
        wakeIfNeeded(ctx)
        val n = node(i)
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        if ((if (long) n.isLongClickable else n.isClickable) && n.performAction(action)) {
            Thread.sleep(500)
            return "${if (long) "Long-pressed" else "Tapped"} [$i]"
        }
        val r = Rect()
        n.getBoundsInScreen(r)
        if (!r.isEmpty) {
            return tapXY(ctx, r.centerX(), r.centerY(), long) + " (element [$i])"
        }
        var p = n.parent
        while (p != null) {
            if (p.performAction(action)) {
                Thread.sleep(500)
                return "Tapped the container of [$i]"
            }
            p = p.parent
        }
        throw ToolError("Couldn't tap [$i]")
    }

    fun typeText(ctx: Context, index: Int?, text: String, append: Boolean, submit: Boolean): String {
        wakeIfNeeded(ctx)
        val s = svc()
        var n: AccessibilityNodeInfo? = null
        if (index != null) {
            n = node(index)
            if (!n.isEditable) {
                tapIndex(ctx, index, false)
                Thread.sleep(400)
                n = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: n
            } else {
                n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            }
        }
        if (n == null) n = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (n == null) throw ToolError("No text field is focused. Pass the field's index.")

        val existing = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
        val newText = if (append) existing + text else text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        var ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!ok) {
            // Fallback: paste from the clipboard.
            onMain {
                ctx.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("claude", text))
            }
            ok = n.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        if (!ok) throw ToolError("That field didn't accept text")
        if (submit) {
            Thread.sleep(250)
            n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            Thread.sleep(500)
        }
        return "Typed \"${text.take(60)}\"" + if (submit) " and pressed enter" else ""
    }

    private fun largestScrollable(): AccessibilityNodeInfo? {
        val root = svc().rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 3000) {
            val n = stack.removeLast()
            visited++
            if (n.isScrollable && n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                val a = r.width() * r.height()
                if (a > bestArea) {
                    bestArea = a
                    best = n
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { stack.add(it) }
        }
        return best
    }

    fun scroll(ctx: Context, dir: String, index: Int?): String {
        wakeIfNeeded(ctx)
        var target: AccessibilityNodeInfo? = index?.let { node(it) }
        while (target != null && !target.isScrollable) target = target.parent
        if (target == null) target = largestScrollable()
        if (target != null) {
            val directional = when (dir) {
                "up" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
                "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
                "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
                else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            }
            val generic = if (dir == "down" || dir == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (target.performAction(directional.id) || target.performAction(generic)) {
                Thread.sleep(600)
                return "Scrolled $dir"
            }
        }
        val p = screenSize()
        val cx = p.x / 2
        val cy = p.y / 2
        val dy = p.y / 4
        val dx = p.x / 3
        when (dir) {
            "up" -> swipe(ctx, cx, cy - dy, cx, cy + dy, 350)
            "left" -> swipe(ctx, cx - dx, cy, cx + dx, cy, 350)
            "right" -> swipe(ctx, cx + dx, cy, cx - dx, cy, 350)
            else -> swipe(ctx, cx, cy + dy, cx, cy - dy, 350)
        }
        return "Scrolled $dir (by swiping)"
    }

    fun swipe(ctx: Context, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String {
        wakeIfNeeded(ctx)
        val p = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        if (!gesture(p, durationMs)) throw ToolError("Swipe was cancelled")
        Thread.sleep(500)
        return "Swiped $x1,$y1 → $x2,$y2"
    }

    fun global(ctx: Context, name: String): String {
        val a = when (name) {
            "back" -> AccessibilityService.GLOBAL_ACTION_BACK
            "home" -> AccessibilityService.GLOBAL_ACTION_HOME
            "recents" -> AccessibilityService.GLOBAL_ACTION_RECENTS
            "notifications" -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            "lock_screen" -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            "power_dialog" -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
            "take_screenshot" -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
            else -> throw ToolError("Unknown action $name")
        }
        if (name != "lock_screen") wakeIfNeeded(ctx)
        if (!svc().performGlobalAction(a)) throw ToolError("$name failed")
        Thread.sleep(600)
        return "Did $name"
    }

    // --------------------------------------------------------------- screenshot

    fun screenshot(ctx: Context): ToolOut {
        val s = svc()
        val note = wakeIfNeeded(ctx)
        val latch = CountDownLatch(1)
        var bmp: Bitmap? = null
        var err: String? = null
        s.takeScreenshot(Display.DEFAULT_DISPLAY, s.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                try {
                    val hb = result.hardwareBuffer
                    val hw = Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                    bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle()
                    hb.close()
                } catch (e: Exception) {
                    err = e.message
                }
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                err = "error code $errorCode"
                latch.countDown()
            }
        })
        latch.await(6, TimeUnit.SECONDS)
        val full = bmp ?: throw ToolError("Screenshot failed: ${err ?: "timed out"}")

        val longest = max(full.width, full.height)
        val scale = if (longest > 1280) 1280f / longest else 1f
        val w = (full.width * scale).roundToInt()
        val h = (full.height * scale).roundToInt()
        val small = if (scale < 1f) Bitmap.createScaledBitmap(full, w, h, true) else full
        val bos = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, bos)
        val b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        val factor = "%.3f".format(1f / scale)

        val img = JSONObject().put("type", "image").put(
            "source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
        )
        val info = (note?.let { "$it\n" } ?: "") +
            "Screenshot is ${w}x$h; the screen is ${full.width}x${full.height}. " +
            "To tap something you see here, multiply its image coordinates by $factor, or use get_screen indices."
        return ToolOut(JSONArray().put(img).put(JSONObject().put("type", "text").put("text", info)))
    }
}
