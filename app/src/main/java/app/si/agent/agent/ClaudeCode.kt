package app.si.agent.agent

import android.content.Context
import app.si.agent.device.RootShell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Installs and starts the official, unmodified Claude Code program in a small Alpine Linux folder on the phone.
 * The user signs in to it in a terminal through Anthropic's own flow; Quadro never sees or stores that login.
 */
object ClaudeCode {
    enum class Stage { UNKNOWN, NO_ROOT, MISSING, INSTALLING, SIGNED_OUT, READY }
    class State(val stage: Stage, val note: String = "")

    val state = MutableStateFlow(State(Stage.UNKNOWN))
    const val DIR = "/data/local/si"
    private const val R = "$DIR/linux"
    const val LOGIN = "su -c \"sh $DIR/run.sh claude auth login\""
    private const val ALPINE = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64"
    private const val KEY = "https://downloads.claude.ai/keys/claude-code.rsa.pub"
    /** Published in the Claude Code setup docs. */
    private const val KEY_SHA = "395759c1f7449ef4cdef305a42e820f3c766d6090d142634ebdb049f113168b6"

    val ready get() = state.value.stage == Stage.READY

    suspend fun refresh() {
        if (state.value.stage == Stage.INSTALLING) return
        if (!RootShell.granted) { state.value = State(Stage.NO_ROOT); return }
        if (RootShell.run("test -x $R/usr/bin/claude -a -f $DIR/run.sh").code != 0) { state.value = State(Stage.MISSING); return }
        val r = RootShell.run("sh $DIR/run.sh claude auth status", 45_000)
        val j = runCatching { JSONObject(r.out.substring(r.out.indexOf('{'))) }.getOrNull()
        state.value = when {
            j == null -> State(Stage.SIGNED_OUT, "Couldn't check the sign-in: ${r.out.take(160)}")
            j.optBoolean("loggedIn") -> State(Stage.READY, listOf(j.optString("subscriptionType"), j.optString("email")).firstOrNull { it.isNotBlank() }.orEmpty())
            else -> State(Stage.SIGNED_OUT)
        }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private suspend fun get(url: String) = Http.bytes(Request.Builder().url(url).build(), url.substringAfter("//").substringBefore("/"))

    suspend fun install(ctx: Context) {
        fun step(s: String) { state.value = State(Stage.INSTALLING, s) }
        suspend fun root(cmd: String, what: String, ms: Long = 60_000) = RootShell.run(cmd, ms).also { if (it.code != 0) throw ApiError("$what failed: ${it.out.takeLast(240)}") }
        try {
            step("Checking space")
            val free = RootShell.run("df -k /data | tail -1").out.split(Regex("\\s+")).getOrNull(3)?.toLongOrNull() ?: Long.MAX_VALUE
            if (free < 900_000) throw ApiError("Claude Code needs about 900 MB free.")
            step("Downloading Linux (4 MB)")
            val y = String(get("$ALPINE/latest-releases.yaml")).split("\n-").first { "alpine-minirootfs" in it }
            val file = Regex("file: (\\S+)").find(y)!!.groupValues[1]; val want = Regex("sha256: ([0-9a-f]{64})").find(y)!!.groupValues[1]
            val tar = get("$ALPINE/$file")
            if (sha(tar) != want) throw ApiError("The Linux download was damaged. Try again.")
            val key = get(KEY)
            if (sha(key) != KEY_SHA) throw ApiError("Claude Code's signing key has changed, so Quadro stopped. Check for an update to Quadro.")
            val tmp = ctx.cacheDir.resolve("setup").apply { mkdirs() }
            withContext(Dispatchers.IO) { tmp.resolve("r.tgz").writeBytes(tar); tmp.resolve("k.pub").writeBytes(key); ctx.assets.open("run.sh").use { i -> tmp.resolve("run.sh").outputStream().use { i.copyTo(it) } } }
            step("Unpacking")
            // Signing in survives a reinstall because only the system files are replaced.
            root("mkdir -p $R && chmod 700 $DIR && cp ${tmp.path}/run.sh $DIR/run.sh && tar -xzf ${tmp.path}/r.tgz -C $R && cp ${tmp.path}/k.pub $R/etc/apk/keys/claude-code.rsa.pub && " +
                "printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > $R/etc/resolv.conf && echo https://downloads.claude.ai/claude-code/apk/stable >> $R/etc/apk/repositories && mkdir -p $R/root/si $R/tmp && chmod 1777 $R/tmp", "Unpacking")
            root("sh $DIR/run.sh id", "Starting Linux")
            step("Downloading Claude Code (about 170 MB)")
            val watch = CoroutineScope(Dispatchers.IO).launch { while (true) { delay(4000); val mb = RootShellSize.of("$R/usr/bin"); if (mb > 0) step("Installing Claude Code, $mb MB of about 320") } }
            try { withContext(Dispatchers.IO) {
                val p = RootShell.start("sh $DIR/run.sh apk add --no-cache --upgrade bash ca-certificates claude-code 2>&1"); p.outputStream.close()
                val out = p.inputStream.bufferedReader().readText()
                if (p.waitFor() != 0) throw ApiError("Download failed: ${out.trim().takeLast(240)}")
            } } finally { watch.cancel() }
            root("sh $DIR/run.sh claude --version", "Starting Claude Code")
            tmp.deleteRecursively()
            state.value = State(Stage.UNKNOWN); refresh()
        } catch (e: Exception) { state.value = State(Stage.MISSING, e.message ?: "Install failed"); if (e is kotlinx.coroutines.CancellationException) throw e }
    }

    private object RootShellSize { fun of(path: String): Int = runCatching { RootShell.start("du -sm $path").let { it.outputStream.close(); it.inputStream.bufferedReader().readText().trim().split(Regex("\\s")).first().toInt() } }.getOrDefault(0) }

    /** Puts text into a root-only file inside the Linux folder. */
    suspend fun put(name: String, text: String) {
        val r = RootShell.run("umask 077; printf %s ${RootShell.quote(text)} > $R/root/si/$name")
        if (r.code != 0) throw ApiError("Couldn't prepare Claude Code: ${r.out.take(120)}")
    }

    fun command(model: String, resume: String?): List<String> = listOf("claude", "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--model", model,
        "--tools", "WebSearch", "--strict-mcp-config", "--mcp-config", "/root/si/mcp.json", "--allowedTools", "mcp__si,WebSearch", "--permission-mode", "dontAsk",
        "--setting-sources", "", "--disable-slash-commands", "--system-prompt-file", "/root/si/system.txt") + (if (resume != null) listOf("--resume", resume) else emptyList())
}

/** Talks to one running Claude Code process. Its tool calls come back to Quadro through [McpServer], so the same safety cards apply. */
class ClaudeBrain(
    private val model: String, private val maxSteps: Int, private val system: () -> String, private val tools: () -> List<ToolDef>, private val exec: suspend (ToolCall) -> ToolResult,
    private val prepare: suspend (mcp: String, system: String) -> Unit = { m, s -> ClaudeCode.put("mcp.json", m); ClaudeCode.put("system.txt", s) },
    private val launch: (List<String>) -> Process = { c -> RootShell.start("sh ${ClaudeCode.DIR}/run.sh " + c.joinToString(" ") { RootShell.quote(it) }) },
) : Brain {
    private val seeds = StringBuilder()
    private var proc: Process? = null
    private var out: BufferedReader? = null
    private var session: String? = null
    private val err = StringBuffer()
    @Volatile private var steps = 0
    private val mcp = McpServer(tools) { c -> if (++steps > maxSteps) ToolResult("Not run: the step limit for one request is reached. Say briefly what is done and what is left.", false) else exec(c) }
    /** Tools Claude Code reported at start, kept for diagnosis. */
    var startInfo: JSONObject? = null; private set

    override fun seed(role: String, text: String) { seeds.append(if (role == "user") "User: " else "Quadro: ").append(text).append('\n') }
    override suspend fun results(r: List<Pair<ToolCall, ToolResult>>): Reply = error("tools run inside the turn")

    private val gate = kotlinx.coroutines.sync.Mutex()
    private suspend fun ensure() = gate.lock().let { try {
        if (proc?.isAlive != true) {
            prepare(mcp.config(), system())
            err.setLength(0)
            proc = launch(ClaudeCode.command(model, session)).also { p ->
                out = p.inputStream.bufferedReader()
                thread(isDaemon = true) { runCatching { p.errorStream.bufferedReader().forEachLine { if (err.length < 2000) err.append(it).append('\n') } } }
            }
        }
    } finally { gate.unlock() } }
    override suspend fun warm() = withContext(Dispatchers.IO) { ensure() }

    override suspend fun user(text: String, images: List<ByteArray>): Reply = withContext(Dispatchers.IO) {
        steps = 0
        ensure()
        val head = if (session == null && seeds.isNotEmpty()) "Earlier in this conversation:\n$seeds\nNow the user says:\n" else ""
        seeds.setLength(0)
        val msg = JSONObject().put("type", "user").put("message", JSONObject().put("role", "user").put("content", content(head + text + "\n\n(" + ToolEngineStatus.line() + ")", images))).put("parent_tool_use_id", JSONObject.NULL).put("session_id", session ?: "")
        val p = proc!!
        val turn = async { runCatching { p.outputStream.write((msg.toString() + "\n").toByteArray()); p.outputStream.flush() }; read() }
        try { turn.await() } catch (e: Throwable) { close(); throw e }
    }

    /** Plain words as before; with photos, the pictures first and then the words, as Claude reads them best. */
    private fun content(text: String, images: List<ByteArray>): Any = if (images.isEmpty()) text else JSONArray().also { a ->
        images.forEach { a.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", java.util.Base64.getEncoder().encodeToString(it)))) }
        a.put(JSONObject().put("type", "text").put("text", text))
    }

    private fun read(): Reply {
        while (true) {
            val line = out!!.readLine() ?: throw ApiError("Claude Code stopped. ${err.toString().trim().takeLast(200).ifEmpty { "Try again." }}")
            val j = runCatching { JSONObject(line) }.getOrNull() ?: continue
            j.optString("session_id").takeIf { it.isNotBlank() }?.let { session = it }
            if (j.optString("type") == "system" && j.optString("subtype") == "init") startInfo = j
            if (j.optString("type") != "result") continue
            val r = j.optString("result")
            if (j.optBoolean("is_error")) {
                session = null
                throw ApiError(if (Regex("log ?in|authenticat|OAuth|credential", RegexOption.IGNORE_CASE).containsMatchIn(r)) "Claude Code isn't signed in. Open Settings and follow the sign-in step." else "Claude Code: ${r.ifBlank { j.optString("subtype") }.take(240)}")
            }
            return Reply(r.trim(), emptyList())
        }
    }

    /** Ends the process. The conversation can still be resumed. */
    override fun close() { mcp.cancelCalls(); proc?.let { runCatching { it.outputStream.close() }; it.destroy() }; proc = null }
    override fun dispose() { close(); mcp.stop() }
}

/** A minimal MCP server on this phone only, guarded by a random token. */
class McpServer(private val tools: () -> List<ToolDef>, private val exec: suspend (ToolCall) -> ToolResult) {
    private val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init { thread(isDaemon = true, name = "si-mcp") { while (!socket.isClosed) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { s.use(::serve) } } } } }

