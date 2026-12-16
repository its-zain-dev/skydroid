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
}
