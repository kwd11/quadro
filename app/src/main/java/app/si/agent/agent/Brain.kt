package app.si.agent.agent

import android.util.Base64
import app.si.agent.Config
import app.si.agent.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiError(message: String) : Exception(message)

object Http {
    val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    val JSON = "application/json".toMediaType()
    var geminiBase = "https://generativelanguage.googleapis.com/v1beta"
    var openaiBase = "https://api.openai.com/v1"

    suspend fun bytes(req: Request, who: String): ByteArray {
        var wait = 1500L
        repeat(3) { attempt ->
            val (code, body) = suspendCancellableCoroutine<Pair<Int, ByteArray>> { k ->
                val c = client.newCall(req)
                k.invokeOnCancellation { c.cancel() }
                c.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) { if (k.isActive) k.resumeWithException(ApiError("Can't reach $who. Check the connection.")) }
                    override fun onResponse(call: Call, response: Response) { runCatching { response.use { it.code to it.body!!.bytes() } }.onSuccess { if (k.isActive) k.resume(it) }.onFailure { if (k.isActive) k.resumeWithException(ApiError("$who dropped the connection.")) } }
                })
            }
            if (code in 200..299) return body
            if (code !in setOf(429, 500, 502, 503, 529) || attempt == 2) {
                val msg = runCatching { val j = JSONObject(String(body)); (j.optJSONObject("error")?.optString("message") ?: j.optString("error")).ifBlank { j.optString("detail") } }.getOrDefault("").take(240)
                throw ApiError(when (code) { 401, 403 -> "$who rejected the API key. $msg"; 404 -> "$who doesn't know that model or address. $msg"; 429 -> "$who limit reached. $msg"; else -> "$who error $code. $msg" }.trim())
            }
            delay(wait); wait *= 3
        }
        error("unreachable")
    }

    suspend fun json(url: String, body: JSONObject, who: String, vararg headers: Pair<String, String>): JSONObject =
        JSONObject(String(bytes(Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).also { b -> headers.forEach { (k, v) -> b.header(k, v) } }.build(), who)))

    suspend fun post(url: String, body: RequestBody, who: String, vararg headers: Pair<String, String>) =
        bytes(Request.Builder().url(url).post(body).also { b -> headers.forEach { (k, v) -> b.header(k, v) } }.build(), who)
}

class Reply(val text: String, val calls: List<ToolCall>)

/** One conversation with a model. Keeps the provider's own message format so nothing is lost between tool steps. */
interface Brain {
    fun seed(role: String, text: String)
    /** [images] are JPEGs the user attached. */
    suspend fun user(text: String, images: List<ByteArray> = emptyList()): Reply
    suspend fun results(r: List<Pair<ToolCall, ToolResult>>): Reply
    suspend fun warm() {}
    fun close() {}
    fun dispose() {}

    companion object {
        fun create(c: Config, key: (String) -> String, system: () -> String, tools: () -> List<ToolDef>, exec: suspend (ToolCall) -> ToolResult): Brain = when (c.provider) {
            Provider.CLAUDE -> ClaudeBrain(c.claudeModel, c.maxSteps, system, tools, exec)
            Provider.GEMINI -> GeminiBrain(key("gemini"), c.geminiModel, system, tools)
            Provider.OPENAI -> OpenAiBrain(Http.openaiBase, key("openai"), c.openaiModel, "OpenAI", system, tools)
            Provider.CUSTOM -> OpenAiBrain(c.customUrl.trimEnd('/'), key("custom"), c.customModel, "Your server", system, tools)
            else -> OpenAiBrain(c.provider.base, key(c.provider.name.lowercase()), c.models[c.provider].orEmpty(), c.provider.label, system, tools, c.provider)
        }
        /** Screen dumps get stale fast, so only the latest few are kept in full. */
        const val KEEP_RESULTS = 6
        const val STALE = "(old result dropped)"
    }
}

class GeminiBrain(private val key: String, private val model: String, private val system: () -> String, private val tools: () -> List<ToolDef>) : Brain {
    private val contents = ArrayList<JSONObject>()
    private fun part(t: String) = JSONObject().put("text", t)
    private fun content(role: String, parts: JSONArray) = JSONObject().put("role", role).put("parts", parts)

    override fun seed(role: String, text: String) { contents += content(if (role == "user") "user" else "model", JSONArray().put(part(text))) }

