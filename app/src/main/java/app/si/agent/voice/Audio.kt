package app.si.agent.voice

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** 16 kHz mono mic, delivered in 20 ms frames on its own thread. The frame buffer is reused. */
class Mic(private val onFrame: (ByteArray) -> Unit) {
    @Volatile private var on = false
    private var t: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val size = maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400)
        val r = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull() ?: return false
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        val fx = listOfNotNull(
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.apply { enabled = true } else null,
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.apply { enabled = true } else null,
        )
        on = true
        r.startRecording()
        t = thread(name = "si-mic", priority = Thread.MAX_PRIORITY) {
            val f = ByteArray(640); var n = 0
            while (on) {
                val k = r.read(f, n, f.size - n)
                if (k < 0) break
                n += k
                if (n == f.size) { n = 0; onFrame(f) }
            }
            runCatching { r.stop() }; fx.forEach { it.release() }; r.release()
        }
        return true
    }

    fun stop() { on = false; if (Thread.currentThread() !== t) t?.join(400); t = null }
}

/** Plays 16-bit mono PCM as it arrives. */
class Player(rate: Int, private val onPlay: (ByteArray, Int, Int) -> Unit) {
    private val chunk = rate / 25 * 2 // 40 ms
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), chunk * 3)).build().apply { play() }
    @Volatile var stopped = false; private set
    private var written = 0L

    /** Blocks until the audio is queued. */
    fun write(pcm: ByteArray) {
        var o = 0
        while (o < pcm.size && !stopped) {
            val n = minOf(chunk, pcm.size - o)
            onPlay(pcm, o, n)
            val w = runCatching { track.write(pcm, o, n) }.getOrDefault(-1)
            if (w <= 0) break
            o += w; written += w / 2
        }
    }

    fun drain() { var idle = 0; var last = -1; while (!stopped && idle < 6) { val h = runCatching { track.playbackHeadPosition }.getOrDefault(last); if (h >= written) break; if (h == last) idle++ else idle = 0; last = h; Thread.sleep(40) } }
    fun flush() = runCatching { track.pause(); track.flush(); track.play(); written = 0 }
    fun release() { stopped = true; runCatching { track.pause(); track.flush() }; runCatching { track.release() } }
}

object Wav {
    fun wrap(pcm: ByteArray, rate: Int): ByteArray = ByteBuffer.allocate(44 + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16); put("data".toByteArray()); putInt(pcm.size); put(pcm)
    }.array()

    /** Returns sample rate and mono 16-bit samples. */
    fun parse(b: ByteArray): Pair<Int, ByteArray>? {
        if (b.size < 44 || String(b, 0, 4) != "RIFF") return null
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        var p = 12; var rate = 0; var ch = 1; var bits = 16
        while (p + 8 <= b.size) {
            val id = String(b, p, 4); val n = bb.getInt(p + 4)
            if (id == "fmt ") { ch = bb.getShort(p + 10).toInt(); rate = bb.getInt(p + 12); bits = bb.getShort(p + 22).toInt() }
            if (id == "data") {
                if (rate == 0 || bits != 16) return null
                val end = if (n <= 0 || p + 8L + n > b.size) b.size else p + 8 + n
                val d = b.copyOfRange(p + 8, end)
                return rate to if (ch == 1) d else ByteArray(d.size / ch / 2 * 2).also { o -> for (i in 0 until o.size / 2) { o[i * 2] = d[i * 2 * ch]; o[i * 2 + 1] = d[i * 2 * ch + 1] } }
            }
            if (n < 0) return null
            p += 8 + n + (n and 1)
        }
        return null
    }
}
