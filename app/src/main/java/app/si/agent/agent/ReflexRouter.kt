package app.si.agent.agent

import org.json.JSONObject

/**
 * Turns everyday commands into a tool call on the phone, with no network round trip.
 * Returns null when unsure, and the model takes over. English, French and Arabic.
 */
object ReflexRouter {
    private class Rule(pattern: String, val build: (MatchResult) -> ToolCall?) {
        val re = Regex("^(?:$pattern)$", setOf(RegexOption.IGNORE_CASE))
    }

    private fun call(name: String, vararg a: Pair<String, Any>) = ToolCall(name, JSONObject().also { o -> a.forEach { (k, v) -> o.put(k, v) } })
    private fun MatchResult.g(i: Int) = groupValues.getOrNull(i)?.trim().orEmpty()

    private const val TORCH = "(?:the |la |le )?(?:flash ?light|torch|flash|lampe(?: torche)?|torche)|(?:ال)?(?:كشاف|فلاش)"
    private val rules = listOf(
        Rule("undo(?: that| it)?|annule(?: ça)?|تراجع") { call("undo") },
        Rule("(?:turn |switch )?(?:$TORCH) (on|off)|(?:turn|switch) (on|off) (?:$TORCH)") { call("flashlight", "on" to ((it.g(1) + it.g(2)).lowercase() == "on")) },
        Rule("(allume|active|éteins|eteins|désactive|شغل|اطفئ|أطفئ|طفي) (?:$TORCH)") { call("flashlight", "on" to (it.g(1).lowercase() in setOf("allume", "active", "شغل"))) },
        Rule("(?:set |mets |put )?(?:the |le )?(?:volume|الصوت|son) (?:to |at |à |a |على |الى )?(\\d{1,3}) ?(?:%|percent|pour ?cent)?") { call("set_volume", "percent" to it.g(1).toInt().coerceIn(0, 100)) },
        Rule("mute(?: the phone| the volume)?|coupe le son|اكتم الصوت") { call("set_volume", "percent" to 0) },
        Rule("(?:set |mets )?(?:the |la )?(?:brightness|luminosité|luminosite|السطوع) (?:to |at |à |a |على |الى )?(\\d{1,3}) ?(?:%|percent|pour ?cent)?") { call("set_brightness", "percent" to it.g(1).toInt().coerceIn(0, 100)) },
        Rule("(?:set |start )?(?:a |an )?(?:timer|minuteur|مؤقت)(?: for| of| de| pour)? (\\d{1,4}) ?(seconds?|secs?|secondes?|ثانية|ثواني|minutes?|mins?|دقيقة|دقائق|hours?|heures?|ساعة|ساعات)") { timer(it.g(1), it.g(2)) },
        Rule("(?:set |start )?(?:a |an )?(\\d{1,4})[ -]?(seconds?|secs?|minutes?|mins?|hours?) timer") { timer(it.g(1), it.g(2)) },
        Rule("(?:set |mets )?(?:an |une )?(?:alarm|alarme|réveil|منبه)(?: for| at| à| pour)? (\\d{1,2})(?:[:h](\\d{2})|h)? ?(am|pm|a\\.m\\.|p\\.m\\.)?") { alarm(it) },
        Rule("(?:wake me(?: up)?|réveille[- ]moi) (?:at|à) (\\d{1,2})(?:[:h](\\d{2})|h)? ?(am|pm|a\\.m\\.|p\\.m\\.)?") { alarm(it) },
        Rule("(?:pause|play|resume|pause (?:the )?music|play (?:the )?music|resume (?:the )?music|mets en pause)") { call("media_control", "action" to "play_pause") },
        Rule("(?:next|skip)(?: song| track| this)?|(?:chanson )?suivante?") { call("media_control", "action" to "next") },
        Rule("previous(?: song| track)?|(?:chanson )?précédente?") { call("media_control", "action" to "previous") },
        Rule("(?:play|search|find|cherche|mets|شغل) (.+) (?:on|sur|في) (?:youtube|يوتيوب)") { call("play_youtube", "query" to it.g(1)) },
        Rule("youtube (.+)") { call("play_youtube", "query" to it.g(1)) },
        Rule("(?:find|search(?: for)?|cherche|trouve) (?:the |my |a |le |la |mon )?(?:files?|documents?|fichiers?) (?:called |named |nommé |appelé )?(.+)") { call("search_files", "query" to it.g(1)) },
        Rule("(?:battery|battery level|how much battery(?: do i have| is left)?|batterie|niveau de batterie|البطارية)") { call("device_status") },
        Rule("(?:go )?home|accueil") { call("press_key", "key" to "home") },
        Rule("go back|retour") { call("press_key", "key" to "back") },
        Rule("(?:turn|switch) (on|off) (?:the |my )?(wi-?fi|bluetooth|mobile data|data|airplane mode|aeroplane mode|location|gps|nfc|dark mode|battery saver)") { toggle(it.g(2), it.g(1).lowercase() == "on") },
        Rule("(?:turn|switch) (?:the |my )?(wi-?fi|bluetooth|mobile data|data|airplane mode|location|gps|nfc|dark mode|battery saver) (on|off)") { toggle(it.g(1), it.g(2).lowercase() == "on") },
        Rule("(active|désactive|coupe) (?:le |la |les )?(wi-?fi|bluetooth|données|localisation|mode avion|nfc)") { toggle(it.g(2), it.g(1).lowercase() == "active") },
        Rule("(?:open|launch|start|ouvre|lance|افتح) (?:the |my |l'application |l'appli |تطبيق )?([\\p{L}\\p{N}+.&' -]{2,30}?)(?: app)?") { m ->
            // "open WhatsApp and message Ali" is a task, not an app launch.
            m.g(1).takeIf { n -> n.split(" ").size <= 3 && !Regex("(?:^| )(and|then|et|puis|و|to|in|on|a|the)(?: |$)", RegexOption.IGNORE_CASE).containsMatchIn(n) && !ArabicCommands.carriesOn(n) }?.let { call("open_app", "name" to it) }
        },
    )

