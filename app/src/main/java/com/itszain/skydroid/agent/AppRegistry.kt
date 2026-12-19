package com.itszain.skydroid.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.Settings
import com.itszain.skydroid.api.AppOption
import java.text.Collator
import java.util.Locale

data class InstalledApp(
    val label: String,
    val packageName: String
)

class AppRegistry(private val context: Context) {
    @Volatile
    private var cached: List<InstalledApp>? = null

    /**
     * All launchable apps installed on the device (uncapped for local instant resolution).
     * Decisions API requests still cap their option list inside [appOptions].
     */
    fun installedApps(): List<InstalledApp> {
        cached?.let { return it }
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        val collator = Collator.getInstance(Locale("ar"))
        val apps = resolved.mapNotNull { ri ->
            val pkg = ri.activityInfo?.applicationInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val label = try {
                ri.loadLabel(pm).toString().trim()
            } catch (_: Throwable) {
                pkg
            }
            InstalledApp(label.ifBlank { pkg }, pkg)
        }.distinctBy { it.packageName }
            .sortedWith(compareBy(collator) { it.label.lowercase(Locale.ROOT) })
        cached = apps
        return apps
    }

    /** Clears the app cache (useful after installing/removing apps). */
    fun invalidate() {
        cached = null
    }

    /** App choices for the Gemini Decisions request (capped to stay inside API criteria limits). */
    fun appOptions(): List<AppOption> =
        installedApps()
            .take(MAX_DECISION_APPS)
            .mapIndexed { index, app -> AppOption("a$index", app.label.take(42), app.packageName) }

    /** Supplies installed app names to `gemini-transcribe-live-1` customVocabulary for accurate STT. */
    fun vocabularyHints(): List<String> {
        val base = listOf("SkyDroid", "سكاي درويد", "واتساب", "تويتر", "يوتيوب", "انستقرام", "تليجرام", "تيك توك", "الإعدادات")
        val installed = installedApps().map { it.label }.take(120)
        return (base + installed).distinct().take(150)
    }

