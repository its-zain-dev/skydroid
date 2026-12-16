package com.itszain.skydroid.agent

import com.itszain.skydroid.api.DecisionProtocol
import com.itszain.skydroid.core.StepRecord

/**
 * Pure-Kotlin safety/text helpers shared by the agent engine (unit-testable without Android).
 */
object RiskHeuristics {

    private val ENGLISH_SENSITIVE = listOf(
        "send", "submit", "delete", "remove", "erase", "pay", "payment", "buy",
        "purchase", "checkout", "order", "transfer", "call", "dial", "share",
        "post", "publish", "tweet", "logout", "uninstall", "install", "block",
        "report", "confirm", "subscribe", "unsubscribe", "book", "reserve"
    ).map { Regex("\\b" + Regex.escape(it) + "\\b") }

    private val ENGLISH_PHRASES = listOf(
        "log out", "sign out", "place order", "factory reset", "sign in with",
        "clear data", "delete account"
    )

    private val ARABIC_SENSITIVE = listOf(
        "إرسال", "ارسال", "أرسل", "ارسل", "حذف", "احذف", "مسح", "امسح",
        "دفع", "ادفع", "شراء", "اشتر", "اطلب", "تحويل", "حوّل", "اتصال", "اتصل",
        "مشاركة", "شارك", "نشر", "انشر", "تغريد", "تسجيل الخروج", "اخرج",
        "إلغاء التثبيت", "تثبيت", "حظر", "إبلاغ", "ابلاغ", "تأكيد", "اشتراك",
        "إلغاء الاشتراك", "متابعة الحساب"
    )

    private val SECRET_ENGLISH = listOf(
        "password", "passcode", "passwd", "pin", "otp", "verification code",
        "verify code", "one time code", "one-time code", "cvv", "cvc", "card number",
        "credit card", "debit card", "security code", "recovery code", "backup code"
    ).map { Regex("\\b" + Regex.escape(it) + "\\b") }

    private val SECRET_ARABIC = listOf(
        "كلمة المرور", "كلمة السر", "الرقم السري", "رمز التحقق", "رمز الدخول",
        "رمز التأكيد", "رمز سري", "رقم البطاقة", "بطاقة الائتمان", "بطاقة مدى",
        "الرمز السري", "رمز التحقق المؤقت"
    )

    /** True when a control's label suggests an externally visible, destructive or committing action. */
    fun isSensitiveTarget(vararg parts: String?): Boolean {
        val hay = parts.filterNotNull().joinToString(" ").lowercase().trim()
        if (hay.isEmpty()) return false
        if (ARABIC_SENSITIVE.any { hay.contains(it) }) return true
        if (ENGLISH_PHRASES.any { hay.contains(it) }) return true
        return ENGLISH_SENSITIVE.any { it.containsMatchIn(hay) }
    }

    /** True when a text field seems to ask for a password, PIN, OTP or card number. */
    fun isSecretField(vararg parts: String?): Boolean {
        val hay = parts.filterNotNull().joinToString(" ").lowercase().trim()
        if (hay.isEmpty()) return false
        if (SECRET_ARABIC.any { hay.contains(it) }) return true
        return SECRET_ENGLISH.any { it.containsMatchIn(hay) }
    }

    fun preview(text: String, max: Int = 140): String {
        val oneLine = text.replace(Regex("\\s+"), " ").trim()
        return if (oneLine.length <= max) oneLine else oneLine.take(max - 1) + "…"
    }

    fun mergeGuidance(existing: String, newText: String): String {
        val add = newText.trim()
        if (add.isEmpty()) return existing
        val combined = if (existing.isBlank()) add else existing.trim() + " | " + add
        return if (combined.length <= 1500) combined else combined.takeLast(1500)
    }

    fun actionLabel(action: String): String = when (action) {
        DecisionProtocol.ACTION_TAP -> "نقر"
        DecisionProtocol.ACTION_LONG_PRESS -> "ضغط مطوّل"
        DecisionProtocol.ACTION_TYPE_TEXT -> "كتابة"
        DecisionProtocol.ACTION_PRESS_ENTER -> "زر الإدخال/الإرسال"
        DecisionProtocol.ACTION_SCROLL_DOWN -> "تمرير لأسفل"
        DecisionProtocol.ACTION_SCROLL_UP -> "تمرير لأعلى"
        DecisionProtocol.ACTION_SCROLL_LEFT -> "تمرير لليسار"
        DecisionProtocol.ACTION_SCROLL_RIGHT -> "تمرير لليمين"
        DecisionProtocol.ACTION_BACK -> "زر الرجوع"
        DecisionProtocol.ACTION_HOME -> "الشاشة الرئيسية"
        DecisionProtocol.ACTION_RECENTS -> "التطبيقات الأخيرة"
        DecisionProtocol.ACTION_OPEN_APP -> "فتح تطبيق"
        DecisionProtocol.ACTION_WAIT -> "انتظار"
        DecisionProtocol.ACTION_ASK_USER -> "سؤال المستخدم"
        DecisionProtocol.ACTION_DONE -> "إنهاء"
        else -> action
    }

    fun formatHistory(rec: StepRecord): String {
        val sb = StringBuilder()
        sb.append('#').append(rec.index).append(' ').append(rec.actionCode)
        val d = rec.detail
        if (!d.isNullOrBlank() && d != "-") sb.append('[').append(d).append(']')
        sb.append(" -> ").append(if (rec.outcome == "تم") "ok" else rec.outcome)
        when (rec.changed) {
            true -> sb.append(" (screen changed)")
            false -> sb.append(" (NO visible change)")
            null -> {}
        }
        return sb.toString()
    }
}