    fun config(): String = JSONObject().put("mcpServers", JSONObject().put("si", JSONObject().put("type", "http").put("url", "http://127.0.0.1:${socket.localPort}/mcp").put("headers", JSONObject().put("Authorization", "Bearer $token")))).toString()
    fun cancelCalls() { scope.coroutineContext[Job]?.cancelChildren() }
    fun stop() { runCatching { socket.close() }; scope.cancel() }

    private fun serve(s: Socket) {
        val i = s.getInputStream().buffered()
        fun line(): String { val b = StringBuilder(); while (true) { val c = i.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
        val method = line().substringBefore(' ')
        var len = 0; var auth = ""
        while (true) { val h = line(); if (h.isEmpty()) break; val v = h.substringAfter(':').trim(); when (h.substringBefore(':').lowercase()) { "content-length" -> len = v.toIntOrNull() ?: 0; "authorization" -> auth = v } }
        fun reply(code: String, body: String = "") { val b = body.toByteArray(); s.getOutputStream().apply { write("HTTP/1.1 $code\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() } }
        if (!MessageDigest.isEqual(auth.toByteArray(), "Bearer $token".toByteArray())) return reply("401 Unauthorized")
        if (method != "POST") return reply("405 Method Not Allowed")
        if (len !in 1..4_000_000) return reply("400 Bad Request")
        val q = JSONObject(String(i.readNBytes(len)))
        if (!q.has("id")) return reply("202 Accepted")
        val res = JSONObject().put("jsonrpc", "2.0").put("id", q.get("id"))
        when (q.optString("method")) {
            "initialize" -> res.put("result", JSONObject().put("protocolVersion", q.optJSONObject("params")?.optString("protocolVersion") ?: "2025-06-18").put("capabilities", JSONObject().put("tools", JSONObject())).put("serverInfo", JSONObject().put("name", "si").put("version", "1.1")))
            "ping" -> res.put("result", JSONObject())
            "tools/list" -> res.put("result", JSONObject().put("tools", JSONArray(tools().map { JSONObject().put("name", it.name).put("description", it.desc).put("inputSchema", it.schema()) })))
            "tools/call" -> {
                val p = q.getJSONObject("params")
                val r = runBlocking { runCatching { scope.async { exec(ToolCall(p.getString("name"), p.optJSONObject("arguments") ?: JSONObject())) }.await() }.getOrElse { ToolResult("Stopped by the user.", false) } }
                val c = JSONArray().put(JSONObject().put("type", "text").put("text", r.text))
                r.image?.let { c.put(JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", java.util.Base64.getEncoder().encodeToString(it))) }
                res.put("result", JSONObject().put("content", c).put("isError", !r.ok))
            }
            else -> res.put("error", JSONObject().put("code", -32601).put("message", "not supported"))
        }
        reply("200 OK", res.toString())
    }
}