    override suspend fun user(text: String, images: List<ByteArray>): Reply = send(content("user", JSONArray().put(part(text)).also { p -> images.forEach { p.put(picture(it)) } }))
    private fun picture(b: ByteArray) = JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(b, Base64.NO_WRAP)))

    override suspend fun results(r: List<Pair<ToolCall, ToolResult>>): Reply {
        val parts = JSONArray()
        r.forEach { (c, res) ->
            parts.put(JSONObject().put("functionResponse", JSONObject().put("name", c.name).also { if (c.id != null) it.put("id", c.id) }.put("response", JSONObject().put(if (res.ok) "result" else "error", res.text))))
        }
        r.mapNotNull { it.second.image }.forEach { parts.put(picture(it)) }
        return send(content("user", parts))
    }

    private suspend fun send(next: JSONObject): Reply {
        if (key.isBlank()) throw ApiError("Add your Gemini API key in Settings first.")
        val mark = contents.size
        contents += next
        try {
            trim()
            val body = JSONObject().put("systemInstruction", JSONObject().put("parts", JSONArray().put(part(system()))))
                .put("contents", JSONArray(contents))
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray(tools().map { it.declaration() }))))
            val j = Http.json("${Http.geminiBase}/models/$model:generateContent", body, "Gemini", "x-goog-api-key" to key)
            val cand = j.optJSONArray("candidates")?.optJSONObject(0) ?: throw ApiError("Gemini declined to answer that.")
            val c = cand.optJSONObject("content")
            val parts = c?.optJSONArray("parts") ?: throw ApiError("Gemini returned nothing (${cand.optString("finishReason", "no reason given")}).")
            // Stored untouched: it carries thought signatures Gemini needs back on the next step.
            contents += c.put("role", "model")
            val list = (0 until parts.length()).map { parts.getJSONObject(it) }
            return Reply(list.filter { it.has("text") && !it.optBoolean("thought") }.joinToString("") { it.getString("text") }.trim(),
                list.mapNotNull { it.optJSONObject("functionCall") }.map { ToolCall(it.getString("name"), it.optJSONObject("args") ?: JSONObject(), it.optString("id").ifEmpty { null }) })
        } catch (e: Throwable) { while (contents.size > mark) contents.removeAt(contents.size - 1); throw e }
    }

    private fun trim() {
        var seen = 0; var shown = 0
        for (c in contents.asReversed()) {
            val p = c.getJSONArray("parts")
            // Attached photos are sent again with every step, so only the latest two sets stay.
            if (isPlainUser(c) && p.length() > 1 && p.getJSONObject(1).has("inlineData") && ++shown > 2) c.put("parts", JSONArray().put(p.getJSONObject(0)))
            if (!(0 until p.length()).any { p.getJSONObject(it).has("functionResponse") }) continue
            if (++seen <= Brain.KEEP_RESULTS) continue
            val kept = JSONArray()
            for (i in 0 until p.length()) p.getJSONObject(i).let { x -> x.optJSONObject("functionResponse")?.let { it.put("response", JSONObject().put("result", Brain.STALE)); kept.put(x) } }
            c.put("parts", kept)
        }
        while (contents.size > 120) { contents.removeAt(0); while (contents.isNotEmpty() && !isPlainUser(contents[0])) contents.removeAt(0) }
    }
    private fun isPlainUser(c: JSONObject) = c.optString("role") == "user" && c.getJSONArray("parts").let { p -> p.length() > 0 && p.getJSONObject(0).has("text") }
}

