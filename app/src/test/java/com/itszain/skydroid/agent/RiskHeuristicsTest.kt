package com.itszain.skydroid.agent

import com.itszain.skydroid.api.DecisionProtocol
import com.itszain.skydroid.core.StepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskHeuristicsTest {

    @Test
    fun `english sensitive labels are detected`() {
        assertTrue(RiskHeuristics.isSensitiveTarget("Send"))
        assertTrue(RiskHeuristics.isSensitiveTarget("Delete account"))
        assertTrue(RiskHeuristics.isSensitiveTarget("Place order"))
        assertFalse(RiskHeuristics.isSensitiveTarget("Next"))
        assertFalse(RiskHeuristics.isSensitiveTarget("Search"))
        assertFalse(RiskHeuristics.isSensitiveTarget(null, ""))
    }

    @Test
    fun `arabic sensitive labels are detected`() {
        assertTrue(RiskHeuristics.isSensitiveTarget("إرسال"))
        assertTrue(RiskHeuristics.isSensitiveTarget("حذف المحادثة"))
        assertTrue(RiskHeuristics.isSensitiveTarget("تسجيل الخروج"))
        assertFalse(RiskHeuristics.isSensitiveTarget("التالي"))
    }

    @Test
    fun `secret fields are detected in both languages`() {
        assertTrue(RiskHeuristics.isSecretField("Password"))
        assertTrue(RiskHeuristics.isSecretField("One-time code"))
        assertTrue(RiskHeuristics.isSecretField("رقم البطاقة"))
        assertTrue(RiskHeuristics.isSecretField("كلمة المرور"))
        assertFalse(RiskHeuristics.isSecretField("Search"))
        assertFalse(RiskHeuristics.isSecretField(null))
    }

    @Test
    fun `preview collapses whitespace and truncates`() {
        assertEquals("hello world", RiskHeuristics.preview("  hello\n\nworld  "))
        val long = "ا".repeat(200)
        val preview = RiskHeuristics.preview(long, max = 20)
        assertEquals(20, preview.length)
        assertTrue(preview.endsWith("…"))
    }

    @Test
    fun `guidance merge keeps newest text and caps length`() {
        assertEquals("a | b", RiskHeuristics.mergeGuidance("a", "b"))
        assertEquals("a", RiskHeuristics.mergeGuidance("a", "   "))
        val merged = RiskHeuristics.mergeGuidance("x".repeat(1400), "y".repeat(400))
        assertEquals(1500, merged.length)
        assertTrue(merged.endsWith("y"))
    }

    @Test
    fun `action labels are arabic`() {
        assertEquals("نقر", RiskHeuristics.actionLabel(DecisionProtocol.ACTION_TAP))
        assertEquals("كتابة", RiskHeuristics.actionLabel(DecisionProtocol.ACTION_TYPE_TEXT))
        assertEquals("زر الرجوع", RiskHeuristics.actionLabel(DecisionProtocol.ACTION_BACK))
    }

    @Test
    fun `history formatting includes change marker`() {
        val changed = RiskHeuristics.formatHistory(
            StepRecord(index = 2, actionCode = "tap", label = "نقر", detail = "n3 \"حفظ\"", outcome = "تم", changed = true)
        )
        assertTrue(changed.startsWith("#2 tap"))
        assertTrue(changed.contains("n3"))
        assertTrue(changed.contains("screen changed"))

        val unchanged = RiskHeuristics.formatHistory(
            StepRecord(index = 3, actionCode = "tap", label = "نقر", outcome = "تم", changed = false)
        )
        assertTrue(unchanged.contains("NO visible change"))
    }
}
