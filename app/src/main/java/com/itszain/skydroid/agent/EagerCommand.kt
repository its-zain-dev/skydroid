package com.itszain.skydroid.agent

import java.util.Locale

/**
 * Local, model-free parsing for the eager voice path.
 *
 * While the user is still speaking, Android's speech recognizer emits partial
 * transcripts. Waiting for the final result adds a full recognition round-trip
 * before the agent can do anything. This parser finds the first *safe*,
 * complete clause in a partial ("open Twitter" out of "open Twitter and post
 * a message") so the agent can start immediately. Risky clauses (send, post,
 * pay, delete...) are deliberately not started early: the rest of the sentence
 * may change the recipient or the content. They wait for the final transcript.
 *
 * Pure Kotlin on purpose: it is unit-tested without Android.
 */
object EagerCommand {

    private val DIACRITICS = Regex("[\\u064B-\\u065F\\u0670\\u06D6-\\u06ED]")
    private val INVISIBLES = Regex("[\\u200B-\\u200F\\u202A-\\u202E]")
    private val SPACES = Regex("\\s+")
    private val WORD_SPLIT = Regex("\\s+")

    private val WAKE_PREFIXES = listOf(
        Regex("^(?:يا\\s+)?(?:سكاي\\s*درويد|skydroid|سكاي)\\s*[,،]?\\s*", RegexOption.IGNORE_CASE),
        Regex("^(?:hey|hi|ok|okay|حسناً|حسنا|طيب|اوكي|أوكي|همم+|امم+|أمم+)\\s*[,،]?\\s*", RegexOption.IGNORE_CASE)
    )

    private val POLITE_PREFIXES = listOf(
        Regex("^(?:من\\s+فضلك|لو\\s+سمحت|please)\\s*[,،]?\\s*", RegexOption.IGNORE_CASE),
        Regex(
            "^(?:أريدك|أريد|ابغى|أبغى|ممكن|هل\\s+يمكنك|can\\s+you|could\\s+you|would\\s+you)\\s+(?:أن\\s+|to\\s+)?",
            RegexOption.IGNORE_CASE
        )
    )

    /** Leading discourse connectors that are not part of the command ("ثم افتح…"). */
    private val LEAD_CONNECTORS = listOf(
        Regex("^(?:ثم|وبعدها|بعدها|and\\s+then|and|then)\\s+", RegexOption.IGNORE_CASE),
        Regex("^و\\s+")
    )

    /** Words that before a verb introduce a purpose/next step rather than an app name. */
    private val TASKY_WORDS = setOf(
        "and", "then", "with", "to", "for", "in", "on", "or", "from", "by",
        "ثم", "و", "في", "على", "مع", "عشان", "علشان", "لكي", "حتى"
    )

    private val ARABIC_STEMS = listOf(
        "فتح", "افتح", "اغلق", "اقفل", "قفل", "سكر", "شغل", "تشغيل", "اوقف", "ايقاف",
        "ارسل", "رسل", "انشر", "نشر", "اكتب", "ابحث", "اضغط", "انقر", "دوس", "المس",
        "اقرا", "اتصل", "احذف", "حذف", "امسح", "مسح", "غير", "بدل", "حول", "فعل", "عطل", "سوي",
        "اعمل", "اضف", "ضع", "رد", "جاوب", "تابع", "اكمل", "كمل", "توقف", "وقف",
        "نزل", "انزل", "ارفع", "مرر", "اسحب", "حمل", "صور", "سجل", "شارك", "ثبت",
        "احجز", "اطلب", "اشتر", "شتري", "ادفع", "دفع", "علق", "بلغ", "حظر", "غرد", "راسل",
        "ارجع", "روح", "ادخل", "اخرج", "اختار", "حدد", "احفظ", "الغي", "الغ",
        "شوف", "شاهد", "اسمع", "جرب", "قيم", "اطبع", "ارفض", "اقبل", "تخطي"
    )

    private val ENGLISH_VERBS = listOf(
        "open", "launch", "start", "search", "type", "write", "send", "post", "publish",
        "read", "tap", "click", "press", "scroll", "download", "call", "play", "pause",
        "stop", "delete", "remove", "edit", "change", "enable", "disable", "show", "hide",
        "create", "add", "reply", "go", "navigate", "visit", "close", "install",
        "uninstall", "share", "like", "follow", "message", "text", "email", "book",
        "order", "buy", "pay", "set", "turn", "take", "record", "screenshot", "refresh",
        "reload", "submit", "comment", "tweet", "block", "report", "subscribe"
    )

    /** Verbs whose effect leaves the device or is hard to undo: never eager-start them. */
    private val RISKY_STEMS = listOf(
        "ارسل", "رسل", "انشر", "نشر", "احذف", "حذف", "امسح", "مسح", "ادفع", "دفع",
        "اشتر", "شتري", "اطلب", "اتصل", "شارك", "ثبت", "راسل", "رد", "غرد", "علق",
        "بلغ", "حظر", "تابع", "احجز", "حول"
    )

