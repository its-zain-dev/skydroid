package com.itszain.skydroid.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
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
            .take(200)
        cached = apps
        return apps
    }

    fun appOptions(): List<AppOption> =
        installedApps().mapIndexed { index, app -> AppOption("a$index", app.label.take(42), app.packageName) }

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

    /**
     * Maps a spoken/typed app name to an installed app without calling a model. Handles
     * exact labels, package names, common Arabic/English aliases ("تويتر" → X, "واتساب" →
     * WhatsApp) and conservative prefix/contains matching for longer names.
     */
    fun resolve(query: String): InstalledApp? {
        val key = matchKey(query)
        if (key.isBlank()) return null
        val apps = installedApps()

        // 1. Exact label, full package name, or package-suffix match.
        apps.firstOrNull { matchKey(it.label) == key }?.let { return it }
        apps.firstOrNull { matchKey(it.packageName) == key || matchKey(it.packageName.substringAfterLast('.')) == key }
            ?.let { return it }

        // 2. Spoken aliases ("تويتر" → "X").
        for (raw in ALIASES[key].orEmpty()) {
            val cand = matchKey(raw)
            if (cand.isEmpty()) continue
            apps.firstOrNull { matchKey(it.label) == cand }?.let { return it }
            // Single-letter aliases (X) must match a label exactly; "contains x" would
            // otherwise hit unrelated packages such as com.termux.
            if (cand.length >= 3) {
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

        // 4. Conservative fuzzy matching for names of three or more characters.
        if (key.length >= 3) {
            apps.firstOrNull { matchKey(it.label).startsWith(key) }?.let { return it }
            apps.firstOrNull { matchKey(it.label).contains(key) }?.let { return it }
        }
        return null
    }

    companion object {
        private fun matchKey(raw: String): String =
            EagerCommand.normalize(raw).replace(Regex("[^\\p{L}\\p{N}]+"), "")

        private val RAW_ALIASES: Map<String, List<String>> = mapOf(
            "twitter" to listOf("x", "twitter"),
            "x" to listOf("x", "twitter"),
            "تويتر" to listOf("x", "twitter"),
            "إكس" to listOf("x", "twitter"),
            "twitterx" to listOf("x", "twitter"),
            "whatsapp" to listOf("whatsapp", "واتساب"),
            "واتساب" to listOf("whatsapp"),
            "واتس" to listOf("whatsapp"),
            "telegram" to listOf("telegram"),
            "تلجرام" to listOf("telegram"),
            "تليجرام" to listOf("telegram"),
            "تلغرام" to listOf("telegram"),
            "youtube" to listOf("youtube"),
            "يوتيوب" to listOf("youtube"),
            "instagram" to listOf("instagram"),
            "انستقرام" to listOf("instagram"),
            "انستغرام" to listOf("instagram"),
            "انستجرام" to listOf("instagram"),
            "انستا" to listOf("instagram"),
            "facebook" to listOf("facebook"),
            "فيسبوك" to listOf("facebook"),
            "فيس" to listOf("facebook"),
            "messenger" to listOf("messenger"),
            "ماسنجر" to listOf("messenger"),
            "google" to listOf("google"),
            "جوجل" to listOf("google"),
            "قوقل" to listOf("google"),
            "play store" to listOf("play store"),
            "بلاي ستور" to listOf("play store"),
            "netflix" to listOf("netflix"),
            "نتفلكس" to listOf("netflix"),
            "نتفليكس" to listOf("netflix"),
            "spotify" to listOf("spotify"),
            "سبوتيفاي" to listOf("spotify"),
            "tiktok" to listOf("tiktok"),
            "تيكتوك" to listOf("tiktok"),
            "تيك توك" to listOf("tiktok"),
            "snapchat" to listOf("snapchat"),
            "سناب" to listOf("snapchat"),
            "سنابشات" to listOf("snapchat"),
            "chrome" to listOf("chrome"),
            "كروم" to listOf("chrome"),
            "المتصفح" to listOf("chrome", "browser"),
            "maps" to listOf("maps"),
            "الخرائط" to listOf("maps"),
            "خرائط" to listOf("maps"),
            "gmail" to listOf("gmail"),
            "جيميل" to listOf("gmail"),
            "البريد" to listOf("gmail", "outlook"),
            "calendar" to listOf("calendar"),
            "التقويم" to listOf("calendar"),
            "تقويم" to listOf("calendar"),
            "clock" to listOf("clock"),
            "الساعة" to listOf("clock"),
            "calculator" to listOf("calculator"),
            "الحاسبة" to listOf("calculator"),
            "حاسبة" to listOf("calculator"),
            "camera" to listOf("camera"),
            "الكاميرا" to listOf("camera"),
            "كاميرا" to listOf("camera"),
            "gallery" to listOf("gallery", "photos"),
            "المعرض" to listOf("gallery", "photos"),
            "الصور" to listOf("photos", "gallery"),
            "messages" to listOf("messages"),
            "الرسائل" to listOf("messages"),
            "رسائل" to listOf("messages"),
            "phone" to listOf("phone", "dialer"),
            "الهاتف" to listOf("phone", "dialer"),
            "هاتف" to listOf("phone", "dialer"),
            "notes" to listOf("notes", "keep"),
            "الملاحظات" to listOf("notes", "keep"),
            "ملاحظات" to listOf("notes", "keep")
        )

        /** Keyed by normalized (matchKey) aliases. */
        private val ALIASES: Map<String, List<String>> by lazy {
            RAW_ALIASES.mapKeys { matchKey(it.key) }
        }

        private val RAW_PACKAGES: Map<String, String> = mapOf(
            "settings" to "com.android.settings",
            "الإعدادات" to "com.android.settings",
            "إعدادات" to "com.android.settings",
            "الضبط" to "com.android.settings"
        )

        private val PACKAGES: Map<String, String> by lazy {
            RAW_PACKAGES.mapKeys { matchKey(it.key) }
        }
    }
}
