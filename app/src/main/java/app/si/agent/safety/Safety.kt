package app.si.agent.safety

enum class Tier { GREEN, YELLOW, RED, BLOCKED }

data class Verdict(val tier: Tier, val reason: String)

/**
 * Decides what Quadro may do alone, what it must ask about, and what it never does.
 *
 * GREEN runs. YELLOW asks once per task. RED asks every single time.
 * BLOCKED never runs, whatever the model or the user says in chat.
 */
object Safety {
    const val OWN_PACKAGE = "app.si.agent"

    private val blockedPackageWords = listOf(
        "bank", "banque", "banco", "baridi", "mobilebank", "wallet", "paypal", "payoneer", "wise.android", "revolut",
        "binance", "coinbase", "metamask", "trustwallet", "kraken", "bybit", "okinc", "redotpay", "wisecash", "paysera", "stripe",
        "cib.", "bna.", "badr", "satim", "edahab", "bitwarden", "lastpass", "onepassword", "agilebits", "keepass", "dashlane",
        "authenticator", "protonpass", "walletnfcrel", "gpay", "samsungpay", "spay",
    )

    /** Matches the label of a control that commits to something. English, French and Arabic. */
    private val commitWords = Regex(
        "(?<![\\p{L}])(send|pay|buy|purchase|order|checkout|check out|subscribe|confirm|delete|remove|erase|uninstall|format|reset|post|publish|share|transfer|withdraw|deposit|donate|" +
            "accept|agree|allow|sign out|log ?out|call|submit|place order|clear (?:all |app )?(?:data|storage)|empty (?:the )?(?:trash|(?:recycle )?bin)|" +
            "envoyer|payer|acheter|commander|passer (?:la )?commande|s'abonner|confirmer|supprimer|effacer|désinstaller|publier|partager|valider|virement|retirer|accepter|autoriser|appeler|se déconnecter|" +
            "réinitialiser|formater|transférer|déposer|faire un don|accepte|confirme|soumettre|déconnexion|finaliser (?:la |ma )?commande|passer au paiement|vider la corbeille|" +
            "(?:ال)?(?:[إا]رسال|دفع|شراء|ت[أا]كيد|حذف|مسح|نشر|مشارك[ةه]|تحويل|سحب|قبول|سماح|اتصال|[إا]زال[ةه]|اشتراك|تبرع)|[أا]رسل|ادفع|اشتر|اشتري|[أا]كد|احذف|امسح|انشر|شارك|موافق|موافق[ةه]|[أا]وافق|اسمح|اتصل|اشترك|" +
            "[إا]لغاء (?:ال)?تثبيت|[إا]عاد[ةه] (?:ال)?(?:ضبط|تعيين)|[إا]تمام الطلب|تقديم الطلب|اطلب ال[آا]ن|تسجيل الخروج)(?![\\p{L}])",
        RegexOption.IGNORE_CASE,
    )

    fun isBlockedPackage(pkg: String?): Boolean {
        val p = pkg?.lowercase() ?: return false
        return blockedPackageWords.any { it in p }
    }

    fun commits(label: String?): Boolean = !label.isNullOrBlank() && commitWords.containsMatchIn(label.replace('’', '\''))

    /** Tapping something on screen. [label] is null when Quadro cannot tell what is under the finger. */
    fun tap(pkg: String?, label: String?, password: Boolean = false): Verdict = when {
        pkg == null -> Verdict(Tier.RED, "Quadro can't tell which app is open")
        pkg == OWN_PACKAGE -> Verdict(Tier.BLOCKED, "Quadro does not operate its own screens")
        isBlockedPackage(pkg) -> Verdict(Tier.BLOCKED, "banking, payment and password apps are off limits")
        password -> Verdict(Tier.BLOCKED, "password fields are off limits")
        commits(label) -> Verdict(Tier.RED, "\"${label!!.take(60)}\" may commit to something")
        label == null -> Verdict(Tier.YELLOW, "nothing readable under that point")
        else -> Verdict(Tier.GREEN, "ordinary tap")
    }

    private val hardBlockedShell = listOf(
        Regex("\\bmkfs|\\bfastboot\\b|\\bflash_image\\b|\\bwipe\\b|\\bdmesg\\b.*-c|\\bvdc\\b|\\bsgdisk\\b|\\bparted\\b|\\bfdisk\\b"),
        Regex("\\bdd\\b.*\\bof="),
        Regex("/dev/(block|mtd)"),
        Regex(">+\\s*/dev/(?!null|stdout|stderr)"),
        Regex("\\brm\\b[^;|&]*\\s(/|/\\*|/(system|vendor|product|data|boot|efs|persist|sdcard|storage)/?\\*?)(\\s|$|;|&|\\|)"),
        Regex("\\brm\\b[^;|&]*\\s/(system|vendor|product|boot|efs|persist)/"),
        Regex("\\bmount\\b.*\\brw\\b"),
        Regex("/data/(data|user|user_de|misc|system|adb)\\b|/data/local/si\\b|\\.claude\\b"),
        Regex("\\b(locksettings|keystore|gatekeeper)\\b"),
        Regex("recovery\\s+--|\\breboot\\s+(recovery|bootloader|fastboot|edl|download)|MASTER_CLEAR|FACTORY_RESET|\\bwipe-data\\b|factoryreset", RegexOption.IGNORE_CASE),
        Regex("setenforce|disable-verity|\\bavbctl\\b"),
        Regex("enabled_accessibility_services|\\bpm\\s+(grant|disable|disable-user|clear|uninstall)\\b.*app\\.si\\.agent|am\\s+force-stop\\s+app\\.si\\.agent"),
        Regex("\\b(base64|xxd)\\b[^|]*-(d|r)\\b.*\\|\\s*(su|sh|bash)|\\b(curl|wget)\\b.*\\|\\s*(su|sh|bash)"),
        Regex("\\beval\\b|\\$\\(|`"),
    )