    fun labelForPackage(pkg: String): String {
        if (pkg.isBlank()) return "الشاشة الرئيسية"
        installedApps().firstOrNull { it.packageName == pkg }?.let { return it.label }
        return try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Throwable) {
            pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    fun launch(pkg: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Opens a validated `http`/`https`/`mailto` URL (checked via [InstantCommands.linkError]). */
    fun openUrl(url: String): Boolean {
        if (InstantCommands.linkError(url) != null) return false
        return try {
            val intent = if (url.startsWith("mailto:", ignoreCase = true)) {
                Intent(Intent.ACTION_SENDTO, Uri.parse(url))
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Opens an Android Settings screen / device option directly with zero model call. */
    fun openSystemOption(option: String): Boolean {
        val action = when (option) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "security" -> Settings.ACTION_SECURITY_SETTINGS
            "notifications_settings" -> Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS
            "date" -> Settings.ACTION_DATE_SETTINGS
            "developer" -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "nfc" -> Settings.ACTION_NFC_SETTINGS
            "cast" -> Settings.ACTION_CAST_SETTINGS
            "privacy" -> Settings.ACTION_PRIVACY_SETTINGS
            "accounts" -> Settings.ACTION_SYNC_SETTINGS
            "settings" -> Settings.ACTION_SETTINGS
            else -> return false
        }
        return try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Throwable) {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun systemOptionLabel(option: String): String = when (option) {
        "wifi" -> "الواي فاي"
        "bluetooth" -> "البلوتوث"
        "display" -> "الشاشة والسطوع"
        "sound" -> "الصوت"
        "battery" -> "البطارية"
        "storage" -> "التخزين"
        "apps" -> "التطبيقات"
        "airplane" -> "وضع الطيران"
        "location" -> "الموقع"
        "data" -> "بيانات الجوال"
        "hotspot" -> "نقطة الاتصال"
        "language" -> "اللغة"
        "accessibility" -> "إمكانية الوصول"
        "security" -> "الأمان"
        "notifications_settings" -> "إعدادات الإشعارات"
        "date" -> "التاريخ والوقت"
        "developer" -> "خيارات المطور"
        "nfc" -> "NFC"
        "cast" -> "بث الشاشة"
        "privacy" -> "الخصوصية"
        "accounts" -> "الحسابات"
        else -> "الإعدادات"
    }

    /**
     * Maps ANY spoken/typed app name to an installed app without calling a model.
     * Supports:
     *  1. Exact label, full package name, or package suffix match across ALL installed apps.
     *  2. Broad Arabic/English aliases & brand renames ("تويتر" -> X, "واتساب" -> WhatsApp...).
     *  3. Known Android system packages even if hidden from the launcher.
     *  4. Token / prefix / contains fuzzy matching across labels and package segments.
     */
    fun resolve(query: String): InstalledApp? {
        val key = matchKey(query)
        if (key.isBlank()) return null
        val apps = installedApps()

        // 1. Exact label, full package name, or package-suffix match.
        apps.firstOrNull { matchKey(it.label) == key }?.let { return it }
        apps.firstOrNull {
            matchKey(it.packageName) == key ||
                matchKey(it.packageName.substringAfterLast('.')) == key
        }?.let { return it }

        // 2. Spoken aliases (Arabic / English / slang / renames).
        for (raw in ALIASES[key].orEmpty()) {
            val cand = matchKey(raw)
            if (cand.isEmpty()) continue
            apps.firstOrNull { matchKey(it.label) == cand }?.let { return it }
            // Single-letter aliases (X) must match exactly; longer ones may match package id.
            if (cand.length >= 3) {
                apps.firstOrNull { matchKey(it.label).contains(cand) }?.let { return it }
                apps.firstOrNull { it.packageName.contains(cand, ignoreCase = true) }?.let { return it }
            }
        }

        // 3. Known system packages that are not always exposed as launcher activities.
        val pkg = PACKAGES[key]
        if (pkg != null) {
            apps.firstOrNull { it.packageName == pkg }?.let { return it }
            try {
                context.packageManager.getApplicationInfo(pkg, 0)
                return InstalledApp(labelForPackage(pkg), pkg)
            } catch (_: Throwable) {
                // not installed
            }
        }

        // 4. Token / prefix / contains matching for names of 3+ chars across ALL installed apps.
        if (key.length >= 3) {
            apps.firstOrNull { matchKey(it.label).startsWith(key) }?.let { return it }
            apps.firstOrNull { app ->
                tokens(app.label).any { it == key || (key.length >= 4 && it.startsWith(key)) }
            }?.let { return it }
            apps.firstOrNull { matchKey(it.label).contains(key) }?.let { return it }
            if (key.length >= 4) {
                apps.firstOrNull { it.packageName.lowercase(Locale.ROOT).split('.').any { seg -> seg == key } }
                    ?.let { return it }
            }
        }
        return null
    }

    companion object {
        private const val MAX_DECISION_APPS = 200

        private fun matchKey(raw: String): String =
            EagerCommand.normalize(raw).replace(Regex("[^\\p{L}\\p{N}]+"), "")

        private fun tokens(raw: String): List<String> =
            EagerCommand.normalize(raw).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }

        private val RAW_ALIASES: Map<String, List<String>> = mapOf(
            // Social & Messaging
            "twitter" to listOf("x", "twitter"),
            "x" to listOf("x", "twitter"),
            "تويتر" to listOf("x", "twitter"),
            "إكس" to listOf("x", "twitter"),
            "اكس" to listOf("x", "twitter"),
            "twitterx" to listOf("x", "twitter"),
            "threads" to listOf("threads", "barcelona"),
            "ثريدز" to listOf("threads", "barcelona"),
            "bluesky" to listOf("bluesky"),
            "بلوسكاي" to listOf("bluesky"),
            "whatsapp" to listOf("whatsapp", "واتساب"),
            "واتساب" to listOf("whatsapp"),
            "واتس" to listOf("whatsapp"),
            "واتساب اعمال" to listOf("whatsapp business", "w4b"),
            "واتساب بزنس" to listOf("whatsapp business", "w4b"),
            "whatsapp business" to listOf("whatsapp business", "w4b"),
            "telegram" to listOf("telegram", "org.telegram"),
            "تلجرام" to listOf("telegram", "org.telegram"),
            "تليجرام" to listOf("telegram", "org.telegram"),
            "تلغرام" to listOf("telegram", "org.telegram"),
            "تليقرام" to listOf("telegram", "org.telegram"),
            "signal" to listOf("signal", "thoughtcrime"),
            "سيجنال" to listOf("signal"),
            "سيغنال" to listOf("signal"),
            "discord" to listOf("discord"),
            "ديسكورد" to listOf("discord"),
            "دسكورد" to listOf("discord"),
            "slack" to listOf("slack"),
            "سلاك" to listOf("slack"),
            "instagram" to listOf("instagram"),
            "انستقرام" to listOf("instagram"),
            "انستغرام" to listOf("instagram"),
            "انستجرام" to listOf("instagram"),
            "انستا" to listOf("instagram"),
            "facebook" to listOf("facebook", "katana"),
            "فيسبوك" to listOf("facebook", "katana"),
            "فيس" to listOf("facebook", "katana"),
            "messenger" to listOf("messenger", "orca"),
            "ماسنجر" to listOf("messenger", "orca"),
            "مسنجر" to listOf("messenger", "orca"),
            "snapchat" to listOf("snapchat"),
            "سناب" to listOf("snapchat"),
            "سنابشات" to listOf("snapchat"),
            "سناب شات" to listOf("snapchat"),
            "tiktok" to listOf("tiktok", "musically"),
            "تيكتوك" to listOf("tiktok", "musically"),
            "تيك توك" to listOf("tiktok", "musically"),
            "تيك" to listOf("tiktok", "musically"),
            "reddit" to listOf("reddit"),
            "ريديت" to listOf("reddit"),
            "رديت" to listOf("reddit"),
            "linkedin" to listOf("linkedin"),
            "لينكدإن" to listOf("linkedin"),
            "لينكد ان" to listOf("linkedin"),
            "pinterest" to listOf("pinterest"),
            "بنترست" to listOf("pinterest"),
            "بنتريست" to listOf("pinterest"),
            // Media & Entertainment
            "youtube" to listOf("youtube"),
            "يوتيوب" to listOf("youtube"),
            "youtube music" to listOf("yt music", "youtube music"),
            "يوتيوب ميوزك" to listOf("yt music", "youtube music"),
            "netflix" to listOf("netflix"),
            "نتفلكس" to listOf("netflix"),
            "نتفليكس" to listOf("netflix"),
            "spotify" to listOf("spotify"),
            "سبوتيفاي" to listOf("spotify"),
            "soundcloud" to listOf("soundcloud"),
            "ساوند كلاود" to listOf("soundcloud"),
            "ساوندكلاود" to listOf("soundcloud"),
            "twitch" to listOf("twitch"),
            "تويتش" to listOf("twitch"),
            "شاهد" to listOf("shahid"),
            "shahid" to listOf("shahid"),
            "anghami" to listOf("anghami"),
            "أنغامي" to listOf("anghami"),
            "انغامي" to listOf("anghami"),
            "shazam" to listOf("shazam"),
            "شازام" to listOf("shazam"),
            "vlc" to listOf("vlc"),
            "prime video" to listOf("prime video", "avod"),
            "برايم فيديو" to listOf("prime video", "avod"),
            "disney" to listOf("disney"),
            "ديزني" to listOf("disney"),
            "capcut" to listOf("capcut", "lemon.lvoverseas"),
            "كاب كات" to listOf("capcut"),
            "كابكات" to listOf("capcut"),
            "canva" to listOf("canva"),
            "كانفا" to listOf("canva"),
            // Google & Productivity & AI
            "google" to listOf("google", "quicksearchbox"),
            "جوجل" to listOf("google", "quicksearchbox"),
            "قوقل" to listOf("google", "quicksearchbox"),
            "play store" to listOf("play store", "vending"),
            "متجر بلاي" to listOf("play store", "vending"),
            "بلاي ستور" to listOf("play store", "vending"),
            "المتجر" to listOf("play store", "vending"),
            "chrome" to listOf("chrome"),
            "كروم" to listOf("chrome"),
            "جوجل كروم" to listOf("chrome"),
            "brave" to listOf("brave"),
            "بريف" to listOf("brave"),
            "firefox" to listOf("firefox"),
            "فايرفوكس" to listOf("firefox"),
            "edge" to listOf("edge", "emmx"),
            "ايدج" to listOf("edge", "emmx"),
            "المتصفح" to listOf("chrome", "samsung internet", "brave", "firefox", "browser"),
            "browser" to listOf("chrome", "samsung internet", "brave", "firefox", "browser"),
            "maps" to listOf("maps", "google maps"),
            "الخرائط" to listOf("maps", "google maps"),
            "خرائط" to listOf("maps", "google maps"),
            "خرائط جوجل" to listOf("maps", "google maps"),
            "waze" to listOf("waze"),
            "ويز" to listOf("waze"),
            "gmail" to listOf("gmail"),
            "جيميل" to listOf("gmail"),
            "outlook" to listOf("outlook"),
            "اوتلوك" to listOf("outlook"),
            "البريد" to listOf("gmail", "outlook", "mail"),
            "mail" to listOf("gmail", "outlook", "mail"),
            "drive" to listOf("drive", "google drive"),
            "درايف" to listOf("drive", "google drive"),
            "docs" to listOf("docs", "google docs"),
            "المستندات" to listOf("docs", "google docs"),
            "sheets" to listOf("sheets", "google sheets"),
            "جداول البيانات" to listOf("sheets", "google sheets"),
            "translate" to listOf("translate"),
            "الترجمة" to listOf("translate"),
            "ترجمة" to listOf("translate"),
            "ترجمة جوجل" to listOf("translate"),
            "calendar" to listOf("calendar"),
            "التقويم" to listOf("calendar"),
            "تقويم" to listOf("calendar"),
            "meet" to listOf("meet", "google meet"),
            "ميت" to listOf("meet", "google meet"),
            "zoom" to listOf("zoom"),
            "زوم" to listOf("zoom"),
            "teams" to listOf("teams"),
            "تيمز" to listOf("teams"),
            "notion" to listOf("notion"),
            "نوشن" to listOf("notion"),
            "chatgpt" to listOf("chatgpt", "openai"),
            "شات جي بي تي" to listOf("chatgpt", "openai"),
            "gemini" to listOf("gemini", "bard"),
            "جيميني" to listOf("gemini", "bard"),
            "جيمناي" to listOf("gemini", "bard"),
            "claude" to listOf("claude", "anthropic"),
            "كلود" to listOf("claude", "anthropic"),
            "github" to listOf("github"),
            "جيت هب" to listOf("github"),
            "قيت هب" to listOf("github"),
            "termux" to listOf("termux"),
            "تيرمكس" to listOf("termux"),
            // Shopping, Travel & Delivery
            "amazon" to listOf("amazon"),
            "أمازون" to listOf("amazon"),
            "امازون" to listOf("amazon"),
            "noon" to listOf("noon"),
            "نون" to listOf("noon"),
            "aliexpress" to listOf("aliexpress"),
            "علي إكسبريس" to listOf("aliexpress"),
            "علي اكسبريس" to listOf("aliexpress"),
            "shein" to listOf("shein"),
            "شي إن" to listOf("shein"),
            "شي ان" to listOf("shein"),
            "temu" to listOf("temu"),
            "تيمو" to listOf("temu"),
            "uber" to listOf("uber"),
            "أوبر" to listOf("uber"),
            "اوبر" to listOf("uber"),
            "careem" to listOf("careem"),
            "كريم" to listOf("careem"),
            "talabat" to listOf("talabat"),
            "طلبات" to listOf("talabat"),
            "hungerstation" to listOf("hungerstation"),
            "هنقرستيشن" to listOf("hungerstation"),
            "airbnb" to listOf("airbnb"),
            "booking" to listOf("booking"),
            "بوكينج" to listOf("booking"),
            // Finance, Learning & System
            "paypal" to listOf("paypal"),
            "باي بال" to listOf("paypal"),
            "binance" to listOf("binance"),
            "بينانس" to listOf("binance"),
            "duolingo" to listOf("duolingo"),
            "دولينجو" to listOf("duolingo"),
            "clock" to listOf("clock", "alarm"),
            "الساعة" to listOf("clock", "alarm"),
            "المنبه" to listOf("clock", "alarm"),
            "calculator" to listOf("calculator", "calc"),
            "الحاسبة" to listOf("calculator", "calc"),
            "حاسبة" to listOf("calculator", "calc"),
            "camera" to listOf("camera"),
            "الكاميرا" to listOf("camera"),
            "كاميرا" to listOf("camera"),
            "gallery" to listOf("gallery", "photos"),
            "المعرض" to listOf("gallery", "photos"),
            "الاستوديو" to listOf("gallery", "photos"),
            "الصور" to listOf("photos", "gallery"),
            "photos" to listOf("photos", "gallery"),
            "messages" to listOf("messages", "messaging"),
            "الرسائل" to listOf("messages", "messaging"),
            "رسائل" to listOf("messages", "messaging"),
            "phone" to listOf("phone", "dialer"),
            "الهاتف" to listOf("phone", "dialer"),
            "هاتف" to listOf("phone", "dialer"),
            "الاتصال" to listOf("phone", "dialer"),
            "contacts" to listOf("contacts"),
            "جهات الاتصال" to listOf("contacts"),
            "الاسماء" to listOf("contacts"),
            "notes" to listOf("notes", "keep", "samsung notes"),
            "الملاحظات" to listOf("notes", "keep", "samsung notes"),
            "ملاحظات" to listOf("notes", "keep", "samsung notes"),
            "keep" to listOf("keep", "google keep"),
            "files" to listOf("files", "my files", "file manager"),
            "الملفات" to listOf("files", "my files", "file manager"),
            "ملفات" to listOf("files", "my files", "file manager"),
            "مدير الملفات" to listOf("files", "my files", "file manager"),
            "weather" to listOf("weather"),
            "الطقس" to listOf("weather"),
            "طقس" to listOf("weather"),
            "recorder" to listOf("recorder", "voice recorder", "sound recorder"),
            "المسجل" to listOf("recorder", "voice recorder"),
            "مسجل الصوت" to listOf("recorder", "voice recorder")
        )

        /** Keyed by normalized (matchKey) aliases. */
        private val ALIASES: Map<String, List<String>> by lazy {
            RAW_ALIASES.mapKeys { matchKey(it.key) }
        }

        private val RAW_PACKAGES: Map<String, String> = mapOf(
            "settings" to "com.android.settings",
            "الإعدادات" to "com.android.settings",
            "إعدادات" to "com.android.settings",
            "الضبط" to "com.android.settings",
            "play store" to "com.android.vending",
            "chrome" to "com.android.chrome"
        )

        private val PACKAGES: Map<String, String> by lazy {
            RAW_PACKAGES.mapKeys { matchKey(it.key) }
        }
    }
}
