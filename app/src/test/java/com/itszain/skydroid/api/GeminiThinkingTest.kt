package com.itszain.skydroid.api

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GeminiThinkingTest {

    private fun level(model: String, key: String): String? {
        val config = GeminiThinking.configFor(model) ?: return null
        return (config[key] as? JsonPrimitive)?.content
    }

    @Test
    fun `gemini 2 flash turns thinking off`() {
        assertEquals("0", level("gemini-2.5-flash", "thinkingBudget"))
        assertNull(level("gemini-2.5-flash", "thinkingLevel"))
        assertNull(level("gemini-2.0-flash", "thinkingLevel"))
    }

    @Test
    fun `gemini 3 flash uses minimal and late 3_8 uses low`() {
        assertEquals("minimal", level("gemini-3-flash", "thinkingLevel"))
        assertEquals("minimal", level("gemini-3.5-flash", "thinkingLevel"))
        assertEquals("minimal", level("gemini-3.7-flash", "thinkingLevel"))
        assertEquals("low", level("gemini-3.8-flash", "thinkingLevel"))
    }

    @Test
    fun `gemini 4 uses low except no thinking models`() {
        assertEquals("low", level("gemini-4-flash", "thinkingLevel"))
        assertEquals("low", level("gemini-4-hydrogen", "thinkingLevel"))
        assertNull(level("gemini-4-live", "thinkingLevel"))
        assertNull(level("gemini-4-flash-image", "thinkingLevel"))
        assertNull(level("gemini-4-tts", "thinkingLevel"))
        assertNull(level("gemini-4-embedding", "thinkingLevel"))
        assertNull(level("gemini-4-decision", "thinkingLevel"))
    }

    @Test
    fun `non flash and decision models get no thinking config`() {
        assertNull(GeminiThinking.configFor("gemini-2.5-pro"))
        assertNull(GeminiThinking.configFor("gemini-3.5-pro"))
        assertNull(GeminiThinking.configFor("gemini-decision-2"))
        assertNull(GeminiThinking.configFor("gemini-decision-1"))
        assertNull(GeminiThinking.configFor("custom-model"))
    }

    @Test
    fun `output budget adds headroom only when thinking can spend tokens`() {
        val off = GeminiThinking.configFor("gemini-2.5-flash")
        val minimal = GeminiThinking.configFor("gemini-3.5-flash")
        val low = GeminiThinking.configFor("gemini-4-hydrogen")

        assertNotNull(off)
        assertNotNull(minimal)
        assertNotNull(low)

        assertEquals(1024, GeminiThinking.outputBudget(1024, off))
        assertEquals(1024, GeminiThinking.outputBudget(1024, minimal))
        assertEquals(1024, GeminiThinking.outputBudget(1024, null))
        assertEquals(1024 + GeminiThinking.THINKING_HEADROOM, GeminiThinking.outputBudget(1024, low))
        assertEquals(GeminiThinking.MAX_OUTPUT_CAP, GeminiThinking.outputBudget(32000, low))
        assertEquals(32768, GeminiThinking.outputBudget(32768, low))
    }

    @Test
    fun `config objects contain only the expected key`() {
        val off = GeminiThinking.configFor("gemini-2.5-flash")!!
        assertEquals(setOf("thinkingBudget"), off.keys)
        val low = GeminiThinking.configFor("gemini-4-hydrogen")!!
        assertEquals(setOf("thinkingLevel"), low.keys)
    }
}