    private val RISKY_WORDS = listOf(
        "send", "post", "publish", "delete", "remove", "pay", "buy", "order", "call",
        "share", "install", "uninstall", "message", "email", "text", "tweet", "comment",
        "reply", "submit", "report", "block", "follow", "unfollow", "subscribe",
        "unsubscribe", "book", "reserve", "transfer"
    )

    private val STOP_WORDS = setOf(
        "stop", "stop it", "stop now", "stop that", "cancel", "cancel that", "cancel it",
        "abort", "halt", "never mind", "nevermind", "freeze", "quiet", "shut up",
        "توقف", "وقف", "قف", "اوقف", "كفى", "الغاء", "الغ", "اسكت", "اصمت", "بس", "خلاص",
        "ستوب", "كنسل", "الغي"
    )

    private val STOP_FILLERS = setOf(
        "it", "now", "that", "this", "please", "right", "immediately", "everything", "all",
        "الان", "هسه", "هسا", "حالا", "من", "فضلك", "يا", "سكاي", "skydroid", "بس", "كل", "شي", "الامر"
    )

    private val OPEN_PREFIX = Regex(
        "^(?:open|launch|start|(?:[اتين])?فتح|(?:[اتين])?شغل|تشغيل|اذهب\\s+الي|روح\\s+الي)\\s+(.+)$",
        RegexOption.IGNORE_CASE
    )

    private val CONNECTOR_TAIL = Regex(
        "(?:[\\s,،;:]+(?:and|then|or|to|for|ثم|وبعدها|بعدها|عشان|علشان|لكي|حتى|و))\\s*$",
        RegexOption.IGNORE_CASE
    )

    private val CONNECTOR_BEFORE_VERB = listOf(
        Regex("\\s+(?:and|then|or|to)\\s*$", RegexOption.IGNORE_CASE),
        Regex("\\s+(?:ثم|وبعدها|بعدها|عشان|علشان|لكي|حتى|و)\\s*$"),
        Regex("[,،;:]\\s*$")
    )

    /** Removes invisible characters and Arabic diacritics, keeps the user's words. */
    fun clean(raw: String): String {
        var s = raw.replace('\u0640', ' ')
        s = DIACRITICS.replace(s, "")
        s = INVISIBLES.replace(s, "")
        s = SPACES.replace(s, " ")
        return s.trim()
    }

    /** Normalizes spelling variants for matching only; the returned goal stays as spoken. */
    fun normalize(raw: String): String {
        var s = clean(raw).lowercase(Locale.ROOT)
        s = s.replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
        s = s.replace('ة', 'ه').replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي')
        return s
    }

    private fun stripLead(raw: String): String {
        var s = clean(raw)
        var changed = true
        while (changed) {
            changed = false
            for (r in WAKE_PREFIXES + POLITE_PREFIXES + LEAD_CONNECTORS) {
                val m = r.find(s)
                if (m != null && m.range.first == 0) {
                    s = s.substring(m.range.last + 1).trim()
                    changed = true
                }
            }
        }
        return s.trim(' ', ',', '،', ':', '-')
    }

    private fun arabicVerbRanges(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (stem in ARABIC_STEMS) {
            val rx = Regex(
                "(?:^|[\\s،,.!?;:])(?:و)?(?:ا|ت|ي|ن|أ|ب)?(?:$stem)(?=[\\s،,.!?;:]|$)"
            )
            rx.findAll(text).forEach { out.add(it.range) }
        }
        return out
    }

    private fun englishVerbRanges(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (verb in ENGLISH_VERBS) {
            val rx = Regex("(?<![\\p{L}])$verb(?![\\p{L}])", RegexOption.IGNORE_CASE)
            rx.findAll(text).forEach { out.add(it.range) }
        }
        return out
    }

    /** All action-verb matches, normalized and sorted. */
    fun verbRanges(raw: String): List<IntRange> {
        val text = normalize(stripLead(raw))
        return (arabicVerbRanges(text) + englishVerbRanges(text))
            .sortedBy { it.first }
            .distinctBy { it.first to it.last }
    }

    private fun containsRisk(raw: String): Boolean {
        val text = normalize(raw)
        for (stem in RISKY_STEMS) {
            val rx = Regex(
                "(?:^|[\\s،,.!?;:])(?:و)?(?:ا|ت|ي|ن|أ|ب)?(?:$stem)(?=[\\s،,.!?;:]|$)"
            )
            if (rx.containsMatchIn(text)) return true
        }
        for (word in RISKY_WORDS) {
            val rx = Regex("(?<![\\p{L}])$word(?![\\p{L}])", RegexOption.IGNORE_CASE)
            if (rx.containsMatchIn(text)) return true
        }
        return false
    }