class OpenAiBrain(private val base: String, private val key: String, private val model: String, private val who: String, private val system: () -> String, private val tools: () -> List<ToolDef>, private val provider: Provider? = null) : Brain {
    private val msgs = ArrayList<JSONObject>()
    private fun m(role: String, content: Any) = JSONObject().put("role", role).put("content", content)
    override fun seed(role: String, text: String) { msgs += m(if (role == "user") "user" else "assistant", text) }
    override suspend fun user(text: String, images: List<ByteArray>) = send(listOf(m("user", if (images.isEmpty()) text else JSONArray().put(JSONObject().put("type", "text").put("text", text)).also { a -> images.forEach { a.put(picture(it)) } })))
    private fun picture(b: ByteArray) = JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + Base64.encodeToString(b, Base64.NO_WRAP)))
    override suspend fun results(r: List<Pair<ToolCall, ToolResult>>) = send(
        r.map { (c, res) -> m("tool", res.text).put("tool_call_id", c.id ?: c.name) } + r.mapNotNull { it.second.image }.map {
            m("user", JSONArray().put(JSONObject().put("type", "text").put("text", "Picture from the tool:")).put(picture(it)))
        })

    private suspend fun send(next: List<JSONObject>): Reply {
        if (key.isBlank() && (who == "OpenAI" || provider != null)) throw ApiError("Add your $who API key in Settings first.")
        if (model.isBlank()) throw ApiError("Choose a $who model in Settings first.")
        val mark = msgs.size
        msgs += next
        try {
            msgs.filter { it.optString("role") == "tool" }.dropLast(Brain.KEEP_RESULTS * 2).forEach { it.put("content", Brain.STALE) }
            msgs.filter { it.opt("content") is JSONArray }.dropLast(4).forEach { it.put("content", it.getJSONArray("content").getJSONObject(0).getString("text") + " " + Brain.STALE) }
            val body = JSONObject().put("model", model).put("messages", JSONArray(listOf(m("system", system())) + msgs))
                .put("tools", JSONArray(tools().map { JSONObject().put("type", "function").put("function", JSONObject().put("name", it.name).put("description", it.desc).put("parameters", it.schema())) }))
            val j = Http.json("$base/chat/completions", body, who, *headers(key, provider))
            val msg = j.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val tc = msg.optJSONArray("tool_calls")
            msgs += m("assistant", if (msg.isNull("content")) "" else msg.optString("content")).also {
                if (tc != null && tc.length() > 0) it.put("tool_calls", tc)
                // Reasoning models lose their thread between tool steps unless they get their own notes back.
                when (provider) { Provider.OPENROUTER -> "reasoning_details"; Provider.DEEPSEEK -> "reasoning_content"; else -> null }?.let { k -> if (!msg.isNull(k)) it.put(k, msg.get(k)) }
            }
            val calls = tc?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().map { t ->
                val f = t.getJSONObject("function")
                ToolCall(f.getString("name"), when (val x = f.opt("arguments")) { is JSONObject -> x; else -> runCatching { JSONObject(x.toString().ifBlank { "{}" }) }.getOrDefault(JSONObject()) }, t.optString("id").ifEmpty { null })
            }
            return Reply((if (msg.isNull("content")) "" else msg.optString("content")).replace(Regex("(?s)<think>.*?</think>"), "").trim(), calls)
        } catch (e: Throwable) { while (msgs.size > mark) msgs.removeAt(msgs.size - 1); throw e }
    }
}

private fun headers(key: String, p: Provider?): Array<Pair<String, String>> = buildList {
    if (key.isNotBlank()) add("Authorization" to "Bearer $key")
    if (p == Provider.OPENROUTER) add("X-OpenRouter-Title" to "Quadro")
}.toTypedArray()

/** The models a provider offers right now, so nothing here goes out of date. */
object Models {
    class Item(val id: String, val name: String)

    suspend fun list(p: Provider, key: String, base: String = p.base): List<Item> {
        if (key.isBlank()) throw ApiError("Save your ${p.label} key first.")
        val req = Request.Builder().url("$base/models").also { b ->
            headers(key, p).forEach { (k, v) -> b.header(k, v) }
            // Claude's list is its own API rather than the OpenAI-style one, so it takes its own headers.
            if (p == Provider.ANTHROPIC) { b.removeHeader("Authorization"); b.header("x-api-key", key); b.header("anthropic-version", "2023-06-01") }
        }.build()
        return parse(JSONObject(String(Http.bytes(req, p.label))))
    }

    /** Quadro works by calling tools, so models that say they can't are left out. */
    fun parse(j: JSONObject): List<Item> {
        val a = j.optJSONArray("data") ?: j.optJSONArray("models") ?: return emptyList()
        return (0 until a.length()).mapNotNull { n ->
            val m = a.optJSONObject(n) ?: return@mapNotNull null; val id = m.optString("id").ifBlank { return@mapNotNull null }
            val can = m.optJSONArray("supported_parameters"); if (can != null && (0 until can.length()).none { can.optString(it) == "tools" }) return@mapNotNull null
            if (m.optJSONObject("capabilities")?.let { it.has("function_calling") && !it.optBoolean("function_calling") } == true) return@mapNotNull null
            if (Regex("whisper|embed|tts|guard|moderation|ocr|image|video|audio", RegexOption.IGNORE_CASE).containsMatchIn(id)) return@mapNotNull null
            Item(id, m.optString("name").ifBlank { m.optString("display_name") }.ifBlank { id })
        }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }
}
