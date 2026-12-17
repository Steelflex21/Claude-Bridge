package com.claudebridge

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The shell run in Termux. Kept apart from Android code so it can be tested. */
object Scripts {
    /** Args: $1 prompt, $2 MCP config, $3 system prompt, $4 session id, $5 model, $6 flags, $7 run id. */
    val RUN = """
unset ANTHROPIC_API_KEY ANTHROPIC_AUTH_TOKEN
export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0
mkdir -p "${'$'}HOME/claude-bridge" && cd "${'$'}HOME/claude-bridge" || exit 1
command -v claude >/dev/null || { echo NOT_INSTALLED >&2; exit 127; }
find . -maxdepth 1 -name ".run-*" -mmin +60 -delete 2>/dev/null
echo ${'$'}${'$'} > ".run-${'$'}7"
set -- "${'$'}1" --model "${'$'}5" --output-format json --strict-mcp-config --mcp-config "${'$'}2" --append-system-prompt "${'$'}3" ${'$'}{4:+--resume "${'$'}4"} ${'$'}6
exec claude -p "${'$'}@"
""".trim()

    /** Args: $1 run id. Stops exactly that run. */
    val KILL = """
f="${'$'}HOME/claude-bridge/.run-${'$'}1"
for i in 1 2 3 4 5 6; do [ -s "${'$'}f" ] && break; sleep 0.5; done
p=${'$'}(cat "${'$'}f" 2>/dev/null); [ -n "${'$'}p" ] || exit 0
kids=${'$'}(pgrep -P "${'$'}p" 2>/dev/null)
kill -TERM ${'$'}p ${'$'}kids 2>/dev/null
sleep 1
kill -KILL ${'$'}p ${'$'}kids 2>/dev/null
rm -f "${'$'}f"
exit 0
""".trim()

    val CHECK = "command -v claude >/dev/null || { echo NOT_INSTALLED; exit 0; }; claude --version"
}

/**
 * Runs commands in Termux through its RUN_COMMAND intent and waits for the result.
 * Termux setup: `echo allow-external-apps=true >> ~/.termux/termux.properties`.
 */
object Termux {
    const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val HOME = "/data/data/com.termux/files/home"

    class Waiter(val latch: CountDownLatch) {
        @Volatile var result: Bundle? = null
        @Volatile var aborted = false
        fun abort() {
            aborted = true
            latch.countDown()
        }
    }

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

    class ClaudeResult(val text: String, val sessionId: String? = null, val sessionMissing: Boolean = false, val model: String? = null)

