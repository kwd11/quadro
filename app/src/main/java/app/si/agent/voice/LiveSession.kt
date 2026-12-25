package app.si.agent.voice

import android.content.Context
import android.util.Base64
import app.si.agent.Settings
import app.si.agent.agent.Agent
import app.si.agent.agent.Http
import app.si.agent.agent.Phase
import app.si.agent.agent.ToolCall
import app.si.agent.agent.Tools
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import uniffi.si_core.VoiceDsp
import uniffi.si_core.VoiceEvent
import java.util.concurrent.ConcurrentHashMap

/** Full-duplex voice with Gemini Live over a WebSocket, using the same tools and safety cards. */
class LiveSession(private val ctx: Context, private val scope: CoroutineScope, private val settings: Settings, private val agent: Agent, private val dsp: VoiceDsp, private val onClosed: () -> Unit) {
    private var ws: WebSocket? = null
    private var mic: Mic? = null
    private val audio = Channel<ByteArray>(Channel.UNLIMITED)
    private val player = Player(24000) { b, o, n -> agent.level.value = dsp.playback(b.copyOfRange(o, o + n)); lastPlay = System.currentTimeMillis() }
    @Volatile private var lastPlay = 0L
    @Volatile private var closed = false
    /** Set when the user talks over Quadro, until the server confirms, so late audio isn't played. */
    @Volatile private var muted = false
    private var pump: Job? = null
    private val calls = ConcurrentHashMap<String, Job>()
    private val heard = StringBuilder(); private val said = StringBuilder()

    private val playing get() = System.currentTimeMillis() - lastPlay < 250

    fun start() {
        val key = settings.secret("gemini")
        if (key.isBlank()) { agent.say("error", "Gemini Live needs your Gemini key in Settings."); close(); return }
        agent.phase.value = Phase.THINKING; agent.status.value = "Connecting"
        dsp.reset()
        pump = scope.launch(Dispatchers.IO) { for (a in audio) { if (!muted) { agent.phase.value = Phase.SPEAKING; player.write(a) }; if (audio.isEmpty && !closed && agent.phase.value == Phase.SPEAKING) { player.drain(); if (audio.isEmpty) agent.phase.value = Phase.LISTENING } } }
        ws = Http.client.newWebSocket(Request.Builder().url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent").header("x-goog-api-key", key).build(), object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) { w.send(setup().toString()) }
            override fun onMessage(w: WebSocket, text: String) = receive(text)
            override fun onMessage(w: WebSocket, bytes: ByteString) = receive(bytes.utf8())
            override fun onClosing(w: WebSocket, code: Int, reason: String) { w.close(1000, null); if (!closed && code != 1000) agent.say("error", "Gemini Live closed: ${reason.ifBlank { code.toString() }}"); close() }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { if (!closed) agent.say("error", if (r != null) "Gemini Live refused the connection (${r.code})." else "Gemini Live lost the connection."); close() }
        })
    }

    private fun setup(): JSONObject {
        val c = settings.config.value
        return JSONObject().put("setup", JSONObject().put("model", "models/${c.liveModel}")
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", c.geminiVoice)))))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", agent.system()))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", JSONArray(Tools.available(agent.tools.rooted).filter { it.name != "look_at_screen" }.map { it.declaration() }))))
            .put("inputAudioTranscription", JSONObject()).put("outputAudioTranscription", JSONObject())
            .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject())))
    }

    private fun receive(text: String) {
        val j = runCatching { JSONObject(text) }.getOrNull() ?: return
        if (j.has("setupComplete")) {
            agent.status.value = ""; agent.phase.value = Phase.LISTENING
            mic = Mic { f ->
                val p = playing
                val r = dsp.process(f, p)
                if (!p) agent.level.value = r.level
                if (r.event == VoiceEvent.BARGE_IN) { muted = true; hush() }
                // While Quadro talks, only send audio once a person is clearly speaking over it.
                if (!p || muted) ws?.send(JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject().put("mimeType", "audio/pcm;rate=16000").put("data", Base64.encodeToString(f, Base64.NO_WRAP)))).toString())
            }.takeIf { it.start() }
            if (mic == null) { agent.say("error", "The microphone is busy in another app."); close() }
        }
        j.optJSONObject("serverContent")?.let { s ->
            s.optJSONObject("inputTranscription")?.optString("text")?.let { heard.append(it); agent.status.value = heard.toString().trim() }
            s.optJSONObject("outputTranscription")?.optString("text")?.let { said.append(it) }
            if (s.optBoolean("interrupted")) { hush(); muted = false; flushText() }
            s.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { p ->
                for (i in 0 until p.length()) p.getJSONObject(i).optJSONObject("inlineData")?.let { d -> if (!muted) audio.trySend(Base64.decode(d.getString("data"), Base64.DEFAULT)) }
            }
            if (s.optBoolean("turnComplete")) { muted = false; flushText() }
        }
        j.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { a ->
            for (i in 0 until a.length()) {
                val f = a.getJSONObject(i); val id = f.optString("id")
                val call = ToolCall(f.getString("name"), f.optJSONObject("args") ?: JSONObject(), id)
                calls[id] = scope.launch {
                    agent.phase.value = Phase.ACTING; agent.status.value = agent.describe(call)
                    val r = agent.tools.run(call, look = true)
                    agent.say("tool", (if (r.ok) "✓ " else "✕ ") + agent.describe(call))
                    agent.status.value = ""; if (!closed) agent.phase.value = Phase.LISTENING
                    ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", JSONArray().put(JSONObject().put("id", id).put("name", call.name).put("response", JSONObject().put(if (r.ok) "result" else "error", r.text))))).toString())
                    calls.remove(id)
                }
            }
        }
        j.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { a -> for (i in 0 until a.length()) calls.remove(a.getString(i))?.cancel() }
        if (j.has("goAway")) agent.say("note", "Gemini Live is about to end this session. Tap the orb to start a new one.")
    }

    private fun hush() { while (audio.tryReceive().isSuccess) Unit; player.flush(); lastPlay = 0 }

    @Synchronized private fun flushText() {
        if (heard.isNotBlank()) { agent.say("user", heard.toString().trim()); agent.tools.newTask() }
        if (said.isNotBlank()) agent.say("si", said.toString().trim())
        heard.clear(); said.clear(); agent.status.value = ""
    }

    fun close() {
        if (closed) return
        closed = true
        calls.values.forEach { it.cancel() }
        ws?.close(1000, null); audio.close(); player.release(); pump?.cancel()
        val m = mic; mic = null
        scope.launch(Dispatchers.IO) { m?.stop() }
        flushText()
        agent.level.value = 0f; agent.phase.value = Phase.IDLE; agent.status.value = ""
        onClosed()
    }
}
