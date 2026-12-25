package app.si.agent.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.si.agent.Ears
import app.si.agent.Settings
import app.si.agent.Voice
import app.si.agent.agent.Agent
import app.si.agent.agent.Phase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.si_core.VoiceDsp
import uniffi.si_core.VoiceEvent
import java.io.ByteArrayOutputStream

/** Listening, talking, and letting the user interrupt. */
class VoiceEngine(private val ctx: Context, private val scope: CoroutineScope, private val settings: Settings, private val agent: Agent) {
    private val dsp by lazy { VoiceDsp(1400u) }
    private val speech = Speech(ctx, settings.neural, settings::secret)
    private var rest: Job? = null
    /** Set when listening started from the bubble: no text box, even if Wispr Flow is the usual way in. */
    private var direct = false
    /** Asked from the bubble, so what the user is looking at matters. */
    private var over = false
    private var job: Job? = null
    private var live: LiveSession? = null

    /** 1 while the user talks, sinking to 0 as a pause runs out. */
    val waiting = kotlinx.coroutines.flow.MutableStateFlow(1f)
    /** Milliseconds from having the answer to the first sound, last time. */
    val startedIn = kotlinx.coroutines.flow.MutableStateFlow(0L)
    /** Goes up when Quadro's text box should open for a dictation app to type into. */
    val openTextBox = kotlinx.coroutines.flow.MutableStateFlow(0)
    private val flow get() = settings.ears() == Ears.FLOW && !direct
    /** Flow uses its own microphone permission. */
    fun canListen() = settings.ears() == Ears.FLOW || canHear()

    fun canHear() = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val active get() = job?.isActive == true || live != null

    /** The mic button inside Quadro. It always listens itself: opening a text box that is already open would look like nothing happened. */
    fun toggle() { if (finish()) return; if (active || agent.phase.value != Phase.IDLE) agent.stop() else listen(here = true) }

    /** Loads the natural voice ahead of the answer. */
    fun warm() { if (settings.voice() == Voice.NATURAL) scope.launch { runCatching { settings.neural.warm() } } }

    fun stop() { job?.cancel(); job = null; live?.close(); live = null; agent.level.value = 0f }

    fun listen(fromBubble: Boolean = false, here: Boolean = false) {
        stop()
        direct = fromBubble || here; over = fromBubble
        agent.warm()
        warm()
        if (flow) { openTextBox.value++; return }
        if (!canHear()) { agent.say("error", "Quadro needs the microphone. Allow it in Setup."); return }
        if (settings.ears() == Ears.LIVE) {
            agent.tools.newTask()
            live = LiveSession(ctx, scope, settings, agent, dsp) { live = null }.also { it.start() }
            return
        }
        job = scope.launch { hear(ByteArray(0)) }
    }