    private fun timer(n: String, unit: String): ToolCall {
        val u = unit.lowercase()
        val k = when { u.startsWith("s") || u.startsWith("ث") -> 1; u.startsWith("h") || u.startsWith("سا") -> 3600; else -> 60 }
        return call("set_timer", "seconds" to n.toInt() * k)
    }

    private fun alarm(m: MatchResult): ToolCall? {
        var h = m.g(1).toInt()
        val min = m.g(2).ifEmpty { "0" }.toInt()
        val half = m.g(3).lowercase()
        if (half.isNotEmpty() && h !in 1..12) return null
        if (half.startsWith("p") && h < 12) h += 12
        if (half.startsWith("a") && h == 12) h = 0
        return if (h in 0..23 && min in 0..59) call("set_alarm", "hour" to h, "minute" to min) else null
    }

    private fun toggle(what: String, on: Boolean): ToolCall? {
        val w = what.lowercase().replace("-", "")
        val key = when {
            w == "wifi" -> "wifi"; w == "bluetooth" -> "bluetooth"; "airplane" in w || "aeroplane" in w || "avion" in w -> "airplane"
            "data" in w || "données" in w -> "mobile_data"; w == "gps" || "loca" in w -> "location"; w == "nfc" -> "nfc"
            "dark" in w -> "dark_mode"; "saver" in w -> "battery_saver"; else -> return null
        }
        return call("system_toggle", "what" to key, "on" to on)
    }

    private val joiner = Regex("\\s*(?:[,،;؛\\n]+\\s*(?:and then|then|and|puis|et|ثم)?|\\s(?:and then|then|and|puis|et|ثم))\\s+|\\s*\\n\\s*", RegexOption.IGNORE_CASE)

    /** "wifi off and volume to 20" as separate calls, only if every part is understood. */
    fun routeAll(input: String): List<ToolCall>? {
        route(input)?.let { return listOf(it) }
        val parts = input.trim().split(joiner).flatMap { it.split(ArabicCommands.joined) }.filter { it.isNotBlank() }
        if (parts.size !in 2..8) return null
        return parts.map { route(it) ?: return null }
    }

    fun route(input: String): ToolCall? {
        val t = ArabicCommands.clean(input).trim().replace('’', '\'').trimEnd('.', '!', '?', '؟', ' ')
            .replace(Regex("^(?:(?:hey |ok )?(?:si|quadro|kwadro|cuadro|quattro|كوادرو)[, ]+|please |can you |could you |s'il te pla[iî]t |من فضلك )+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("(?: please| s'il te pla[iî]t| من فضلك)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
        if (t.any { it in '\u0600'..'\u06FF' }) ArabicCommands.route(t)?.let { return it }
        for (r in rules) r.re.matchEntire(t)?.let { m -> r.build(m)?.let { return it } }
        return null
    }
}
