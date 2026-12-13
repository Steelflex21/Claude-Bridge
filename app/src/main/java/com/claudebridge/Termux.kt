package com.claudebridge

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

/**
 * Runs commands in Termux through its RUN_COMMAND intent and waits for the result.
 * Termux setup: `echo allow-external-apps=true >> ~/.termux/termux.properties`.
 */
object Termux {
    const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val HOME = "/data/data/com.termux/files/home"

    private class Waiter(val latch: CountDownLatch, var result: Bundle? = null)

    private val waits = ConcurrentHashMap<Int, Waiter>()
    private val ids = AtomicInteger(100)

    fun deliver(id: Int, result: Bundle?) {
        waits.remove(id)?.let {
            it.result = result
            it.latch.countDown()
        }
    }

    fun installed(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    class Raw(val stdout: String, val stderr: String, val exit: Int, val errMsg: String, val timedOut: Boolean)

    class ClaudeResult(val text: String, val sessionId: String?, val sessionMissing: Boolean)

    private fun exec(ctx: Context, script: String, args: List<String>, timeoutSec: Long): Raw {
        if (!installed(ctx)) throw ToolError("Termux isn't installed. Open Claude Bridge on your phone and follow the Termux setup steps.")
        if (ctx.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED)
            throw ToolError("Claude Bridge needs the Termux 'Run commands' permission. Grant it in the Claude Bridge app.")

        val id = ids.incrementAndGet()
        val w = Waiter(CountDownLatch(1))
        waits[id] = w
        val pi = PendingIntent.getService(
            ctx, id,
            Intent(ctx, TermuxResultService::class.java).putExtra("id", id),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE
        )
        val argv = (listOf("-lc", script, "bash") + args).toTypedArray()
        val i = Intent("com.termux.RUN_COMMAND")
            .setClassName(PKG, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", argv)
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        try {
            ctx.startService(i)
        } catch (e: Exception) {
            waits.remove(id)
            throw ToolError("Couldn't reach Termux (${e.message}). In Termux run: echo allow-external-apps=true >> ~/.termux/termux.properties")
        }

        if (!w.latch.await(timeoutSec, TimeUnit.SECONDS)) {
            waits.remove(id)
            return Raw("", "", -1, "", true)
        }
        val b = w.result ?: return Raw("", "", -1, "Termux returned no result", false)
        return Raw(
            b.getString("stdout").orEmpty(), b.getString("stderr").orEmpty(),
            b.getInt("exitCode", -1), b.getString("errmsg").orEmpty(), false
        )
    }

    fun run(ctx: Context, command: String, timeoutSec: Long): String {
        val r = exec(ctx, command, emptyList(), timeoutSec.coerceIn(1, 900))
        if (r.timedOut) return "[still running after ${timeoutSec}s]"
        val sb = StringBuilder(r.stdout.takeLast(20000))
        if (r.stderr.isNotBlank()) sb.append("\n[stderr]\n").append(r.stderr.takeLast(6000))
        if (r.errMsg.isNotBlank()) sb.append("\n[termux error] ").append(r.errMsg)
        sb.append("\n[exit ${r.exit}]")
        return sb.toString().trim()
    }

    /**
     * Runs one Claude Code turn: claude -p with the phone MCP server, signed in with
     * the user's Claude plan (API-key variables are cleared so it never bills the API).
     * Args: $1 prompt, $2 MCP config JSON, $3 extra system prompt, $4 session id, $5 model, $6 flags.
     */
    fun claudeAgent(ctx: Context, prompt: String, session: String?, system: String, mcp: String): ClaudeResult {
        val script = "unset ANTHROPIC_API_KEY ANTHROPIC_AUTH_TOKEN; " +
            "export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0; " +
            "mkdir -p ~/claude-bridge && cd ~/claude-bridge; " +
            "command -v claude >/dev/null || { echo 'NOT_INSTALLED' >&2; exit 127; }; " +
            "set -- \"\$1\" --output-format json --model \"\$5\" --strict-mcp-config --mcp-config \"\$2\" " +
            "--append-system-prompt \"\$3\" \${4:+--resume \"\$4\"} \$6; " +
            "exec claude -p \"\$@\""
        val r = exec(
            ctx, script,
            listOf(prompt, mcp, system, session.orEmpty(), Prefs.model, Prefs.claudeCodeFlags),
            20 * 60
        )
        if (r.timedOut) return ClaudeResult("That took over 20 minutes, so I stopped waiting. It may still finish in Termux.", null, false)
        val all = r.stdout + "\n" + r.stderr
        if (r.exit == 127 && all.contains("NOT_INSTALLED"))
            throw ToolError("Claude Code isn't installed in Termux yet. See the setup steps in the Claude Bridge app.")

        val json = r.stdout.lines().map { it.trim() }.lastOrNull { it.startsWith("{") && it.contains("\"result\"") }
            ?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        if (json == null) {
            val missing = all.contains("No conversation found", true) || all.contains("session", true) && all.contains("not found", true)
            if (missing) return ClaudeResult("", null, true)
            val hint = when {
                all.contains("login", true) || all.contains("authenticat", true) || all.contains("Invalid API key", true) ->
                    "Claude Code isn't signed in. Open Termux, run claude, and log in with your Claude account."
                r.errMsg.isNotBlank() -> "Termux error: ${r.errMsg.take(150)}"
                else -> "Claude Code failed: " + all.trim().takeLast(200)
            }
            EventLog.add("Claude Code output: " + all.trim().takeLast(400))
            return ClaudeResult(hint, null, false)
        }
        val text = json.optString("result")
        val sid = json.optString("session_id").ifEmpty { null }
        if (json.optBoolean("is_error") && text.isBlank()) {
            return ClaudeResult("Claude Code hit an error (${json.optString("subtype")}).", sid, false)
        }
        return ClaudeResult(text, sid, false)
    }
}

class TermuxResultService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) {
            Termux.deliver(intent.getIntExtra("id", -1), intent.getBundleExtra("result"))
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
