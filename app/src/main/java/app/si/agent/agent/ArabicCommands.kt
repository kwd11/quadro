package app.si.agent.agent

/**
 * Everyday Arabic and Algerian Darja, for commands that run on the phone without an AI.
 * Every rule must match the whole sentence, so a longer request still goes to the model.
 */
internal object ArabicCommands {
    /** Arabic digits become 0-9, and vowel marks, stretching and invisible direction marks go. Letters are kept. */
    fun clean(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            in '\u0660'..'\u0669' -> append('0' + (c - '\u0660'))
            in '\u06F0'..'\u06F9' -> append('0' + (c - '\u06F0'))
            in '\u064B'..'\u0652', '\u0670', '\u0640', '\u200E', '\u200F', '\u061C' -> {}
            '\u066A' -> append('%')
            else -> append(c)
        }
    }

    /** One spelling for letters that people and recognizers write in several ways. For matching only, never for names. */
    fun fold(s: String): String = clean(s).lowercase().replace(Regex("[أإآٱ]"), "ا").replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي').replace('ڤ', 'ف').replace('گ', 'ق')

    // Everything below is written in folded spelling.
    private const val ON = "شغل|شغلي|شغللي|اشعل|شعل|شعلي|شعللي|فعل"
    private const val OFF = "اطفي|طفي|طفيلي|اغلق|عطل|اوقف|وقف|قطع"
    private const val SET = "ضع|اضبط|دير|ديرلي|دير لي|حط|حطلي|حط لي|خلي|اعمل|اعملي"
    private const val TORCH = "(?:ال|لا)?(?:كشاف|فلاش|تورش|طورش|torche?|flash)"
    private const val PERCENT = " ?(?:%|بالميه|بالمييه|بالمايه|في الميه|في المييه|في المايه)?"

    private val switches = listOf(
        "wifi" to "(?:ال)?(?:وي ?في|واي ?فاي|وايفي|wi-?fi)",
        "bluetooth" to "(?:ال)?(?:بلوتوث|بلوتوت|bluetooth)",
        "airplane" to "(?:وضع|نمط|مود) (?:ال)?(?:طيران|طياره|افيون)",
        "mobile_data" to "(?:ال)?(?:بيانات|داتا)(?: (?:ال)?(?:هاتف|جوال|موبايل|خلويه))?",
        "location" to "(?:خدمه )?تحديد الموقع|(?:ال)?(?:جي بي اس|gps)",
        "nfc" to "nfc",
        "dark_mode" to "(?:ال)?(?:وضع|مود) (?:ال)?(?:داكن|مظلم|ليلي|دارك)",
        "battery_saver" to "(?:وضع )?توفير (?:ال)?(?:بطاريه|طاقه)",
    )

    private val hours = mapOf("واحده" to 1, "اثنين" to 2, "ثنين" to 2, "زوج" to 2, "ثانيه" to 2, "ثلاثه" to 3, "ثالثه" to 3, "تلاته" to 3, "اربعه" to 4, "ربعه" to 4, "رابعه" to 4, "خمسه" to 5, "خامسه" to 5,
        "سته" to 6, "سادسه" to 6, "سبعه" to 7, "سابعه" to 7, "ثمانيه" to 8, "ثمنيه" to 8, "ثامنه" to 8, "تسعه" to 9, "تاسعه" to 9, "عشره" to 10, "عاشره" to 10, "حداش" to 11, "حاديه عشره" to 11, "طناش" to 12, "ثانيه عشره" to 12)
    private val counts = mapOf("ثلاث" to 3, "ثلاثه" to 3, "تلت" to 3, "اربع" to 4, "اربعه" to 4, "ربع" to 4, "خمس" to 5, "خمسه" to 5, "ست" to 6, "سته" to 6, "سبع" to 7, "سبعه" to 7, "ثمان" to 8, "ثماني" to 8, "ثمن" to 8, "تسع" to 9, "تسعه" to 9,
        "عشر" to 10, "عشره" to 10, "خمسطاش" to 15, "ربع ساعه" to 0, "عشرين" to 20, "ثلاثين" to 30, "اربعين" to 40, "خمسين" to 50).filterValues { it > 0 }
    private fun any(words: Collection<String>) = words.sortedByDescending { it.length }.joinToString("|")

    private val timer = Regex("(?:(?:$SET|$ON) )?(?:ال)?(?:موقت|تايمر|مينوتور) (?:(?:لمده|مده|تاع|نتاع|بعد|علي|ل) ?)?(.+)")
    private val alarm = Regex("(?:(?:$SET) )?(?:ال)?(?:منبه|ريفاي|رفاي) (?:(?:علي|ل|في|مع) ?)?(.+)|(?:نوضني|نوظني|فيقني|صحيني|ايقظني) (?:(?:علي|ل|في|مع) ?)?(.+)")
    private val amount = Regex("(\\d{1,4}|${any(counts.keys)}) ?(ثانيه|ثواني|دقيقه|دقايق|دقيقات|ساعه|ساعات|سوايع)")
    private val clock = Regex("(?:ال)?(?:ساعه )?(?:(\\d{1,2})(?:[:.](\\d{2}))?|(?:ال)?(${any(hours.keys)}))(?: و ?(نصف|نص|ربع))?(?: (?:(?:تاع|نتاع|في) )?(?:ال)?(صباحا|صباح|مساء|عشيه|ليلا|ليل))?")

    private fun volume(s: String) = Regex("(?:(?:$SET) )?(?:ال)?(?:صوت|فوليوم) (?:(?:علي|الي|في|ل) ?)?(\\d{1,3})$PERCENT").matchEntire(s)?.let { it.groupValues[1].toInt().coerceIn(0, 100) }
    private fun brightness(s: String) = Regex("(?:(?:$SET) )?(?:ال)?(?:سطوع|اضاءه|لوميير)(?: الشاشه)? (?:(?:علي|الي|في|ل) ?)?(\\d{1,3})$PERCENT").matchEntire(s)?.let { it.groupValues[1].toInt().coerceIn(0, 100) }

    fun seconds(said: String): Int? = when (val s = fold(said).trim()) {
        "دقيقه" -> 60; "دقيقتين", "زوج دقايق" -> 120; "ساعه" -> 3600; "ساعتين", "زوج سوايع" -> 7200
        "نصف ساعه", "نص ساعه" -> 1800; "ربع ساعه" -> 900; "ساعه ونصف", "ساعه ونص", "ساعه و نصف", "ساعه و نص" -> 5400
        else -> amount.matchEntire(s)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: counts[m.groupValues[1]] ?: return null
            n * when { m.groupValues[2].startsWith("ث") -> 1; m.groupValues[2].startsWith("د") -> 60; else -> 3600 }
        }
    }?.takeIf { it > 0 }

    /** Hour and minute, or null when the time is unclear, so the model can ask. */
    fun time(said: String): Pair<Int, Int>? {
        val m = clock.matchEntire(fold(said).trim()) ?: return null
        val (digits, mins, word, part, day) = m.destructured
        var h = digits.toIntOrNull() ?: hours[word] ?: return null
        if (mins.isNotEmpty() && part.isNotEmpty()) return null
        val min = when { mins.isNotEmpty() -> mins.toInt(); part.startsWith("نص") -> 30; part == "ربع" -> 15; else -> 0 }
        if (day.isNotEmpty() && h !in 1..12) return null
        when {
            day.startsWith("صباح") -> if (h == 12) return null
            day == "مساء" || day == "عشيه" -> if (h == 12) return null else h += 12
            // "3 at night" is 3 am and "10 at night" is 10 pm. Around 6 it could be either.
            day.startsWith("ليل") -> when (h) { 12 -> h = 0; in 7..11 -> h += 12; 6 -> return null }
        }
        return if (h in 0..23 && min in 0..59) h to min else null
    }

    private val fixed: List<Pair<Regex, ToolCall>> = listOf(
        "(?:$ON) $TORCH" to call("flashlight", "on" to true),
        "(?:$OFF) $TORCH" to call("flashlight", "on" to false),
        "(?:اكتم|سكت|قطع|طفي|اطفي|اغلق|نحي) الصوت" to call("set_volume", "percent" to 0),
        "(?:اوقف|وقف|شغل|كمل) (?:الموسيقي|الاغنيه|الغنيه|الميوزيك)" to call("media_control", "action" to "play_pause"),
        "(?:(?:الاغنيه|الغنيه) )?(?:التاليه?|اللي بعدها|اللي موراها)" to call("media_control", "action" to "next"),
        "(?:(?:الاغنيه|الغنيه) )?(?:السابقه?|اللي قبلها)" to call("media_control", "action" to "previous"),
        "(?:كم|شحال|شحال راهي|كم نسبه|نسبه|مستوي|شحال بقي في|شحال بقات) (?:البطاريه|الباتري|لاباتري)|الباتري|لاباتري|البطاريه" to call("device_status"),
        "(?:(?:ارجع|روح|اذهب|ولي) (?:الي |ل)?)?(?:ال|ل)?شاشه الرييسيه" to call("press_key", "key" to "home"),
        "ارجع(?: (?:للخلف|للوراء|لورا|للور|الي الخلف))?|رجوع" to call("press_key", "key" to "back"),
    ).map { (p, c) -> Regex(p) to c }

    private val toggles = switches.map { (k, p) -> Regex("(?:(${ON}|افتح|حل)|(${OFF}|سكر|بلع|غلق)) (?:$p)") to k }
    // These two keep the words as they were said, because they carry a name.
    private val youtube = Regex("(?:شغل|شغلي|شغللي|حط|حطلي|حط لي|دير|ديرلي|دير لي|[اإ]بحث عن|حوس على|حوسلي على|حوس لي على) (.+) (?:على|في|ف) ?(?:ال)?(?:يوتيوب|youtube)", RegexOption.IGNORE_CASE)
    private val files = Regex("(?:[اإ]بحث عن|حوس على|حوسلي على|حوس لي على|وين|أين|اين) (?:ال)?(?:ملف|وثيقة|مستند) (.+)")
    private val open = Regex("(?:حل|حلي|حللي|حل لي|افتحلي|افتح لي|افتحي) (?:تطبيق |لابليكاسيون |ابليكاسيون )?(.+)")

    fun route(cleaned: String): ToolCall? {
        val f = fold(cleaned)
        fixed.firstOrNull { it.first.matches(f) }?.let { return it.second }
        toggles.forEach { (re, key) -> re.matchEntire(f)?.let { m -> return call("system_toggle", "what" to key, "on" to m.groupValues[1].isNotEmpty()) } }
        volume(f)?.let { return call("set_volume", "percent" to it) }
        brightness(f)?.let { return call("set_brightness", "percent" to it) }
        timer.matchEntire(f)?.let { m -> seconds(m.groupValues[1])?.let { return call("set_timer", "seconds" to it) } }
        alarm.matchEntire(f)?.let { m -> time(m.groupValues[1] + m.groupValues[2])?.let { (h, min) -> return call("set_alarm", "hour" to h, "minute" to min) } }
        youtube.matchEntire(cleaned)?.let { return call("play_youtube", "query" to it.groupValues[1].trim()) }
        files.matchEntire(cleaned)?.let { return call("search_files", "query" to it.groupValues[1].trim()) }
        // "حل" also means "solve", so in Darja only well-known apps open straight away.
        open.matchEntire(cleaned)?.let { m -> m.groupValues[1].trim().takeIf { latinAppNames(it).isNotEmpty() }?.let { return call("open_app", "name" to it) } }
        return null
    }

    /** True for a word such as "وابعث" ("and send"), which means more was asked than opening an app. */
    fun carriesOn(name: String) = name.split(" ").drop(1).any { fold(it).let { w -> w in setOf("ثم", "و", "في", "علي", "الي", "من", "باش") || Regex("و\\p{IsArabic}{3,}").matches(w) } }

    /** Splits "طفي الويفي وشعل البلوتوث" where "و" is joined to a command word. */
    val joined = Regex("\\s+و\\s?(?=(?:$ON|$OFF|$SET|افتح|أطفئ|اطفئ|إطفئ|أوقف|أغلق|حل|حلي|حللي|سكر|بلع|الصوت|نوضني|فيقني) )")

    // How apps are said in Arabic, against the Latin label they usually carry on the phone.
    private val apps: Map<String, List<String>> = mapOf(
        "واتساب|واتس اب|الواتساب|الواتس" to listOf("WhatsApp"), "فيسبوك|فايسبوك|الفيسبوك|الفايسبوك" to listOf("Facebook"), "يوتيوب|اليوتيوب" to listOf("YouTube"),
        "انستغرام|انستقرام|انستجرام|الانستغرام|انستا|لانستا" to listOf("Instagram"), "تيك توك|تيكتوك|التيك توك" to listOf("TikTok"), "ماسنجر|مسنجر|الماسنجر|المسنجر" to listOf("Messenger"),
        "تيليجرام|تلغرام|تيليغرام|التلغرام" to listOf("Telegram"), "سناب شات|سناب|السناب" to listOf("Snapchat"), "سبوتيفاي" to listOf("Spotify"), "فايبر" to listOf("Viber"), "نتفليكس" to listOf("Netflix"),
        "جيميل|الجيميل" to listOf("Gmail"), "كروم|جوجل كروم|غوغل كروم" to listOf("Chrome"), "خرايط|الخرايط|خرايط جوجل|خرايط غوغل|المابس" to listOf("Maps"), "ياسير" to listOf("Yassir"), "واد كنيس|وادكنيس" to listOf("Ouedkniss"),
        "الكاميرا|كاميرا" to listOf("Camera", "Appareil photo"), "الاعدادات|اعدادات|الضبط" to listOf("Settings", "Paramètres"), "الساعه" to listOf("Clock", "Horloge"), "الاله الحاسبه|الحاسبه|الكالكولاتريس" to listOf("Calculator", "Calculatrice"),
        "المعرض|الصور|الاستوديو" to listOf("Gallery", "Photos", "Galerie"), "الهاتف" to listOf("Phone", "Téléphone"), "الرسايل" to listOf("Messages"), "جهات الاتصال" to listOf("Contacts"), "التقويم" to listOf("Calendar", "Agenda"), "متجر بلاي|بلاي ستور|المتجر" to listOf("Play Store"),
    ).flatMap { (k, v) -> k.split("|").map { it to v } }.toMap()

    fun latinAppNames(name: String): List<String> = apps[fold(name).trim()].orEmpty()

    private fun call(name: String, vararg a: Pair<String, Any>) = ToolCall(name, org.json.JSONObject().also { o -> a.forEach { (k, v) -> o.put(k, v) } })
}