    private suspend fun hear(preRoll: ByteArray) {
        agent.phase.value = Phase.LISTENING
        agent.status.value = ""
        others = emptyList()
        val text = try {
            if (settings.ears() == Ears.CLOUD) cloud(preRoll) else phone()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { agent.say("error", e.message ?: "Listening failed"); null }
        agent.level.value = 0f; agent.status.value = ""
        if (text.isNullOrBlank()) { agent.phase.value = Phase.IDLE; return }
        agent.submit(text, spoken = true, over = over, others = others)
    }

    private suspend fun cloud(preRoll: ByteArray): String? {
        val heard = CompletableDeferred<ByteArray?>()
        val buf = ByteArrayOutputStream().apply { write(preRoll) }
        // The last 300 ms before speech is noticed, so the first syllable isn't cut.
        val ring = ArrayDeque<ByteArray>()
        var talking = preRoll.isNotEmpty(); var frames = 0
        dsp.reset()
        val mic = Mic { f ->
            val r = dsp.process(f, false)
            agent.level.value = r.level
            frames++
            if (talking) buf.write(f) else { ring.addLast(f.copyOf()); if (ring.size > 15) ring.removeFirst() }
            when {
                r.event == VoiceEvent.SPEECH_START && !talking -> { talking = true; ring.forEach { buf.write(it) }; ring.clear() }
                r.event == VoiceEvent.SPEECH_END -> heard.complete(buf.toByteArray())
                !talking && frames > 400 -> heard.complete(null) // 8 s of nothing
                buf.size() > 16000 * 2 * 60 -> heard.complete(buf.toByteArray())
                talking && preRoll.isNotEmpty() && frames == 100 && buf.size() - preRoll.size == 100 * 640 && r.level < 0.02f -> heard.complete(buf.toByteArray())
            }
        }
        if (!mic.start()) throw IllegalStateException("The microphone is busy in another app.")
        val pcm = try { heard.await() } finally { mic.stop() } ?: return null
        agent.phase.value = Phase.THINKING
        return speech.transcribe(pcm, settings.config.value)
    }

    /** Set by a tap while listening: send what was heard so far. */
    @Volatile private var enough = false
    /** What the recognizer also thought it might have heard, for the model to weigh. */
    private var others: List<String> = emptyList()

    /** The phone's recognizer, started again each time it stops early, until [Turn] says the user is really done. */
    private suspend fun phone(): String? = withContext(Dispatchers.Main) {
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) throw IllegalStateException("This phone has no speech recognizer. Switch Listening to Cloud in Settings.")
        fun now() = android.os.SystemClock.elapsedRealtime()
        val turn = Turn(now(), settings.config.value.pauses.calm) { app.si.agent.agent.ReflexRouter.routeAll(it) != null }
        val names = withContext(Dispatchers.Default) { runCatching { agent.tools.appNames() }.getOrDefault(emptyList()) }
        val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.config.value.language)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4).putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            // Many recognizers ignore these, which is why Turn exists. Where they work there are fewer restarts.
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L).putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 6000L)
            // The names of the user's apps, so "open Eclipse" isn't heard as something else.
            .putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(listOf("Quadro") + names.take(150)))
        var sr: SpeechRecognizer? = null; var running = false; var closing = false; var retry = 0; var failed: Exception? = null; val guesses = ArrayList<List<String>>()
        lateinit var listen: () -> Unit
        fun all(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().filter { it.isNotBlank() }
        val on = object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) { retry = 0 }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(db: Float) { agent.level.value = ((db + 2) / 12).coerceIn(0f, 1f); turn.sound(db, now()) }
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(b: Bundle?) { all(b).firstOrNull()?.let { turn.partial(it, now()); agent.status.value = turn.text } }
            override fun onEvent(t: Int, b: Bundle?) {}
            override fun onResults(b: Bundle?) { val r = all(b); turn.piece(r.firstOrNull(), now()); if (r.size > 1) guesses += r; again() }
            override fun onError(e: Int) {
                turn.piece(null, now())
                when (e) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again()
                    // Busy, or its service went away: a fresh one usually works.
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT, 10, 11 -> { running = false; if (++retry <= 4 && !closing) { sr?.destroy(); sr = null; again(200L * retry) } else failed = IllegalStateException("The phone's speech recognizer failed ($e). Try Cloud listening in Settings.") }
                    else -> { running = false; failed = IllegalStateException(when (e) {
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> "The phone's speech recognizer needs a connection."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Quadro needs the microphone. Allow it in Setup."
                        12, 13 -> "The phone's recognizer doesn't have that language. Change it in Settings."
                        else -> "The phone's speech recognizer failed ($e). Try Cloud listening in Settings."
                    }) }
                }
            }
            private fun again(wait: Long = 0) { running = false; if (turn.text.isNotEmpty()) agent.status.value = turn.text; if (!closing) scope.launch(Dispatchers.Main) { kotlinx.coroutines.delay(wait); if (!closing && !running) listen() } }
        }
        listen = { running = true; val r = sr ?: SpeechRecognizer.createSpeechRecognizer(ctx).also { it.setRecognitionListener(on); sr = it }; runCatching { r.startListening(ask) }.onFailure { running = false; failed = IllegalStateException("The phone's speech recognizer could not start.") } }
        enough = false; others = emptyList()
        try {
            listen()
            while (true) {
                kotlinx.coroutines.delay(60); waiting.value = turn.left(now())
                failed?.let { if (turn.text.isEmpty()) throw it }
                val s = if (enough || failed != null) (if (turn.text.isEmpty()) Turn.Say.NOTHING else Turn.Say.DONE) else turn.check(now())
                if (s == Turn.Say.NOTHING) return@withContext null
                if (s == Turn.Say.DONE) break
            }
            // The last piece may still be a rough guess. Its final wording is worth a moment.
            closing = true
            if (running) { runCatching { sr?.stopListening() }; withTimeoutOrNull(900) { while (running) kotlinx.coroutines.delay(20) }; if (running) turn.piece(null, now()) }
            others = guesses.flatMap { it.drop(1).take(2) }.distinct().take(4)
            turn.text.ifBlank { null }
        } finally { closing = true; waiting.value = 1f; sr?.destroy() }
    }

    /** A tap while listening means "that's it". Returns false when nothing has been said yet. */
    fun finish(): Boolean { if (agent.phase.value != Phase.LISTENING || agent.status.value.isBlank() || job?.isActive != true) return false; enough = true; return true }

    fun speak(text: String, thenListen: Boolean) {
        stop()
        val c = settings.config.value.copy(voice = settings.voice())
        val parts = Speech.sentences(text); val began = android.os.SystemClock.elapsedRealtime()
        if (c.voice == Voice.OFF || parts.isEmpty()) return
        rest?.cancel(); if (c.voice == Voice.NATURAL) rest = scope.launch { kotlinx.coroutines.delay(600_000); settings.neural.unload() }
        job = scope.launch {
            var interrupted: ByteArray? = null
            try { interrupted = play(parts, began, thenListen && canHear() && !flow) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { agent.say("error", e.message ?: "Voice failed") }
            finally { agent.level.value = 0f; if (agent.phase.value == Phase.SPEAKING) agent.phase.value = Phase.IDLE }
            if (interrupted != null) hear(interrupted)
            else if (thenListen && canListen() && text.trimEnd().lastOrNull() in setOf('?', '؟')) { if (flow) openTextBox.value++ else hear(ByteArray(0)) } // Quadro asked something, so keep listening
        }
    }

    /** The detector expects about 24 kHz. */
    private fun half(b: ByteArray, o: Int, n: Int) = ByteArray(n / 4 * 2) { i -> b[o + i / 2 * 4 + i % 2] }

    /** Plays one line in the chosen voice. */
    fun sample() = speak(when (settings.config.value.language.take(2)) { "fr" -> "Bonjour, je suis Quadro. Voilà ma voix."; "ar" -> "مرحبا، أنا كوادرو. هذا هو صوتي."; else -> "Hi, I'm Quadro. This is how I sound." }, thenListen = false)

    /** Returns what the mic caught if the user talked over Quadro, else null. */
    private suspend fun play(parts: List<String>, began: Long, bargeIn: Boolean): ByteArray? = coroutineScope {
        val c = settings.config.value.copy(voice = settings.voice())
        val cut = CompletableDeferred<ByteArray>()
        val ring = ArrayDeque<ByteArray>()
        dsp.reset()
        val mic = if (bargeIn) Mic { f ->
            ring.addLast(f.copyOf()); if (ring.size > 25) ring.removeFirst()
            if (dsp.process(f, true).event == VoiceEvent.BARGE_IN) cut.complete(ByteArrayOutputStream().also { o -> ring.forEach { o.write(it) } }.toByteArray())
        }.takeIf { it.start() } else null
        var player: Player? = null
        try {
            withContext(Dispatchers.IO) {
                val stopper = launch { cut.await(); player?.release() }
                // The natural voice starts on the first few words, then takes as much as it can finish before the sound runs out.
                val bits = if (c.voice == Voice.NATURAL) Clauses(parts.joinToString(" ")) else null
                var i = 0; var until = 0L
                fun take(): String? = if (bits == null) parts.getOrNull(i++) else bits.next(if (i++ == 0) 0 else ((until - android.os.SystemClock.elapsedRealtime()) / 1000f / settings.neural.pace.coerceAtLeast(.08f) * 13f * .8f).toInt())
                fun ahead(first: Boolean) = take()?.let { t -> async { speech.synth(t, c, first) } }
                var next = ahead(true)
                while (next != null) {
                    if (cut.isCompleted) break
                    val a = next.await()
                    if (a != null) until = maxOf(until, android.os.SystemClock.elapsedRealtime()) + a.second.size * 500L / a.first
                    next = ahead(false)
                    if (a == null) continue
                    if (player == null) startedIn.value = android.os.SystemClock.elapsedRealtime() - began
                    agent.phase.value = Phase.SPEAKING
                    val p = player ?: Player(a.first) { b, o, n -> agent.level.value = dsp.playback(if (a.first > 30000) half(b, o, n) else b.copyOfRange(o, o + n)) }.also { player = it }
                    p.write(a.second)
                }
                if (!cut.isCompleted) player?.drain() else next?.cancel()
                stopper.cancel()
            }
        } finally { player?.release(); mic?.stop() }
        if (cut.isCompleted) cut.await() else null
    }
}

