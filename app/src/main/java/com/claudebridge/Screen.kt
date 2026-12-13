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

    /** Turns the screen on if it is off. Returns a warning if the phone is locked. */
    fun wakeIfNeeded(ctx: Context): String? {
        val pm = ctx.getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            val wl = wakeLock ?: pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "claudebridge:wake"
            ).also { it.setReferenceCounted(false); wakeLock = it }
            wl.acquire(60_000)
            Thread.sleep(700)
        }
        val km = ctx.getSystemService(KeyguardManager::class.java)
        return if (km.isKeyguardLocked)
            "NOTE: the phone is locked, so only the lock screen is reachable. Use direct tools, or tell the user it needs unlocking."
        else null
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
