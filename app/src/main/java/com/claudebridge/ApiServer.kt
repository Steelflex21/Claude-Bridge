package com.claudebridge

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private const val MAX_BODY = 4 * 1024 * 1024

/**
 * OpenAI-compatible endpoint: POST /v1/chat/completions (any POST path works),
 * Authorization: Bearer <token>. Supports stream=true (SSE) and plain JSON.
 */
class ApiServer(private val appCtx: android.content.Context, host: String, port: Int) : NanoHTTPD(host, port) {

    override fun useGzipWhenAccepted(r: Response): Boolean = false

    @Volatile private var closed = false

    /** Stops for good. The second stop() catches a connection that arrived while the first was closing the others. */
    fun shutDown() {
        closed = true
        stop()
        stop()
    }

    override fun serve(session: IHTTPSession): Response {
        if (closed) return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "text/plain", "Stopped").also { it.closeConnection(true) }
        return try {
            route(session)
        } catch (e: Exception) {
            EventLog.add("Server error: ${e.message}")
            json(Response.Status.INTERNAL_ERROR, errorBody(e.message ?: "error", "server_error"))
        }
    }

    private fun route(session: IHTTPSession): Response {
        val uri = session.uri ?: "/"
        if (uri.startsWith("/mcp")) return mcp(session)
        when (session.method) {
            Method.OPTIONS -> return cors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""))
            Method.GET -> {
                if (uri == "/health") return newFixedLengthResponse(Response.Status.OK, "text/plain", "claude-bridge-ok")
                if (uri.endsWith("/models")) {
                    if (!authorized(session)) return unauthorized()
                    val m = JSONObject().put("id", "claude-bridge").put("object", "model")
                        .put("created", 1700000000).put("owned_by", "claude-bridge")
                    return json(Response.Status.OK, JSONObject().put("object", "list").put("data", JSONArray().put(m)))
                }
                return cors(
                    newFixedLengthResponse(
                        Response.Status.OK, "text/plain",
                        "Claude Bridge is running. POST /v1/chat/completions with Authorization: Bearer <token>."
                    )
                )
            }
            Method.POST -> {}
            else -> return json(Response.Status.METHOD_NOT_ALLOWED, errorBody("Method not allowed", "invalid_request_error"))
        }

        val body = readBody(session) // read it even if rejected, so the connection stays in step
        if (!authorized(session)) {
            EventLog.add("Rejected request with wrong token")
            return unauthorized()
        }

        val req = try {
            JSONObject(body)
        } catch (e: Exception) {
            return json(Response.Status.BAD_REQUEST, errorBody("Body must be JSON", "invalid_request_error"))
        }

        val msgs = req.optJSONArray("messages") ?: JSONArray()
        var userText = ""
        var lastUserIdx = -1
        for (i in msgs.length() - 1 downTo 0) {
            val m = msgs.optJSONObject(i) ?: continue
            if (m.optString("role") == "user") {
                userText = contentText(m.opt("content"))
                lastUserIdx = i
                break
            }
        }
        if (userText.isBlank()) userText = req.optString("prompt", req.optString("input", ""))

        val history = ArrayList<Pair<String, String>>()
        for (i in 0 until msgs.length()) {
            if (i == lastUserIdx) continue
            val m = msgs.optJSONObject(i) ?: continue
            val role = m.optString("role")
            if (role != "user" && role != "assistant") continue
            val t = contentText(m.opt("content"))
            if (t.isNotBlank()) history.add(role to t)
        }

        val model = req.optString("model", "claude-bridge").ifEmpty { "claude-bridge" }
        val stream = req.optBoolean("stream", false)
        val budgetMs = Prefs.budgetSec * 1000L

        EventLog.user(userText, "Even app")

        if (!stream) {
            val reply = Agent.handle(userText, history, budgetMs)
            if (reply.isNotBlank()) EventLog.claude(reply)
            return json(Response.Status.OK, completion(model, reply))
        }

        // Streaming: open the stream at once, keep it alive while the agent works.
        val pin = PipedInputStream(64 * 1024)
        val pout = PipedOutputStream(pin)
        val id = "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24)
        thread(name = "sse-$id") {
            fun send(s: String) {
                pout.write(s.toByteArray(Charsets.UTF_8))
                pout.flush()
            }
            try {
                send(sse(chunk(id, model, JSONObject().put("role", "assistant").put("content", ""), null)))
                val result = AtomicReference<String?>(null)
                val worker = thread { result.set(Agent.handle(userText, history, budgetMs)) }
                while (worker.isAlive) {
                    worker.join(4000)
                    if (worker.isAlive) send(": keep-alive\n\n")
                }
                val reply = result.get() ?: "Sorry, something went wrong."
                if (reply.isNotBlank()) EventLog.claude(reply)
                send(sse(chunk(id, model, JSONObject().put("content", reply), null)))
                send(sse(chunk(id, model, JSONObject(), "stop")))
                send("data: [DONE]\n\n")
            } catch (_: IOException) {
                // client went away
            } finally {
                try { pout.close() } catch (_: IOException) {}
            }
        }
        val r = newChunkedResponse(Response.Status.OK, "text/event-stream", pin)
        r.addHeader("Cache-Control", "no-cache")
        r.addHeader("X-Accel-Buffering", "no")
        return cors(r)
    }

    /** MCP (streamable HTTP, JSON responses) exposing the phone tools to Claude Code, on this phone only. */
    private fun mcp(session: IHTTPSession): Response {
        val body = if (session.method == Method.POST) readBody(session) else ""
        val local = session.remoteIpAddress.let { it == null || it.startsWith("127.") || it == "::1" }
        if (!local || !Agent.toolsAllowed(givenToken(session)))
            return newFixedLengthResponse(Response.Status.UNAUTHORIZED, "text/plain", "This task has ended or was stopped")
        if (session.method == Method.DELETE) return newFixedLengthResponse(Response.Status.OK, "text/plain", "")
        if (session.method != Method.POST) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "POST only")
        }
        val req = try {
            JSONObject(body)
        } catch (e: Exception) {
            return json(Response.Status.BAD_REQUEST, rpcError(JSONObject.NULL, -32700, "Parse error"))
        }
        if (!req.has("id") || req.isNull("id")) {
            return newFixedLengthResponse(Response.Status.ACCEPTED, "text/plain", "")
        }
        val id = req.get("id")
        val params = req.optJSONObject("params") ?: JSONObject()
        val result: JSONObject = when (req.optString("method")) {
            "initialize" -> JSONObject()
                .put("protocolVersion", params.optString("protocolVersion").ifEmpty { "2025-06-18" })
                .put("capabilities", JSONObject().put("tools", JSONObject()))
                .put("serverInfo", JSONObject().put("name", "phone").put("version", "3.0"))
                .put("instructions", "Tools that control the user's Android phone.")
            "tools/list" -> JSONObject().put("tools", Tools.mcpTools())
            "tools/call" -> {
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                Agent.step = name.replace('_', ' ')
                EventLog.add("tool $name ${args.toString().take(120)}")
                val out = Tools.execute(appCtx, name, args)
                JSONObject().put("content", toMcpContent(out.content)).put("isError", out.isError)
            }
            "ping" -> JSONObject()
            else -> return json(Response.Status.OK, rpcError(id, -32601, "Method not found"))
        }
        return json(Response.Status.OK, JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result))
    }

    private fun toMcpContent(blocks: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until blocks.length()) {
            val b = blocks.getJSONObject(i)
            if (b.optString("type") == "image") {
                val src = b.getJSONObject("source")
                out.put(
                    JSONObject().put("type", "image").put("data", src.getString("data"))
                        .put("mimeType", src.optString("media_type", "image/jpeg"))
                )
            } else {
                out.put(JSONObject().put("type", "text").put("text", b.optString("text")))
            }
        }
        return out
    }

    private fun rpcError(id: Any, code: Int, msg: String) = JSONObject().put("jsonrpc", "2.0").put("id", id)
        .put("error", JSONObject().put("code", code).put("message", msg))

    private fun givenToken(s: IHTTPSession): String {
        val h = s.headers
        return (h["authorization"]?.replace(Regex("^bearer\\s+", RegexOption.IGNORE_CASE), "")
            ?: h["x-api-key"] ?: h["api-key"] ?: "").trim()
    }

    private fun authorized(s: IHTTPSession): Boolean {
        val given = givenToken(s)
        val want = Prefs.token
        if (want.isEmpty() || given.isEmpty()) return false
        return MessageDigest.isEqual(given.toByteArray(), want.toByteArray())
    }

    private fun readBody(s: IHTTPSession): String {
        if (s.headers["transfer-encoding"]?.contains("chunked", true) == true)
            return String(Http.readChunked(s.inputStream, MAX_BODY), Charsets.UTF_8)
        val len = s.headers["content-length"]?.toIntOrNull() ?: 0
        if (len <= 0) return "{}"
        if (len > MAX_BODY) throw IOException("Request too large")
        return String(Http.readExactly(s.inputStream, len), Charsets.UTF_8)
    }

    private fun contentText(c: Any?): String = when (c) {
        is String -> c
        is JSONArray -> buildString {
            for (i in 0 until c.length()) {
                val p = c.optJSONObject(i) ?: continue
                if (p.optString("type") == "text" || p.has("text")) {
                    if (isNotEmpty()) append('\n')
                    append(p.optString("text"))
                }
            }
        }
        null, JSONObject.NULL -> ""
        else -> c.toString()
    }

    private fun completion(model: String, text: String): JSONObject {
        val msg = JSONObject().put("role", "assistant").put("content", text)
        val choice = JSONObject().put("index", 0).put("message", msg).put("finish_reason", "stop")
        val usage = JSONObject().put("prompt_tokens", 0).put("completion_tokens", 0).put("total_tokens", 0)
        return JSONObject()
            .put("id", "chatcmpl-" + UUID.randomUUID().toString().replace("-", "").take(24))
            .put("object", "chat.completion")
            .put("created", System.currentTimeMillis() / 1000)
            .put("model", model)
            .put("choices", JSONArray().put(choice))
            .put("usage", usage)
    }

    private fun chunk(id: String, model: String, delta: JSONObject, finish: String?): JSONObject {
        val choice = JSONObject().put("index", 0).put("delta", delta)
            .put("finish_reason", finish ?: JSONObject.NULL)
        return JSONObject().put("id", id).put("object", "chat.completion.chunk")
            .put("created", System.currentTimeMillis() / 1000).put("model", model)
            .put("choices", JSONArray().put(choice))
    }

    private fun sse(o: JSONObject) = "data: $o\n\n"

    private fun errorBody(msg: String, type: String) =
        JSONObject().put("error", JSONObject().put("message", msg).put("type", type))

    private fun unauthorized() =
        json(Response.Status.UNAUTHORIZED, errorBody("Invalid or missing token", "invalid_request_error"))

    private fun json(status: Response.Status, o: JSONObject): Response =
        cors(newFixedLengthResponse(status, "application/json", o.toString()))

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Headers", "Authorization, Content-Type, x-api-key")
        r.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        return r
    }
}
