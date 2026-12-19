package com.itszain.skydroid.agent

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Model-free instant commands ported from Freefall's `src/freefall/instant.py` and
 * `src/freefall/open_links.py`, expanded for Arabic + English and Android device options.
 *
 * A match executes immediately with zero model/network round-trip. Anything multi-step or
 * task-like ("open WhatsApp and send a message", "type a reply to Anna") returns null so
 * the full Gemini Decisions agent handles it with all safety gates intact.
 *
 * Pure Kotlin on purpose: unit-tested on JVM without Android.
 */
object InstantCommands {
    const val REPEAT_WINDOW_MS = 15_000L
    const val DEFAULT_NOTCHES = 3
    const val MAX_NOTCHES = 30
    const val MAX_OPEN_CHARS = 60
    const val MAX_LINK_CHARS = 2048
    const val MAX_TYPE_CHARS = 500
    const val PAGE_FRACTION = 0.85
    const val MAX_PAGES = 10

    enum class Kind {
        OPEN_URL,
        OPEN_APP,
        OPEN_SYSTEM_OPTION,
        SCROLL,
        REPEAT_SCROLL,
        TYPE_TEXT,
        PRESS_ENTER,
        BACK,
        HOME,
        RECENTS,
        NOTIFICATIONS,
        QUICK_SETTINGS,
        SCREENSHOT,
        FORWARD,
        RELOAD,
        NEW_TAB,
        FIND,
        UNDO,
        ZOOM_IN,
        ZOOM_OUT,
        CLICK,
        DOUBLE_CLICK,
        LONG_PRESS,
        VOLUME_UP,
        VOLUME_DOWN,
        VOLUME_MUTE,
        TORCH_ON,
        TORCH_OFF
    }

    enum class Direction { UP, DOWN, LEFT, RIGHT }

    data class ScrollState(val timestampMs: Long, val direction: Direction, val fraction: Double)

