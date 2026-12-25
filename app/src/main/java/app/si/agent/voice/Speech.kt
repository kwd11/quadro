package app.si.agent.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import app.si.agent.Config
import app.si.agent.Provider
import app.si.agent.Voice
import app.si.agent.agent.ApiError
import app.si.agent.agent.Http
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Text to PCM, from whichever voice is chosen. */
class Speech(private val ctx: Context, private val neural: NeuralVoice, private val secret: (String) -> String) {
    private var tts: TextToSpeech? = null

    suspend fun synth(text: String, c: Config, first: Boolean = false): Pair<Int, ByteArray>? = when (c.voice) {
        Voice.OFF -> null
        Voice.NATURAL -> neural.synth(text, c.naturalVoice, first = first)
        Voice.ANDROID -> android(text, c.language)
        Voice.GEMINI -> {
            val j = Http.json("${Http.geminiBase}/models/${c.geminiTtsModel}:generateContent", JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))))
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")).put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", c.geminiVoice))))),
                "Gemini voice", "x-goog-api-key" to need("gemini", "Gemini"))
            val parts = j.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: throw ApiError("Gemini voice returned no audio.")
            val d = (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("inlineData") }.firstOrNull() ?: throw ApiError("Gemini voice returned no audio.")
            (Regex("rate=(\\d+)").find(d.optString("mimeType"))?.groupValues?.get(1)?.toInt() ?: 24000) to Base64.decode(d.getString("data"), Base64.DEFAULT)
        }
        Voice.OPENAI -> 24000 to Http.post("${Http.openaiBase}/audio/speech", JSONObject().put("model", c.openaiTtsModel).put("voice", "alloy").put("input", text).put("response_format", "pcm").toString().toRequestBody(Http.JSON), "OpenAI voice", "Authorization" to "Bearer ${need("openai", "OpenAI")}")
        Voice.ELEVEN -> 24000 to Http.post("https://api.elevenlabs.io/v1/text-to-speech/${c.elevenVoice}?output_format=pcm_24000", JSONObject().put("text", text).put("model_id", "eleven_flash_v2_5").toString().toRequestBody(Http.JSON), "ElevenLabs", "xi-api-key" to need("eleven", "ElevenLabs"))
        Voice.AZURE -> {
            val lang = c.azureVoice.split("-").take(2).joinToString("-")
            val safe = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            24000 to Http.post("https://${c.azureRegion}.tts.speech.microsoft.com/cognitiveservices/v1", "<speak version='1.0' xml:lang='$lang'><voice name='${c.azureVoice}'>$safe</voice></speak>".toRequestBody("application/ssml+xml".toMediaType()),
                "Azure voice", "Ocp-Apim-Subscription-Key" to need("azure", "Azure Speech"), "X-Microsoft-OutputFormat" to "raw-24khz-16bit-mono-pcm", "User-Agent" to "Quadro")
        }
    }

    private fun need(k: String, who: String) = secret(k).ifBlank { throw ApiError("Add your $who key in Settings, or switch the voice to Android.") }

    private suspend fun android(text: String, lang: String): Pair<Int, ByteArray>? {
        val t = tts ?: withContext(Dispatchers.Main) {
            val up = CompletableDeferred<Boolean>()
            val x = TextToSpeech(ctx) { up.complete(it == TextToSpeech.SUCCESS) }
            if (withTimeoutOrNull(6000) { up.await() } == true) x.also { tts = it } else null.also { x.shutdown() }
        } ?: throw ApiError("Android has no text-to-speech engine installed.")
        val loc = when { text.any { it in '\u0600'..'\u06FF' } -> Locale("ar"); looksFrench(text) -> Locale.FRENCH; else -> Locale.forLanguageTag(lang) }
        val use = if (t.isLanguageAvailable(loc) < 0) Locale.ENGLISH else loc
        t.setLanguage(use)
        // The engine's default is often its plainest voice, so take the best one it has for this language.
        runCatching { t.voices?.filter { it.locale.language == use.language && "notInstalled" !in it.features && (use.country.isEmpty() || it.locale.country == use.country) }?.maxByOrNull { it.quality * 2 + (if (it.isNetworkConnectionRequired) 0 else 1) }?.let { t.voice = it } }
        val f = File.createTempFile("say", ".wav", ctx.cacheDir)
        val done = CompletableDeferred<Boolean>()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id == f.name) done.complete(true) }
            @Deprecated("") override fun onError(id: String?) { if (id == f.name) done.complete(false) }
            override fun onError(id: String?, code: Int) { if (id == f.name) done.complete(false) }
        })
        return try {
            t.synthesizeToFile(text, Bundle(), f, f.name)
            if (withTimeoutOrNull(20_000) { done.await() } == true) withContext(Dispatchers.IO) { Wav.parse(f.readBytes()) } else null
        } finally { f.delete() }
    }

    /** Speech to text through the chosen AI provider. */
    suspend fun transcribe(pcm: ByteArray, c: Config): String {
        val wav = Wav.wrap(pcm, 16000)
        if (c.provider == Provider.OPENAI && secret("openai").isNotBlank()) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("model", c.openaiSttModel).addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType())).build()
            return JSONObject(String(Http.post("${Http.openaiBase}/audio/transcriptions", body, "OpenAI", "Authorization" to "Bearer ${need("openai", "OpenAI")}"))).optString("text").trim()
        }
        val j = Http.json("${Http.geminiBase}/models/${c.geminiModel}:generateContent", JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
            .put(JSONObject().put("text", "Transcribe this speech word for word in its own language. Output only the words. If there is no speech, output nothing."))
            .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP))))))), "Gemini", "x-goog-api-key" to need("gemini", "Gemini"))
        val p = j.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        return (0 until p.length()).map { p.getJSONObject(it) }.filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }.trim()
    }

    companion object {
        private val fr = Regex("\\b(le|la|les|des|une|est|vous|je|pas|pour|avec|dans|c'est|j'ai|ouvert|réglé)\\b", RegexOption.IGNORE_CASE)
        fun looksFrench(t: String) = fr.findAll(t).count() >= 2

        /** Splits a reply into speakable pieces so the first one can start playing early. */
        fun sentences(t: String): List<String> {
            val clean = t.replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("https?://\\S+"), "link").replace(Regex("[*_#`>|]+"), "").replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}]"), "").trim()
            val out = ArrayList<String>(); val cur = StringBuilder()
            for (p in clean.split(Regex("(?<=[.!?؟。\\n])\\s+"))) {
                if (cur.isNotEmpty() && cur.length + p.length > 220) { out += cur.toString(); cur.clear() }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(p.trim())
                if (out.isEmpty() && cur.length > 40) { out += cur.toString(); cur.clear() }
            }
            if (cur.isNotBlank()) out += cur.toString()
            return out.filter { s -> s.any { it.isLetterOrDigit() } }
        }
    }
}
