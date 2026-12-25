package app.si.agent.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.si.agent.agent.ApiError
import app.si.agent.agent.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Random

/**
 * Supertonic 3 by Supertone, running on the phone's processor through ONNX Runtime. No key, no network once downloaded.
 * The steps follow the MIT-licensed reference code; the model itself is under the Open RAIL-M license.
 */
class NeuralVoice(private val dir: File) {
    class State(val ready: Boolean, val busy: Boolean = false, val note: String = "")
    private class Part(val path: String, val bytes: Long, val sha: String?)

    val state = MutableStateFlow(State(files.all { File(dir, name(it)).length() > 0 || fast(it).length() > 0 } && File(dir, "ok").exists()))
    private val lock = Mutex()
    private var env: OrtEnvironment? = null
    private var dp: OrtSession? = null; private var enc: OrtSession? = null; private var est: OrtSession? = null; private var voc: OrtSession? = null
    private var index = LongArray(0)
    private val styles = HashMap<String, Pair<OnnxTensor, OnnxTensor>>()
    private val rng = Random()
    /** Fewer refining steps when this phone can't keep ahead of playback. */
    var steps = 5; private set
    /** Seconds of work per second of speech, last time. */
    var pace = 0f; private set

    /** The same model with its start-up work already done. It replaces the download, so it takes no extra space. */
    private fun fast(p: Part) = File(dir, name(p).removeSuffix(".onnx") + ".fast.onnx")
    private val tuned get() = File(dir, "threads")
    /** Spoken before, so it can play at once: "Done.", "Torch on" and the like. */
    private val said = object : LinkedHashMap<String, Pair<Int, ByteArray>>(16, .75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Pair<Int, ByteArray>>) = size > 24 }

    private fun name(p: Part) = p.path.substringAfterLast('/')

    suspend fun download() = withContext(Dispatchers.IO) {
        if (state.value.busy) return@withContext
        try {
            dir.mkdirs(); val total = files.sumOf { it.bytes }; var before = 0L
            if (dir.usableSpace < total + 400_000_000) throw ApiError("The natural voice needs about 600 MB free.")
            for (p in files) {
                val to = File(dir, name(p))
                if (to.length() != p.bytes && fast(p).length() == 0L) fetch(p, to) { state.value = State(false, true, "${(before + it) * 100 / total}% of ${total / 1_000_000} MB") }
                before += p.bytes
            }
            File(dir, "ok").writeText("1"); state.value = State(true)
        } catch (e: CancellationException) { state.value = State(false); throw e }
        catch (e: Exception) { state.value = State(false, note = (e as? ApiError)?.message ?: "The download stopped. Tap to continue where it left off.") }
    }

    private suspend fun fetch(p: Part, to: File, progress: (Long) -> Unit) {
        val part = File(dir, name(p) + ".part")
        val have = part.length().takeIf { it < p.bytes } ?: 0L.also { part.delete() }
        Http.client.newCall(Request.Builder().url("$BASE/${p.path}").also { if (have > 0) it.header("Range", "bytes=$have-") }.build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiError("The voice server answered ${r.code}. Try again later.")
            val append = r.code == 206; var n = if (append) have else 0L; var shown = 0L
            java.io.FileOutputStream(part, append).use { o -> r.body!!.byteStream().use { i ->
                val b = ByteArray(1 shl 16)
                while (true) { currentCoroutineContext().ensureActive(); val k = i.read(b); if (k < 0) break; o.write(b, 0, k); n += k; if (n - shown > 1_000_000) { shown = n; progress(n) } }
            } }
        }
        if (part.length() != p.bytes) throw java.io.IOException("short file")
        if (p.sha != null) {
            val md = MessageDigest.getInstance("SHA-256"); part.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val k = i.read(b); if (k < 0) break; md.update(b, 0, k) } }
            if (md.digest().joinToString("") { "%02x".format(it) } != p.sha) { part.delete(); throw ApiError("The voice download was damaged. Tap to try again.") }
        }
        if (!part.renameTo(to)) throw java.io.IOException("rename")
    }

    /** Loading takes a moment, so it starts while the user is still talking. The first run is always the slow one, so that happens here too. */
    suspend fun warm(voice: String = "F1") { withContext(Dispatchers.Default) { if (state.value.ready && est == null) { lock.withLock { load() }; render("Hi there.", voice, 1.05f, 1) } } }

    /** Once per phone: which number of threads is really fastest. Slow cores can hold the fast ones back. */
    suspend fun tune() = withContext(Dispatchers.Default) {
        if (!state.value.ready || tuned.exists() || est != null) return@withContext
        try {
            state.value = State(true, note = "Tuning the voice to this phone, about a minute.")
            var best = 2; var time = Long.MAX_VALUE
            for (n in listOf(2, 3, 4).filter { it <= Runtime.getRuntime().availableProcessors() }) {
                currentCoroutineContext().ensureActive(); tuned.writeText("$n"); unload(); render(TEST, "F1", 1.05f, 1)
                val t = (0..2).minOf { val a = System.nanoTime(); render(TEST, "F1", 1.05f, 2); System.nanoTime() - a }
                if (t < time * .95) { time = t; best = n }
            }
            tuned.writeText("$best")
        } catch (e: Throwable) { tuned.delete(); throw e } finally { if (state.value.ready) state.value = State(true); withContext(kotlinx.coroutines.NonCancellable) { unload() } }
    }

    private fun load(): OrtEnvironment {
        env?.let { if (est != null) return it }
        val e = OrtEnvironment.getEnvironment()
        val threads = tuned.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull() ?: 2
        fun options(n: Int = threads) = OrtSession.SessionOptions().apply { setIntraOpNumThreads(n) }
        fun open(p: Part): OrtSession {
            val f = fast(p); val raw = File(dir, name(p))
            if (f.length() > 0) return runCatching { e.createSession(f.path, options()) }.getOrElse { x ->
                // Unreadable, so the original is needed again.
                f.delete(); if (raw.length() == 0L) { File(dir, "ok").delete(); state.value = State(false, note = "The voice files need downloading again.") }; throw x
            }
            // First time only: save what ONNX Runtime works out while loading, then let go of the original.
            val tmp = File(dir, f.name + ".tmp").also { it.delete() }
            if (dir.usableSpace > raw.length() + 100_000_000) runCatching {
                e.createSession(raw.path, options().apply { setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT); setOptimizedModelFilePath(tmp.path) }).close()
                val s = e.createSession(tmp.path, options()); if (tmp.renameTo(f)) { raw.delete(); return s } else s.close()
            }
            tmp.delete(); return e.createSession(raw.path, options())
        }
        val onnx = files.filter { it.path.endsWith(".onnx") }
        // The four parts load side by side.
        val got = java.util.concurrent.Executors.newFixedThreadPool(4).let { pool -> try { onnx.map { p -> pool.submit(java.util.concurrent.Callable { open(p) }) }.map { it.get() } } finally { pool.shutdown() } }
        dp = got[0]; enc = got[1]; est = got[2]; voc = got[3]
        index = JSONArray(File(dir, "unicode_indexer.json").readText()).let { a -> LongArray(a.length()) { a.getLong(it) } }
        env = e
        return e
    }

    /** Frees about 400 MB. */
    suspend fun unload() = lock.withLock {
        styles.values.forEach { it.first.close(); it.second.close() }; styles.clear()
        listOf(dp, enc, est, voc).forEach { it?.close() }; dp = null; enc = null; est = null; voc = null; env = null
    }

    private fun style(e: OrtEnvironment, v: String) = styles.getOrPut(v) {
        val j = JSONObject(File(dir, "$v.json").readText())
        fun t(k: String): OnnxTensor {
            val o = j.getJSONObject(k); val d = o.getJSONArray("dims"); val shape = LongArray(d.length()) { d.getLong(it) }
            val f = FloatBuffer.allocate(shape.fold(1L) { a, b -> a * b }.toInt())
            fun walk(a: JSONArray) { for (i in 0 until a.length()) when (val x = a.get(i)) { is JSONArray -> walk(x); else -> f.put((x as Number).toFloat()) } }
            walk(o.getJSONArray("data")); f.rewind()
            return OnnxTensor.createTensor(e, f, shape)
        }
        t("style_ttl") to t("style_dp")
    }

    /** 44.1 kHz mono 16-bit PCM. */
    suspend fun synth(text: String, voice: String, speed: Float = 1.05f, first: Boolean = false): Pair<Int, ByteArray> {
        val key = "$voice|$speed|$text"
        synchronized(said) { said[key] }?.let { return it }
        // The opening words use one step fewer, since that is the part being waited for.
        return render(text, voice, speed, if (first) 4 else steps).also { if (text.length <= 40) synchronized(said) { said[key] = it } }
    }

    private suspend fun render(text: String, voice: String, speed: Float, steps: Int): Pair<Int, ByteArray> = withContext(Dispatchers.Default) {
        lock.withLock {
            val e = load()
            val began = System.nanoTime()
            val (ttl, sdp) = style(e, voice)
            val ids = prepare(text, language(text)).codePoints().toArray().filter { it < index.size }.map { index[it] }.toLongArray()
            val n = ids.size.toLong()
            OnnxTensor.createTensor(e, LongBuffer.wrap(ids), longArrayOf(1, n)).use { tid ->
                OnnxTensor.createTensor(e, FloatBuffer.wrap(FloatArray(ids.size) { 1f }), longArrayOf(1, 1, n)).use { tm ->
                    val secs = dp!!.run(mapOf("text_ids" to tid, "style_dp" to sdp, "text_mask" to tm)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.get(0) } / speed
                    enc!!.run(mapOf("text_ids" to tid, "style_ttl" to ttl, "text_mask" to tm)).use { er ->
                        val emb = er.get(0) as OnnxTensor
                        val len = ((secs * RATE).toLong() + CHUNK - 1) / CHUNK
                        var x = FloatArray((DIM * len).toInt()) { rng.nextGaussian().toFloat() }
                        val shape = longArrayOf(1, DIM, len)
                        OnnxTensor.createTensor(e, FloatBuffer.wrap(FloatArray(len.toInt()) { 1f }), longArrayOf(1, 1, len)).use { lm ->
                            OnnxTensor.createTensor(e, floatArrayOf(steps.toFloat())).use { total ->
                                for (k in 0 until steps) {
                                    currentCoroutineContext().ensureActive()
                                    OnnxTensor.createTensor(e, FloatBuffer.wrap(x), shape).use { nl -> OnnxTensor.createTensor(e, floatArrayOf(k.toFloat())).use { cur ->
                                        x = est!!.run(mapOf("noisy_latent" to nl, "text_emb" to emb, "style_ttl" to ttl, "latent_mask" to lm, "text_mask" to tm, "current_step" to cur, "total_step" to total)).use { r -> val b = (r.get(0) as OnnxTensor).floatBuffer; FloatArray(b.remaining()).also { b.get(it) } }
                                    } }
                                }
                            }
                        }
                        val wav = OnnxTensor.createTensor(e, FloatBuffer.wrap(x), shape).use { l -> voc!!.run(mapOf("latent" to l)).use { r -> val b = (r.get(0) as OnnxTensor).floatBuffer; FloatArray(b.remaining()).also { b.get(it) } } }
                        val m = minOf(wav.size, (secs * RATE).toInt())
                        val pcm = ByteArray(m * 2 + PAUSE * 2)
                        for (i in 0 until m) { val s = (wav[i].coerceIn(-1f, 1f) * 32767).toInt(); pcm[i * 2] = s.toByte(); pcm[i * 2 + 1] = (s shr 8).toByte() }
                        if (steps >= 4) pace = (System.nanoTime() - began) / 1e9f / secs
                        // Below four steps the voice turns muddy, so it never goes lower.
                        if (pace > 0.95f && secs > 1.5f && steps > 4) this@NeuralVoice.steps = 4
                        RATE to pcm
                    }
                }
            }
        }
    }

    companion object {
        private const val TEST = "Your battery is at sixty four percent, and nothing unusual is running."
        private const val RATE = 44100; private const val CHUNK = 512L * 6; private const val DIM = 24L * 6; private const val PAUSE = 5000
        val VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
        private const val BASE = "https://huggingface.co/Supertone/supertonic-3/resolve/3cadd1ee6394adea1bd021217a0e650ede09a323"
        private val files = listOf(
            Part("onnx/duration_predictor.onnx", 3700147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
            Part("onnx/text_encoder.onnx", 36416150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
            Part("onnx/vector_estimator.onnx", 256534781, "883ac868ea0275ef0e991524dc64f16b3c0376efd7c320af6b53f5b780d7c61c"),
            Part("onnx/vocoder.onnx", 101424195, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
            Part("onnx/unicode_indexer.json", 277676, "9bf7346e43883a81f8645c81224f786d43c5b57f3641f6e7671a7d6c493cb24f"),
        ) + listOf(292046L, 292423, 290794, 291808, 291479, 291748, 292055, 290198, 291522, 291469).mapIndexed { i, b -> Part("voice_styles/${VOICES[i]}.json", b, null) }

        fun language(t: String) = when { t.any { it in '\u0600'..'\u06FF' } -> "ar"; Speech.looksFrench(t) -> "fr"; else -> "en" }

        fun prepare(text: String, lang: String): String {
            var t = Normalizer.normalize(text, Normalizer.Form.NFKD)
            mapOf("–" to "-", "‑" to "-", "—" to "-", "_" to " ", "“" to "\"", "”" to "\"", "‘" to "'", "’" to "'", "´" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ", "/" to " ", "#" to " ", "@" to " at ").forEach { (a, b) -> t = t.replace(a, b) }
            t = t.replace(Regex("\\s+"), " ").replace(Regex(" ([,.!?;:])"), "$1").trim()
            if (t.isEmpty() || t.last() !in ".!?;:,'\")]}…؟،") t += "."
            return "<$lang>$t</$lang>"
        }
    }
}
