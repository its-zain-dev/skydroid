package com.itszain.skydroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScribePromptTest {

    @Test
    fun `prompt includes goal guidance field text and visible texts`() {
        val prompt = ScribePrompt.build(
            goal = "ابحث عن أفضل تطبيقات أندرويد",
            guidance = "استخدم يوتيوب",
            appLabel = "يوتيوب",
            focusedFieldText = "",
            visibleTexts = listOf("بحث", "الرئيسية"),
            historyLines = listOf("#1 tap[n2] -> ok")
        )
        assertTrue(prompt.contains("ابحث عن أفضل تطبيقات أندرويد"))
        assertTrue(prompt.contains("استخدم يوتيوب"))
        assertTrue(prompt.contains("يوتيوب"))
        assertTrue(prompt.contains("بحث"))
        assertTrue(prompt.contains("#1 tap[n2] -> ok"))
        assertTrue(prompt.contains("\"text\""))
        assertTrue(prompt.contains("\"explanation\""))
    }

    @Test
    fun `prompt handles empty optional data`() {
        val prompt = ScribePrompt.build(
            goal = "اكتب مرحبا",
            guidance = null,
            appLabel = "رسائل",
            focusedFieldText = null,
            visibleTexts = emptyList(),
            historyLines = emptyList()
        )
        assertTrue(prompt.contains("(none)"))
        assertTrue(prompt.contains("(unknown)"))
    }

    @Test
    fun `literal fallback extracts straight quotes`() {
        assertEquals("مرحبا بالعالم", ScribePrompt.literalFallback("أرسل رسالة مكتوب فيها \"مرحبا بالعالم\" الآن"))
    }

    @Test
    fun `literal fallback extracts arabic guillemets`() {
        assertEquals("سأتأخر قليلاً", ScribePrompt.literalFallback("أرسل إلى سالم: «سأتأخر قليلاً»"))
    }

    @Test
    fun `literal fallback extracts curly quotes`() {
        assertEquals("Hello world", ScribePrompt.literalFallback("type “Hello world” in the search box"))
    }

    @Test
    fun `literal fallback returns null when there is no quoted text`() {
        assertNull(ScribePrompt.literalFallback("افتح الإعدادات وفعّل الوضع الداكن"))
    }
}