    private fun connectorStart(text: String, verbStart: Int): Int {
        val before = text.substring(0, verbStart)
        var best = verbStart
        for (rx in CONNECTOR_BEFORE_VERB) {
            val m = rx.find(before) ?: continue
            if (m.range.first < best) best = m.range.first
        }
        // Arabic attaches the conjunction to the next word ("وانشر"): the verb
        // range starts at the waw itself, so cut just before it.
        if (verbStart > 0 && text[verbStart] == 'و' && text[verbStart - 1].isWhitespace()) {
            best = minOf(best, verbStart)
        }
        return best.coerceIn(0, text.length)
    }

    private fun trimTailConnector(text: String): String {
        var s = text.trim()
        while (true) {
            val m = CONNECTOR_TAIL.find(s) ?: break
            s = s.substring(0, m.range.first).trim()
        }
        return s.trimEnd(',', '،', ';', ':', '-', ' ')
    }

    private fun hasObject(clause: String, firstVerb: IntRange): Boolean {
        val after = clause.substring(firstVerb.last + 1).trim()
        if (after.isEmpty()) return false
        val words = after.split(WORD_SPLIT).filter { it.isNotBlank() }
        if (words.isEmpty()) return false
        val firstWord = words.first().lowercase(Locale.ROOT)
        // "open X" is valid even for a one-letter app name.
        if (firstWord == "x" || firstWord == "اكس") return true
        return after.length >= 3
    }

    /**
     * The first clause the agent may start on, or null when it is incomplete,
     * risky, or not a device command at all.
     */
    fun firstActionableClause(raw: String): String? {
        val text = stripLead(raw)
        if (text.isBlank()) return null
        val matches = verbRanges(text)
        if (matches.isEmpty()) return null
        val first = matches.first()
        // The request has to start with the action, not mention it later
        // ("I was thinking about the open button").
        if (first.first > 0) {
            val lead = text.substring(0, first.first).trim(' ', ',', '،', ':', '-')
            if (lead.any { it.isLetterOrDigit() }) return null
        }
        var end = text.length
        val second = matches.firstOrNull { it.first > first.last }
        if (second != null) {
            end = connectorStart(text, second.first)
        }
        var clause = text.substring(0, end)
        clause = trimTailConnector(clause)
        if (clause.isBlank()) return null
        val clauseMatches = verbRanges(clause)
        val clauseVerb = clauseMatches.firstOrNull() ?: return null
        if (!hasObject(clause, clauseVerb)) return null
        if (containsRisk(clause)) return null
        return clause
    }

    /** True when the whole utterance is a stop command, not a task ("stop the timer" stays a task). */
    fun isStop(raw: String): Boolean {
        val s = normalize(stripLead(raw))
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(SPACES, " ")
            .trim()
        if (s in STOP_WORDS) return true
        val parts = s.split(WORD_SPLIT).filter { it.isNotBlank() }
        if (parts.isEmpty()) return false
        // "stop it now", "توقف الآن": a stop word plus only filler words.
        if (parts.size <= 4 && parts.first() in STOP_WORDS && parts.drop(1).all { it in STOP_FILLERS }) return true
        return parts.size in 2..3 && parts.toSet().size == 1 && parts.first() in STOP_WORDS
    }