    private fun exec(ctx: Context, script: String, args: List<String>, timeoutSec: Long, w: Waiter = Waiter(CountDownLatch(1))): Raw {
        if (!installed(ctx)) throw ToolError("Termux isn't installed. Open Claude Bridge on your phone and follow the Termux setup steps.")
        if (ctx.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED)
            throw ToolError("Claude Bridge needs the Termux 'Run commands' permission. Grant it in the Claude Bridge app.")

        val id = ids.incrementAndGet()
        waits[id] = w
        val pi = PendingIntent.getService(
            ctx, id,
            Intent(ctx, TermuxResultService::class.java).putExtra("id", id),
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_MUTABLE
        )
        val i = Intent("com.termux.RUN_COMMAND")
            .setClassName(PKG, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", BASH)
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", (listOf("-lc", script, "bash") + args).toTypedArray())
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        try {
            ctx.startService(i)
        } catch (e: Exception) {
            waits.remove(id)
            throw ToolError("Couldn't reach Termux (${e.message}). Open Termux once, and check that allow-external-apps=true is in ~/.termux/termux.properties")
        }

        val finished = w.latch.await(timeoutSec, TimeUnit.SECONDS)
        waits.remove(id)
        if (!finished || w.aborted) return Raw("", "", -1, "", true)
        val b = w.result ?: return Raw("", "", -1, "Termux returned no result", false)
        return Raw(
            b.getString("stdout").orEmpty(), b.getString("stderr").orEmpty(),
            b.getInt("exitCode", -1), b.getString("errmsg").orEmpty(), false
        )
    }

    /** For the setup screen: is Claude Code there, and which version? */
    fun check(ctx: Context): String = try {
        val r = exec(ctx, Scripts.CHECK, emptyList(), 30)
        when {
            r.timedOut -> "Termux didn't answer. Open Termux once, then try again."
            r.errMsg.isNotBlank() -> "Termux error: ${r.errMsg}"
            r.stdout.contains("NOT_INSTALLED") -> "Termux works, but Claude Code isn't installed in it yet."
            r.exit != 0 -> "Claude Code is installed but didn't start: " + (r.stderr + r.stdout).trim().takeLast(200)
            else -> "Termux works. Claude Code ${r.stdout.trim()}"
        }
    } catch (e: ToolError) {
        e.message.orEmpty()
    }

    fun kill(ctx: Context, runId: String) {
        try {
            exec(ctx, Scripts.KILL, listOf(runId), 15)
        } catch (e: Exception) {
            EventLog.add("Couldn't stop Claude Code: ${e.message}")
        }
    }

    /** One Claude Code turn with the phone tools, signed in with the user's Claude plan (never an API key). */
    fun claude(ctx: Context, runId: String, waiter: Waiter, prompt: String, session: String?, system: String, mcp: String): ClaudeResult {
        val minutes = 20L
        val r = exec(ctx, Scripts.RUN, listOf(prompt, mcp, system, session.orEmpty(), Prefs.modelArg, flags(), runId), minutes * 60, waiter)
        if (waiter.aborted) return ClaudeResult("Stopped.")
        if (r.timedOut) {
            kill(ctx, runId)
            return ClaudeResult("That took over $minutes minutes, so I stopped it.")
        }
        val all = r.stdout + "\n" + r.stderr
        if (r.exit == 127 && all.contains("NOT_INSTALLED"))
            throw ToolError("Claude Code isn't installed in Termux yet. See the setup steps in the Claude Bridge app.")

        val json = r.stdout.lines().map { it.trim() }.lastOrNull { it.startsWith("{") && it.contains("\"result\"") }
            ?.let { try { JSONObject(it) } catch (_: Exception) { null } }
        if (json == null) {
            if (all.contains("No conversation found", true) || (all.contains("session", true) && all.contains("not found", true)))
                return ClaudeResult("", sessionMissing = true)
            EventLog.add("Claude Code output: " + all.trim().takeLast(400))
            return ClaudeResult(
                when {
                    all.contains("login", true) || all.contains("authenticat", true) || all.contains("Invalid API key", true) ->
                        "Claude Code isn't signed in. Open Termux, run claude, and log in with your Claude account."
                    r.errMsg.isNotBlank() -> "Termux error: ${r.errMsg.take(150)}"
                    else -> "Claude Code failed: " + all.trim().takeLast(200)
                }
            )
        }
        val sid = json.optString("session_id").ifEmpty { null }
        var used: String? = null
        var most = -1L
        json.optJSONObject("modelUsage")?.let { m ->
            for (k in m.keys()) {
                val n = m.optJSONObject(k)?.optLong("outputTokens") ?: 0
                if (n > most) { most = n; used = k }
            }
        }
        val text = json.optString("result")
        if (json.optBoolean("is_error") && text.isBlank())
            return ClaudeResult("Claude Code hit an error (${json.optString("subtype")}).", sid, model = used)
        return ClaudeResult(text, sid, model = used)
    }

    private fun flags(): String {
        val coding = "Bash,Read,Write,Edit,Glob,Grep"
        val tools = if (Prefs.codingTools) "--allowedTools mcp__phone,WebSearch,WebFetch,$coding"
        else "--allowedTools mcp__phone,WebSearch,WebFetch --disallowedTools $coding"
        return (tools + " " + Prefs.extraFlags).trim()
    }
}

class TermuxResultService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null) Termux.deliver(intent.getIntExtra("id", -1), intent.getBundleExtra("result"))
        stopSelf(startId)
        return START_NOT_STICKY
    }
}