    /** Other names Android gives the shared storage, and a memory card by its volume name. */
    private val storageNames = Regex("\\$\\{?EXTERNAL_STORAGE\\b\\}?|(?<![\\w.*/-])/(storage/(emulated(/(\\d+|legacy))?|self/primary|sdcard\\d|[0-9a-f]{4}-[0-9a-f]{4})|mnt/(sdcard|user/\\d+/(primary|emulated(/\\d+)?)|media_rw/[0-9a-f]{4}-[0-9a-f]{4})|data/media(/\\d+)?)(?![\\w.-])", RegexOption.IGNORE_CASE)
    private val cdThenRmAll = Regex("\\bcd\\s+/(sdcard|storage|system|vendor|product|data)?/?[\\s;&|]+rm\\b[^;|&]*\\s(\\./)?\\*(\\s|$|;|&|\\|)")

    private val stepBack = Regex("/(?!\\.\\.?/)[^/\\s;&|]+/\\.\\.(?=[/\\s;&|]|$)")

    /** One spelling for paths, so "/storage/emulated/0//x/../" and "/sdcard/" count as the same place. For matching only. */
    private fun plainPaths(c: String): String {
        fun tidy(p: String) = p.replace(Regex("/(\\.?/)+"), "/")
        return generateSequence(tidy(c)) { p -> tidy(p.replace(stepBack, "/")).takeIf { it != p } }.last().replace(storageNames, "/sdcard").replace(Regex("/\\*[*/]*"), "/*")
    }

    private val readOnly = setOf("ls", "df", "du", "getprop", "uptime", "ps", "top", "id", "whoami", "date", "uname", "free", "wc", "stat", "pwd", "echo", "find")
    private val meta = Regex("[;&|<>`$\\n\\\\]")

    /** [foreground] is the app on screen now, so typed input cannot be steered into a blocked app. */
    fun shell(command: String, foreground: String?): Verdict {
        val c = command.trim()
        val flat = c.replace("'", "").replace("\"", "").replace("\\", "").replace(Regex("\\s+"), " ")
        if (c.isEmpty()) return Verdict(Tier.BLOCKED, "empty command")
        val plain = plainPaths(flat)
        if (hardBlockedShell.any { it.containsMatchIn(flat) || it.containsMatchIn(c) || it.containsMatchIn(plain) } || cdThenRmAll.containsMatchIn(plain))
            return Verdict(Tier.BLOCKED, "this command could wreck the phone, hide what it does, or read private app data")
        if (Regex("[a-z0-9_]+(\\.[a-z0-9_]+)+", RegexOption.IGNORE_CASE).findAll(flat).any { isBlockedPackage(it.value) })
            return Verdict(Tier.BLOCKED, "it names a banking, payment or password app")
        val drivesScreen = Regex("\\b(input|sendevent|screencap|screenrecord|uiautomator|monkey)\\b").containsMatchIn(flat)
        if (drivesScreen && (foreground == null || foreground == OWN_PACKAGE || isBlockedPackage(foreground)))
            return Verdict(Tier.BLOCKED, "the app on screen is off limits")
        val words = flat.split(" ")
        val harmlessArgs = words.none { it in setOf("-delete", "-exec", "-execdir", "-ok", "-fprint", "-fprintf", "-fls", "-s", "--set") }
        val simple = !meta.containsMatchIn(c) && harmlessArgs &&
            (words[0] in readOnly || flat.startsWith("pm list ") || flat == "dumpsys battery" || flat.startsWith("settings get "))
        return if (simple) Verdict(Tier.GREEN, "read-only command") else Verdict(Tier.RED, "runs a shell command")
    }

    /** Extra guard for tools that act on another app by package name. */
    fun appAction(pkg: String, action: String): Verdict = when {
        pkg == OWN_PACKAGE || isBlockedPackage(pkg) -> Verdict(Tier.BLOCKED, "that app is off limits")
        !Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+").matches(pkg) -> Verdict(Tier.BLOCKED, "not a package name")
        pkg == "android" || pkg.startsWith("com.android.systemui") || pkg.startsWith("com.android.phone") ->
            Verdict(Tier.BLOCKED, "the phone needs that to run")
        action == "force_stop" || action == "enable" -> Verdict(Tier.YELLOW, "$action $pkg")
        else -> Verdict(Tier.RED, "$action $pkg")
    }
}