    data class Intent(
        val kind: Kind,
        val text: String = "",
        val direction: Direction = Direction.DOWN,
        val notches: Int = 0,
        val pages: Double = 0.0,
        val scale: Double = 1.0,
        val systemOption: String = ""
    )

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val DOMAIN = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}", RegexOption.IGNORE_CASE)
    private val COMMON_TLDS = setOf(
        "com", "org", "net", "edu", "gov", "io", "co", "ai", "dev", "app", "me", "tv", "fm",
        "info", "biz", "xyz", "site", "online", "store", "shop", "tech", "cloud", "blog",
        "news", "live", "pro", "uk", "us", "ca", "de", "fr", "es", "it", "nl", "ru", "jp",
        "cn", "in", "br", "au", "sa", "ae", "eg", "qa", "kw", "bh", "om", "jo", "ma", "tn",
        "dz", "tr", "ly", "iq", "ps", "lb", "sd", "ye", "gg", "so", "sh", "to", "be"
    )
    private val LOCAL_SUFFIXES = listOf(".app", ".exe", ".txt", ".md", ".pdf", ".docx", ".xlsx", ".csv", ".apk")

    private val BROWSER_NAMES = setOf(
        "chrome", "msedge", "edge", "arc", "orion", "zen", "duckduckgo", "librewolf",
        "tor", "waterfox", "floorp", "vivaldi", "brave", "opera", "firefox", "samsung internet",
        "kiwi", "yandex", "whale", "dolphin", "focus", "browser", "المتصفح", "كروم"
    )
    private val BROWSER_PKG_HINTS = listOf(
        "chrome", "firefox", "mozilla", "brave", "opera", "vivaldi", "duckduckgo",
        "microsoft.emmx", "sbrowser", "kiwibrowser", "yandex.browser", "torproject",
        "focus", "bromite", "cromite", "via.gp"
    )

    private val WAKE_OR_POLITE = Regex(
        "^(?:(?:يا\\s+)?(?:سكاي\\s*درويد|skydroid|freefall|سكاي)|please|hey|hi|ok|okay|من\\s+فضلك|لو\\s+سمحت|ممكن|can\\s+you|could\\s+you)[\\s,،:]*",
        RegexOption.IGNORE_CASE
    )
    private val PLEASE_TAIL = Regex("[\\s,،]*(?:please|من\\s+فضلك|لو\\s+سمحت)[.!؟?]*$", RegexOption.IGNORE_CASE)
    private val TASKY_EN = Regex("\\b(?:and|then|in|into|on|onto|to|with|for|from|at|about|after|before|until|so|that|which|if)\\b|[,;:!?؟]", RegexOption.IGNORE_CASE)
    private val TASKY_AR = Regex("(?:^|\\s)(?:و|ثم|وبعدها|بعدها|عشان|علشان|لكي|حتى|إذا|لو|الى|إلى|على|في|من|مع)(?:\\s|$)|[,،;:!?؟]")
    private val ARTICLE = Regex("^(?:a|an|the|my|some|this|that|new)\\b", RegexOption.IGNORE_CASE)
    private val OPEN_NAME_ALLOWED = Regex("^[\\p{L}\\p{N} .'&+~/_-]+$")

    private val NUM_WORDS = mapOf(
        "a" to 1, "one" to 1, "1" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "واحد" to 1, "واحدة" to 1, "مرة" to 1, "اثنين" to 2, "مرتين" to 2, "ثلاث" to 3, "ثلاثة" to 3
    )

    private val EN_SCROLL = Regex(
        "^(?:scroll|swipe)\\s+(up|down|left|right)(?:\\s+(?:by\\s+)?(\\d{1,3})(?:\\s+(?:times|notches|steps|lines))?|\\s+(a\\s+(?:little\\s+)?bit|a\\s+little|a\\s+lot|more))?$",
        RegexOption.IGNORE_CASE
    )
    private val EN_PAGE_SCROLL = Regex(
        "^(?:scroll|go|move)\\s+(up|down)\\s+(?:by\\s+)?(?:(half)\\s+(?:a\\s+|of\\s+a\\s+)?|(a|one|two|three|four|five|\\d{1,2})\\s+(?:full\\s+|whole\\s+|entire\\s+)?)(?:page|screen)s?$",
        RegexOption.IGNORE_CASE
    )
    private val EN_PAGE_KEY = Regex("^page\\s+(up|down)$", RegexOption.IGNORE_CASE)
    private val ANOTHER_PAGE = Regex(
        "^(?:(?:another|one\\s+more|next)\\s+(?:full\\s+)?(?:page|screen)|another(?:\\s+one)?|صفح[ةه]\\s+(?:ثاني[ةه]|اخري|أخري|تالي[ةه]|كمان))$",
        RegexOption.IGNORE_CASE
    )
    private val REPEAT_MORE = Regex(
        "^(?:(again|once\\s+more|one\\s+more\\s+time|keep\\s+going|keep\\s+scrolling|scroll\\s+more|more|كمان|مر[ةه]\\s+ثاني[ةه]|كمل\\s+(?:تمرير|نزل|نزول|طلع|طلوع)|اكثر|أكثر|زيد|بعد)|((?:a\\s+)?(?:little|tiny|bit|wee)(?:\\s+bit)?\\s+more|شوي[ةه]?\\s+(?:زياد[ةه]|بعد|اكثر|أكثر|كمان)))$",
        RegexOption.IGNORE_CASE
    )
    private val EN_CLICK = Regex("^(?:(double|long)[\\s-]+)?(?:click|tap|press)(?:\\s+(?:here|there|it|that))?$", RegexOption.IGNORE_CASE)

    /** Arabic / English global & browser shortcuts matched by exact normalized phrasing. */
    private val SHORTCUT_EXACT: List<Pair<Kind, Set<String>>> by lazy {
        listOf(
            Kind.BACK to setOf("back", "go back", "go back a page", "ارجع", "رجوع", "للخلف", "عودة", "ارجع للخلف", "رجعني"),
            Kind.HOME to setOf("home", "go home", "home screen", "الرئيسية", "الشاشة الرئيسية", "الصفحة الرئيسية", "روح للرئيسية", "افتح الرئيسية"),
            Kind.RECENTS to setOf("recents", "recent apps", "switch apps", "app switcher", "overview", "التطبيقات الأخيرة", "الاخيرة", "الأخيرة", "البرامج المفتوحة"),
            Kind.NOTIFICATIONS to setOf("notifications", "open notifications", "show notifications", "notification shade", "الإشعارات", "الاشعارات", "افتح الإشعارات", "اعرض الإشعارات", "نزل الإشعارات"),
            Kind.QUICK_SETTINGS to setOf("quick settings", "control center", "الإعدادات السريعة", "الاعدادات السريعة", "لوحة التحكم", "مركز التحكم"),
            Kind.SCREENSHOT to setOf("screenshot", "take screenshot", "take a screenshot", "capture screen", "لقطة شاشة", "صور الشاشة", "التقط الشاشة", "سكرين شوت"),
            Kind.FORWARD to setOf("go forward", "للأمام", "تقدم"),
            Kind.RELOAD to setOf("reload", "refresh", "reload page", "refresh page", "reload the page", "refresh the page", "تحديث", "أعد التحميل", "اعد التحميل", "حدث الصفحة"),
            Kind.NEW_TAB to setOf("new tab", "open new tab", "open a new tab", "تبويب جديد", "افتح تبويب جديد"),
            Kind.FIND to setOf("find", "find on page", "find in page", "open find bar", "show find bar", "search on page", "ابحث في الصفحة", "بحث في الصفحة"),
            Kind.UNDO to setOf("undo", "undo that", "undo it", "تراجع", "تراجع عن هذا"),
            Kind.ZOOM_IN to setOf("zoom in", "كبر", "كبّر", "تكبير"),
            Kind.ZOOM_OUT to setOf("zoom out", "صغر", "صغّر", "تصغير"),
            Kind.PRESS_ENTER to setOf("enter", "press enter", "hit enter", "return", "press return", "ادخال", "إدخال", "انتر", "اضغط انتر", "اضغط إدخال"),
            Kind.VOLUME_UP to setOf("volume up", "louder", "increase volume", "turn up volume", "raise volume", "ارفع الصوت", "علي الصوت", "علّي الصوت", "زود الصوت", "زيادة الصوت"),
            Kind.VOLUME_DOWN to setOf("volume down", "quieter", "decrease volume", "turn down volume", "lower volume", "اخفض الصوت", "وطي الصوت", "وطّي الصوت", "نقص الصوت", "خفف الصوت"),
            Kind.VOLUME_MUTE to setOf("mute", "mute volume", "silence", "كتم", "اكتم", "اكتم الصوت", "كتم الصوت", "صامت"),
            Kind.TORCH_ON to setOf("flashlight on", "turn on flashlight", "torch on", "turn on torch", "شغل الفلاش", "شغّل الفلاش", "شغل الكشاف", "افتح الفلاش", "افتح الكشاف"),
            Kind.TORCH_OFF to setOf("flashlight off", "turn off flashlight", "torch off", "turn off torch", "اطفي الفلاش", "أطفئ الفلاش", "اطفي الكشاف", "أطفئ الكشاف", "سكر الفلاش", "اقفل الفلاش", "اقفل الكشاف")
        ).map { (kind, phrases) -> kind to phrases.map { normalizePhrase(it) }.toSet() }
    }

    private val BROWSER_ONLY = setOf(Kind.FIND, Kind.FORWARD, Kind.RELOAD, Kind.NEW_TAB)

    /** System settings panels / device options launchable directly with zero model call. */
    private val SYSTEM_OPTION_SYNONYMS: Map<String, String> = buildMap {
        fun add(option: String, vararg names: String) {
            names.forEach { put(EagerCommand.normalize(it), option) }
        }
        add("wifi", "wifi", "wi-fi", "wi fi", "wireless", "واي فاي", "الواي فاي", "وايفاي", "الوايفاي", "الشبكة", "الانترنت", "الإنترنت")
        add("bluetooth", "bluetooth", "بلوتوث", "البلوتوث")
        add("display", "display", "screen", "brightness", "dark mode", "display settings", "الشاشة", "شاشة", "السطوع", "سطوع", "الوضع الداكن", "الوضع الليلي", "الاظلام", "الإظلام")
        add("sound", "sound", "audio", "ringtone", "sound settings", "الصوت", "صوت", "النغمة", "الرنين", "اعدادات الصوت", "إعدادات الصوت")
        add("battery", "battery", "power", "battery saver", "البطارية", "بطارية", "توفير الطاقة")
        add("storage", "storage", "internal storage", "التخزين", "تخزين", "المساحة")
        add("apps", "apps", "applications", "installed apps", "التطبيقات", "تطبيقات", "البرامج")
        add("airplane", "airplane", "airplane mode", "flight mode", "وضع الطيران", "الطيران")
        add("location", "location", "gps", "الموقع", "موقع", "جي بي اس")
        add("data", "mobile data", "cellular", "data usage", "بيانات الجوال", "البيانات", "باقة البيانات")
        add("hotspot", "hotspot", "tethering", "mobile hotspot", "نقطة الاتصال", "الهوت سبوت")
        add("language", "language", "languages", "اللغة", "لغة", "اللغات")
        add("accessibility", "accessibility", "إمكانية الوصول", "امكانية الوصول")
        add("security", "security", "lock screen", "الأمان", "الامان", "الحماية", "القفل")
        add("notifications_settings", "notification settings", "إعدادات الإشعارات", "اعدادات الاشعارات")
        add("date", "date", "time", "date and time", "التاريخ", "الوقت", "التاريخ والوقت")
        add("developer", "developer options", "developer settings", "خيارات المطور", "المطورين")
        add("nfc", "nfc", "ان اف سي")
        add("cast", "cast", "screen cast", "بث الشاشة", "انعكاس الشاشة")
        add("privacy", "privacy", "الخصوصية", "خصوصية")
        add("accounts", "accounts", "الحسابات", "حسابات")
        add("settings", "settings", "system settings", "الإعدادات", "إعدادات", "الضبط", "ضبط")
    }

    private val YES_WORDS: Set<String> by lazy {
        setOf(
            "yes", "yeah", "yep", "ok", "okay", "confirm", "approved", "approve", "do it", "proceed",
            "continue", "go ahead", "sure", "نعم", "ايه", "ايوه", "أيوه", "أجل", "موافق", "نفذ",
            "نفّذ", "تنفيذ", "تمام", "طيب", "ماشي", "اوكي", "أوكي", "استمر", "كمل", "صح", "تأكيد"
        ).map { normalizePhrase(it) }.toSet()
    }
    private val NO_WORDS: Set<String> by lazy {
        setOf(
            "no", "nope", "cancel", "stop", "don't", "do not", "abort", "reject", "deny", "never mind",
            "لا", "لأ", "الغ", "الغي", "إلغاء", "الغاء", "توقف", "وقف", "ارفض", "مرفوض", "بلاش", "كنسل", "مو"
        ).map { normalizePhrase(it) }.toSet()
    }

    fun isYes(raw: String): Boolean {
        val s = normalizePhrase(stripPolite(raw))
        return s in YES_WORDS
    }

    fun isNo(raw: String): Boolean {
        val s = normalizePhrase(stripPolite(raw))
        return s in NO_WORDS
    }

    fun isBrowser(appLabelOrPackage: String?): Boolean {
        if (appLabelOrPackage.isNullOrBlank()) return false
        val low = appLabelOrPackage.trim().lowercase(Locale.ROOT).removeSuffix(".exe")
        if (low in BROWSER_NAMES) return true
        return BROWSER_PKG_HINTS.any { low.contains(it) }
    }

    /** Recognizes explicit schemes or bare domains with known TLDs (Freefall `open_links.py`). */
    fun instantLink(rawName: String): String? {
        val name = rawName.trim()
        if (name.isEmpty()) return null
        val host = name.split('/', '#', '?', limit = 2).first()
        val colon = host.indexOf(':')
        val domain = if (colon >= 0) host.substring(0, colon) else host
        val port = if (colon >= 0) host.substring(colon + 1) else ""
        val lowerDomain = domain.lowercase(Locale.ROOT)
        val local = (lowerDomain.startsWith("com.") || lowerDomain.startsWith("org.") || lowerDomain.startsWith("net.") || lowerDomain.startsWith("io.")) &&
            lowerDomain.count { it == '.' } >= 2
        val localFile = LOCAL_SUFFIXES.any { lowerDomain.endsWith(it) }
        val tld = lowerDomain.substringAfterLast('.', "")
        if (!local && !localFile && tld in COMMON_TLDS && DOMAIN.matches(domain) && (port.isEmpty() || port.all { it.isDigit() })) {
            return "https://$name"
        }
        if (SCHEME.containsMatchIn(name)) return name
        return null
    }

    /** Validates URLs safely (Freefall `open_links.py`): only http, https, mailto are allowed. */
    fun linkError(rawUrl: String): String? {
        val name = rawUrl.trim()
        if (!SCHEME.containsMatchIn(name)) return null
        val scheme = name.substringBefore(':').lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https", "mailto")) {
            return "يُسمح فقط بروابط http/https أو mailto"
        }
        if (name.length > MAX_LINK_CHARS) return "الرابط طويل جداً"
        if (name.any { it.isWhitespace() || it == '\\' || it == '"' || it == '<' || it == '>' }) {
            return "رابط غير صالح"
        }
        if (scheme == "mailto") {
            val after = name.substring(7)
            if (after.startsWith("//") || '#' in after) return "عنوان بريد غير صالح"
            val path = after.substringBefore('?')
            if (!Regex("^[^@/:,;?&%]+@[\\w.-]+$").matches(path)) return "عنوان بريد غير صالح"
            return null
        }
        val authority = name.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty() || '@' in authority || '%' in authority || authority.endsWith(":")) {
            return "رابط غير صالح"
        }
        return null
    }

    /** Maps a spoken phrase (like "wifi" / "الواي فاي") to a canonical system option ID, or null. */
    fun matchSystemOption(raw: String): String? {
        val cleaned = EagerCommand.normalize(raw)
            .replace(Regex("^(?:تطبيق|إعدادات|اعدادات|خيارات|قسم|صفحة|ال|settings|options)\\s+"), "")
            .replace(Regex("\\s+(?:settings|options|page|menu|إعدادات|اعدادات|خيارات)$"), "")
            .trim()
        if (cleaned.isEmpty()) return null
        return SYSTEM_OPTION_SYNONYMS[cleaned] ?: SYSTEM_OPTION_SYNONYMS[EagerCommand.normalize(raw)]
    }

    /**
     * Parses a spoken/typed request into a local [Intent] when it can run instantly with no
     * model call, or returns null when it should go to Gemini Decisions.
     */
    fun match(
        raw: String,
        lastScroll: ScrollState? = null,
        nowMs: Long = 0L,
        currentApp: String? = null
    ): Intent? {
        if (raw.isBlank() || '\n' in raw.trim() || raw.length > MAX_TYPE_CHARS + 24) return null
        val request = stripPolite(raw)
        if (request.isEmpty()) return null

        // Check quoted or bare URL open BEFORE stripping trailing punctuation.
        Regex("^(?:open|افتح|شغل|شغّل|visit|go\\s+to)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(request)?.let { m ->
            val rest = m.groupValues[1].trim()
            val quoted = unwrapQuoted(rest)
            if (quoted != null || rest.none { it.isWhitespace() }) {
                val candidate = quoted ?: rest
                var link = instantLink(candidate)
                if (quoted == null && candidate.endsWith(".") && candidate.none { it == '/' || it == '#' || it == '?' } &&
                    (link == null || !link.startsWith("https://"))
                ) {
                    val retry = instantLink(candidate.dropLast(1))
                    if (retry != null && retry.startsWith("https://")) link = retry
                }
                if (link != null) return Intent(Kind.OPEN_URL, text = link)
            }
        }

        val s = request.replace('’', '\'').trimEnd(' ', '.', '!', '؟', '?').trim()
        if (s.isEmpty()) return null
        val norm = normalizePhrase(s)
        val hasQuotes = s.any { it == '"' || it == '\'' || it == '“' || it == '”' || it == '«' || it == '»' }

        // 1. Exact global/browser shortcuts (never match quoted words like "search 'undo'").
        if (!hasQuotes) {
            for ((kind, phrases) in SHORTCUT_EXACT) {
                if (norm in phrases) {
                    if (kind in BROWSER_ONLY && !isBrowser(currentApp)) return null
                    return Intent(kind)
                }
            }
        }

        // 2. Direct scroll / swipe / page commands (English + Arabic).
        matchScroll(norm, lastScroll, nowMs)?.let { return it }

        // 3. Click / tap / double click / long press.
        EN_CLICK.matchEntire(norm)?.let { m ->
            return when (m.groupValues[1].lowercase(Locale.ROOT)) {
                "double" -> Intent(Kind.DOUBLE_CLICK)
                "long" -> Intent(Kind.LONG_PRESS)
                else -> Intent(Kind.CLICK)
            }
        }
        if (norm in setOf("انقر", "اضغط", "دوس", "المس", "نقر")) return Intent(Kind.CLICK)
        if (norm in setOf("نقر مزدوج", "اضغط مرتين", "دبل كليك")) return Intent(Kind.DOUBLE_CLICK)
        if (norm in setOf("ضغط مطول", "اضغط مطول")) return Intent(Kind.LONG_PRESS)

        // 4. Direct literal type (Freefall rule: unquoted only if it doesn't look like a task).
        Regex("^(?:type|write|اكتب)\\s+(.+)$", RegexOption.IGNORE_CASE).matchEntire(s)?.let { m ->
            val rest = m.groupValues[1].trim()
            val q = unwrapQuoted(rest)
            val body = if (q != null) {
                q
            } else {
                if (ARTICLE.containsMatchIn(rest) || TASKY_EN.containsMatchIn(rest) || TASKY_AR.containsMatchIn(rest)) {
                    return null
                }
                rest
            }
            if (body.isEmpty() || body.length > MAX_TYPE_CHARS || '\n' in body) return null
            return Intent(Kind.TYPE_TEXT, text = body)
        }

        // 5. Open app or Android system option (only when it is a clean single target, not a multi-step task).
        Regex("^(?:open|launch|start|افتح|شغل|شغّل|روح\\s+على|اذهب\\s+إلى|اذهب\\s+الى)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .matchEntire(s)?.let { m ->
                var target = m.groupValues[1].trim()
                target = target.replace(Regex("^(?:the|my|app|application|تطبيق|برنامج)\\s+", RegexOption.IGNORE_CASE), "").trim()
                target = target.replace(Regex("\\s+(?:app|application|folder|تطبيق|برنامج)$", RegexOption.IGNORE_CASE), "").trim()
                if (target.isEmpty() || target.length > MAX_OPEN_CHARS) return null
                if (target.split(Regex("\\s+")).size > 4) return null
                if (!OPEN_NAME_ALLOWED.matches(target)) return null
                if (ARTICLE.containsMatchIn(target)) return null
                // Multi-step phrases go to the full Decisions agent (with eager prelaunch!).
                if (TASKY_EN.containsMatchIn(target) || TASKY_AR.containsMatchIn(target)) return null
                if (EagerCommand.verbRanges(target).isNotEmpty()) return null
                val lowTarget = target.lowercase(Locale.ROOT)
                if (lowTarget in setOf("tab", "window", "it", "this", "that", "up", "a new tab", "new tab")) return null
                val sysOpt = matchSystemOption(target)
                if (sysOpt != null && sysOpt != "settings") {
                    return Intent(Kind.OPEN_SYSTEM_OPTION, text = target, systemOption = sysOpt)
                }
                return Intent(Kind.OPEN_APP, text = target)
            }

        return null
    }

    /** Computes scroll swipe fraction (of screen height/width) from a scroll/repeat [Intent]. */
    fun scrollFraction(intent: Intent, lastScroll: ScrollState?): Pair<Direction, Double> {
        if (intent.kind == Kind.REPEAT_SCROLL && lastScroll != null) {
            val scaled = (lastScroll.fraction * intent.scale).coerceIn(0.14, 0.90)
            return lastScroll.direction to scaled
        }
        val base = when {
            intent.pages != 0.0 -> (abs(intent.pages) * PAGE_FRACTION).coerceIn(0.20, 0.90)
            intent.notches > 0 -> (intent.notches * 0.14).coerceIn(0.18, 0.85)
            else -> 0.42
        }
        val dir = if (intent.pages < 0.0) Direction.UP else intent.direction
        return dir to base
    }

    /** Scales a pixel scroll vector while keeping at least 40 px movement (Freefall `_scaled`). */
    fun scaleDelta(value: Int, k: Double): Int {
        if (value == 0) return 0
        return (sign(value.toDouble()) * max(40, (abs(value) * k).roundToInt())).toInt()
    }

    private fun matchScroll(norm: String, lastScroll: ScrollState?, nowMs: Long): Intent? {
        EN_SCROLL.matchEntire(norm)?.let { m ->
            val dir = when (m.groupValues[1].lowercase(Locale.ROOT)) {
                "up" -> Direction.UP
                "left" -> Direction.LEFT
                "right" -> Direction.RIGHT
                else -> Direction.DOWN
            }
            var notches = DEFAULT_NOTCHES
            if (m.groupValues[2].isNotEmpty()) {
                notches = m.groupValues[2].toIntOrNull() ?: return null
                if (notches !in 1..MAX_NOTCHES) return null
            } else if (m.groupValues[3].isNotEmpty()) {
                val w = m.groupValues[3].lowercase(Locale.ROOT)
                notches = when {
                    "lot" in w -> 8
                    w == "more" -> DEFAULT_NOTCHES
                    else -> 1
                }
            }
            return Intent(Kind.SCROLL, direction = dir, notches = notches)
        }
        EN_PAGE_SCROLL.matchEntire(norm)?.let { m ->
            val dirSign = if (m.groupValues[1].equals("down", true)) 1.0 else -1.0
            if (m.groupValues[2].isNotEmpty()) {
                return Intent(Kind.SCROLL, direction = if (dirSign > 0) Direction.DOWN else Direction.UP, pages = dirSign * 0.5)
            }
            val n = NUM_WORDS[m.groupValues[3].lowercase(Locale.ROOT)] ?: m.groupValues[3].toIntOrNull() ?: return null
            if (n !in 1..MAX_PAGES) return null
            return Intent(Kind.SCROLL, direction = if (dirSign > 0) Direction.DOWN else Direction.UP, pages = dirSign * n)
        }
        EN_PAGE_KEY.matchEntire(norm)?.let { m ->
            val down = m.groupValues[1].equals("down", true)
            return Intent(Kind.SCROLL, direction = if (down) Direction.DOWN else Direction.UP, pages = if (down) 1.0 else -1.0)
        }
        if (ANOTHER_PAGE.matches(norm)) {
            if (lastScroll != null && nowMs - lastScroll.timestampMs in 0..REPEAT_WINDOW_MS) {
                return Intent(Kind.REPEAT_SCROLL, direction = lastScroll.direction, scale = 1.0)
            }
            if (norm.startsWith("another") && "page" !in norm && "screen" !in norm) return null
            return Intent(Kind.SCROLL, direction = Direction.DOWN, pages = 1.0)
        }
        REPEAT_MORE.matchEntire(norm)?.let { m ->
            if (lastScroll != null && nowMs - lastScroll.timestampMs in 0..REPEAT_WINDOW_MS) {
                val scale = if (m.groupValues[2].isNotEmpty()) 0.5 else 1.0
                return Intent(Kind.REPEAT_SCROLL, direction = lastScroll.direction, scale = scale)
            }
            return null
        }

        // Arabic scrolling & page gestures (already normalized: no hamza / ta marbuta / alif maqsura).
        if (norm in setOf("مرر لاسفل", "مرر لتحت", "انزل", "انزل تحت", "انزل لتحت", "اسحب لفوق", "اسفل", "تحت")) {
            return Intent(Kind.SCROLL, direction = Direction.DOWN, notches = DEFAULT_NOTCHES)
        }
        if (norm in setOf("مرر لاعلي", "مرر لفوق", "اطلع", "اطلع فوق", "اطلع لفوق", "اسحب لتحت", "اعلي", "فوق")) {
            return Intent(Kind.SCROLL, direction = Direction.UP, notches = DEFAULT_NOTCHES)
        }
        if (norm in setOf("مرر لليمين", "مرر يمين", "يمين", "اسحب لليسار")) {
            return Intent(Kind.SCROLL, direction = Direction.RIGHT, notches = DEFAULT_NOTCHES)
        }
        if (norm in setOf("مرر لليسار", "مرر يسار", "يسار", "اسحب لليمين")) {
            return Intent(Kind.SCROLL, direction = Direction.LEFT, notches = DEFAULT_NOTCHES)
        }
        if (norm in setOf("انزل شوي", "مرر شوي", "انزل قليلا")) {
            return Intent(Kind.SCROLL, direction = Direction.DOWN, notches = 1)
        }
        if (norm in setOf("اطلع شوي", "اطلع قليلا")) {
            return Intent(Kind.SCROLL, direction = Direction.UP, notches = 1)
        }
        if (norm in setOf("انزل كثير", "انزل للاخير", "لاخر الصفحه")) {
            return Intent(Kind.SCROLL, direction = Direction.DOWN, notches = 8)
        }
        if (norm in setOf("صفحه لتحت", "صفحه لاسفل", "الصفحه التاليه")) {
            return Intent(Kind.SCROLL, direction = Direction.DOWN, pages = 1.0)
        }
        if (norm in setOf("صفحه لفوق", "صفحه لاعلي", "الصفحه السابقه")) {
            return Intent(Kind.SCROLL, direction = Direction.UP, pages = -1.0)
        }
        if (norm in setOf("نص صفحه", "نصف صفحه")) {
            return Intent(Kind.SCROLL, direction = Direction.DOWN, pages = 0.5)
        }
        return null
    }

    private fun stripPolite(raw: String): String {
        var s = EagerCommand.clean(raw)
        var changed = true
        while (changed) {
            changed = false
            val m = WAKE_OR_POLITE.find(s)
            if (m != null && m.range.first == 0) {
                s = s.substring(m.range.last + 1).trim()
                changed = true
            }
        }
        s = PLEASE_TAIL.replace(s, "").trim()
        return s.trim(' ', ',', '،', ':', '-')
    }

    private fun normalizePhrase(raw: String): String =
        EagerCommand.normalize(raw)
            .replace(Regex("[^\\p{L}\\p{N}\\s+=-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun unwrapQuoted(raw: String): String? {
        val s = raw.trim()
        if (s.length < 2) return null
        val pairs = listOf('"' to '"', '\'' to '\'', '“' to '”', '“' to '“', '«' to '»')
        for ((l, r) in pairs) {
            if (s.first() == l && s.last() == r) return s.substring(1, s.length - 1)
        }
        return null
    }
}
