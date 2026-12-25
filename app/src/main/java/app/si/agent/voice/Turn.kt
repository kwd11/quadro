package app.si.agent.voice

/**
 * Decides when the user has finished talking. Phone recognizers stop at the first short pause; this keeps the
 * pieces together and waits longer when the words so far sound unfinished.
 *
 * All times are milliseconds from one clock.
 */
class Turn(start: Long, private val calm: Float = 1f, private val command: (String) -> Boolean = { false }) {
    enum class Say { WAIT, DONE, NOTHING }

    private val kept = ArrayList<String>(); private var partial = ""
    private var lastWord = start; private var lastSound = start; private var floor = Float.NaN
    private val began = start

    val text get() = (kept + partial).filter { it.isNotBlank() }.joinToString(" ").trim()

    /** The recognizer's running guess at the current piece. */
    fun partial(s: String, now: Long) { if (s.isNotBlank() && s != partial) { partial = s; lastWord = now } }

    /** A finished piece. Null keeps the running guess, for recognizers that give up without a final answer. */
    fun piece(s: String?, now: Long) {
        val p = s?.takeIf { it.isNotBlank() } ?: partial
        // The final wording often arrives late, in the middle of the pause. That is not new speech.
        if (p.isNotBlank()) { if (partial.isBlank()) lastWord = now; kept += p }
        partial = ""
    }

    /** Loudness in the recognizer's own units. Only the rise above the room's level counts. */
    fun sound(db: Float, now: Long) {
        floor = if (floor.isNaN()) db else if (db < floor) db else floor + (db - floor) * .01f
        if (db > floor + 5f) lastSound = now
    }

    /** How much of the wait is left, 1 down to 0, for the line in the bubble. */
    fun left(now: Long): Float { val t = text; if (t.isEmpty()) return 1f; val quiet = now - maxOf(lastWord, minOf(lastSound, lastWord + 2_500)); return if (quiet < 350) 1f else (1f - (quiet - 350) / (patience(t) * calm - 350)).coerceIn(0f, 1f) }

    fun check(now: Long): Say {
        val t = text
        if (t.isEmpty()) return if (now - maxOf(began, minOf(lastSound, began + 12_000)) > 8_000) Say.NOTHING else Say.WAIT
        // A voice is heard before its words appear, but noise in the room must not hold the turn open for ever.
        val quiet = now - maxOf(lastWord, minOf(lastSound, lastWord + 2_500))
        return if (quiet >= patience(t) * calm || now - began > 120_000) Say.DONE else Say.WAIT
    }

    private fun patience(t: String) = when {
        // "Turn the light on" ends in a small word, but it is a whole command.
        t.substringAfterLast(' ').lowercase() in setOf("on", "off", "up", "down") && command(t) -> 1_000L
        unfinished(t) -> 3_200L; command(t) -> 1_000L; t.split(Regex("\\s+")).size <= 2 -> 2_200L; else -> 1_600L }

    companion object {
        private val open = (
            "and or but so because if when while that which who whose than then to too of in on at for with from by about into the a an my your his her their our this these some any " +
            "is are was were be been am can could would should will i'm it's i you he she we they want need like as not um uh er hmm also please maybe called named saying tell ask set make " +
            "et ou mais donc car si quand que qui dont de du des le la les l un une à a au aux en dans sur pour avec sans par chez mon ma mes ton ta tes son sa ses est sont suis je tu il elle on nous vous ils euh ben alors puis comme veux peux dis " +
            "و أو او لكن لأن لان إذا اذا في من على إلى الى عن مع أن ان إن يعني ثم هذا هذه كان هو هي أنا انا باش بصح ولا تاع نتاع").split(" ").toSet() - setOf("too", "a")

        /** True when the last word leaves the sentence hanging, as in "text Ali and". */
        fun unfinished(t: String): Boolean {
            val s = t.trim().lowercase().replace('’', '\'')
            if (s.isEmpty() || s.last() in ".!?؟") return false
            if (s.last() in ",;:،") return true
            return s.substringAfterLast(' ') in open || s.endsWith(" a")
        }
    }
}