/** Hands out text a clause at a time, always ending where a voice would naturally breathe. */
class Clauses(text: String) {
    private val left = ArrayDeque(split(text))

    /** The next clause, and more after it while the whole stays within [chars]. */
    fun next(chars: Int): String? {
        val b = StringBuilder(left.removeFirstOrNull() ?: return null)
        while (left.isNotEmpty() && b.length + left.first().length < minOf(chars, 220)) b.append(' ').append(left.removeFirst())
        // Mid-sentence, a comma keeps the voice from falling as if it were done.
        if (left.isNotEmpty() && b.last().isLetterOrDigit()) b.append(',')
        return b.toString()
    }

    companion object {
        private const val SHORT = 14
        fun split(t: String): List<String> {
            val out = ArrayList<String>()
            // Joining words only divide a long stretch; splitting "rock and roll" would sound wrong.
            for (p in t.trim().split(Regex("(?<=[,;:،؛.!?؟。…])\\s+")).flatMap { s -> if (s.length <= 60) listOf(s) else s.split(Regex("\\s+(?=(?:and|but|because|mais|parce que|لكن|لأن)\\s)")) }) {
                if (p.isBlank()) continue
                if (out.isNotEmpty() && out.last().length < SHORT) out[out.lastIndex] = out.last() + " " + p else out += p
            }
            if (out.size > 1 && out.last().length < SHORT) { val l = out.removeAt(out.lastIndex); out[out.lastIndex] = out.last() + " " + l }
            return out
        }
    }
}