    /**
     * The app name after an "open ..." / "افتح ..." verb. Trailing purpose phrases
     * ("for dark mode"، "to call mom"، "عشان ترسل") are cut off at their connector, so
     * "open settings for dark mode" yields "settings".
     */
    fun openAppTarget(raw: String): String? {
        val text = trimTailConnector(stripLead(raw))
        if (text.isBlank()) return null
        val m = OPEN_PREFIX.find(normalize(text)) ?: return null
        // normalize() preserves string length for these scripts, so the group
        // offset maps back to the original text.
        val targetStart = m.groups[1]?.range?.first ?: return null
        var target = text.substring(targetStart.coerceAtMost(text.length)).trim()
        target = target.trim('"', '“', '”', '«', '»', '\'', ' ')
        target = target.replace(Regex("^(?:تطبيق|برنامج|app|application|the|my)\\s+", RegexOption.IGNORE_CASE), "").trim()
        target = target.replace(Regex("\\s+(?:من\\s+فضلك|please|app|application|تطبيق)$", RegexOption.IGNORE_CASE), "").trim()
        if (target.isBlank() || target.length > 48) return null
        val words = target.split(WORD_SPLIT).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 6) return null
        val cut = words.indexOfFirst {
            it.trim('.', ',', '،', '!', '?', '؟', ';', ':').lowercase(Locale.ROOT) in TASKY_WORDS
        }
        val nameWords = if (cut >= 0) words.subList(0, cut) else words
        if (nameWords.isEmpty() || nameWords.size > 4) return null
        val name = nameWords.joinToString(" ").trim('.', ',', '،', '!', '?', '؟', ';', ':', '"', '\'', ' ')
        if (name.isBlank()) return null
        val n = normalize(name)
        if (name.length < 2 && n != "x" && n != "اكس") return null
        return name
    }

    /** True when [raw] repeats the eager clause [clause], ignoring spelling variants. */
    fun containsClause(raw: String, clause: String): Boolean {
        val n = normalize(stripLead(raw))
        val c = normalize(stripLead(clause))
        return c.isNotBlank() && n.contains(c)
    }

    /** The part of the final transcript that came after the eager clause. */
    fun remainder(raw: String, eagerGoal: String): String? {
        val text = stripLead(raw)
        val goal = stripLead(eagerGoal)
        if (text.isBlank() || goal.isBlank()) return text.takeIf { it.isNotBlank() }
        val idx = normalize(text).indexOf(normalize(goal))
        if (idx < 0) return text.takeIf { normalize(it) != normalize(goal) }
        // The partial that started the task may have ended mid-word ("open whats" out of
        // "open whatsapp and send a message"). Skip the rest of that word.
        var end = (idx + goal.length).coerceAtMost(text.length)
        while (end < text.length && text[end].isLetterOrDigit()) end++
        var rest = text.substring(end).trim()
        rest = rest.trimStart(',', '،', ';', ':', '-', ' ')
        rest = rest.replace(Regex("^(?:and|then|or|ثم|وبعدها|بعدها|و)\\s+", RegexOption.IGNORE_CASE), "").trim()
        return rest.ifBlank { null }
    }

    /** A complete utterance that asks the device to do something. */
    fun looksLikeCommand(raw: String): Boolean {
        val text = stripLead(raw)
        if (text.isBlank()) return false
        if (isStop(text)) return true
        val words = text.split(WORD_SPLIT).filter { it.isNotBlank() }
        if (words.size < 2) return false
        return verbRanges(text).isNotEmpty()
    }

    /** Short steering words the user says to an already-running task ("لا، مو هذا"، "wait"). */
    private val GUIDANCE_MARKERS = setOf(
        "لا", "مو", "مش", "ليس", "خطا", "غلط", "بدل", "بدلا", "بالغلط", "ارجع", "رجوع",
        "انتظر", "استني", "شوي", "ببطء", "اسرع", "بسرعه", "ركز", "كمل", "اكمل", "تابع",
        "صح", "نعم", "ايه", "تمام", "طيب", "حسنا", "موافق", "الغي", "جرب", "جديد",
        "ثاني", "ثانيه", "هناك", "هنا", "فوق", "تحت", "يمين", "يسار", "الغ",
        "no", "not", "wrong", "instead", "back", "wait", "slow", "slower", "faster",
        "focus", "continue", "yes", "ok", "okay", "correct", "right", "retry", "try",
        "other", "again", "up", "down", "left", "next", "previous", "scroll", "cancel"
    )

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /**
     * True when a final transcript said while a task is already running should steer it.
     * Avoids feeding unrelated background chatter to the model: the text must look like a
     * command, be addressed to the assistant (wake word / polite prefix), or contain a short
     * steering word ("لا"، "wait"، "بدلاً"...).
     */
    fun looksLikeGuidance(raw: String): Boolean {
        val text = clean(raw)
        if (text.isBlank()) return false
        if (looksLikeCommand(text)) return true
        val stripped = stripLead(raw)
        if (stripped.isNotBlank() && normalize(stripped) != normalize(text)) return true
        return normalize(text).split(NON_WORD).any { it in GUIDANCE_MARKERS }
    }
}

/**
 * Decides, from a stream of partial transcripts, when the user has said enough to act.
 *
 * Only app-opening clauses are started eagerly. They are safe to repeat, and the target can
 * be verified against the installed apps locally before anything happens. Everything else
 * (sending, posting, deleting, even searching) waits for the final transcript, because the
 * rest of the sentence can still change what should be done. [resolveApp] answers whether a
 * spoken app name maps to an installed app.
 */
class EagerVoiceGate(private val resolveApp: (String) -> Boolean) {
    private var firedGoal: String? = null

    val goal: String? get() = firedGoal

    /** Returns the first safe, complete app-opening clause in [raw], once. */
    fun onPartial(raw: String): String? {
        if (firedGoal != null) return null
        val clause = EagerCommand.firstActionableClause(raw) ?: return null
        val target = EagerCommand.openAppTarget(clause) ?: return null
        if (!resolveApp(target)) return null
        firedGoal = clause
        return clause
    }

    fun reset() {
        firedGoal = null
    }
}
