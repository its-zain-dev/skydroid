package com.itszain.skydroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EagerCommandTest {

    @Test
    fun `arabic sentence is cut at the conjunction`() {
        val clause = EagerCommand.firstActionableClause("افتح تويتر وانشر تغريدة جديدة")
        assertEquals("افتح تويتر", clause)
    }

    @Test
    fun `english sentence is cut before and`() {
        val clause = EagerCommand.firstActionableClause("open twitter and post a new message")
        assertEquals("open twitter", clause)
    }

    @Test
    fun `polite prefixes are stripped`() {
        assertEquals(
            "افتح واتساب",
            EagerCommand.firstActionableClause("من فضلك افتح واتساب وأرسل رسالة لسالم")
        )
        assertEquals(
            "open settings",
            EagerCommand.firstActionableClause("please open settings and enable dark mode")
        )
        assertEquals(
            "تفتح تويتر",
            EagerCommand.firstActionableClause("أريدك أن تفتح تويتر")
        )
    }

    @Test
    fun `then connectors are trimmed`() {
        assertEquals(
            "open twitter",
            EagerCommand.firstActionableClause("open twitter then search cats")
        )
        assertEquals(
            "افتح تويتر",
            EagerCommand.firstActionableClause("افتح تويتر ثم ابحث عن القطط")
        )
    }

    @Test
    fun `risky or incomplete clauses are not started early`() {
        assertNull(EagerCommand.firstActionableClause("send a message to Salem"))
        assertNull(EagerCommand.firstActionableClause("delete all photos"))
        assertNull(EagerCommand.firstActionableClause("pay the bill"))
        assertNull(EagerCommand.firstActionableClause("open"))
        assertNull(EagerCommand.firstActionableClause("افتح"))
        assertNull(EagerCommand.firstActionableClause("ارسل رسالة لسالم"))
        assertNull(EagerCommand.firstActionableClause("I was thinking about the open button"))
        assertNull(EagerCommand.firstActionableClause("مرحبا كيف حالك"))
    }

    @Test
    fun `app opening first clause is safe before risky continuation`() {
        assertEquals(
            "open whatsapp",
            EagerCommand.firstActionableClause("open whatsapp and send a message to Salem")
        )
        assertEquals(
            "افتح الإعدادات",
            EagerCommand.firstActionableClause("افتح الإعدادات وفعّل الوضع الداكن")
        )
    }

    @Test
    fun `open app target extracts only the app name`() {
        assertEquals("تويتر", EagerCommand.openAppTarget("افتح تويتر"))
        assertEquals("الإعدادات", EagerCommand.openAppTarget("افتح تطبيق الإعدادات"))
        assertEquals("whatsapp", EagerCommand.openAppTarget("open whatsapp"))
        assertEquals("X", EagerCommand.openAppTarget("open X"))
        assertEquals("Settings", EagerCommand.openAppTarget("open the Settings app"))
        assertEquals("تويتر", EagerCommand.openAppTarget("تفتح تويتر"))
        assertEquals("twitter", EagerCommand.openAppTarget("open twitter and post"))
        assertEquals("settings", EagerCommand.openAppTarget("open settings for dark mode"))
        assertEquals("settings", EagerCommand.openAppTarget("open settings to enable dark mode"))
        assertEquals("whatsapp", EagerCommand.openAppTarget("open whatsapp to call mom"))
        assertEquals("واتساب", EagerCommand.openAppTarget("افتح واتساب عشان ترسل رسالة"))
        assertEquals("تويتر", EagerCommand.openAppTarget("افتح تويتر في المتصفح"))
        assertNull(EagerCommand.openAppTarget("open"))
        assertNull(EagerCommand.openAppTarget("افتح"))
    }

    @Test
    fun `purpose clauses are cut before the next verb`() {
        assertEquals(
            "open settings",
            EagerCommand.firstActionableClause("open settings to enable dark mode")
        )
        assertEquals(
            "افتح واتساب",
            EagerCommand.firstActionableClause("افتح واتساب عشان ترسل رسالة")
        )
    }

    @Test
    fun `common arabic commands are recognized`() {
        assertTrue(EagerCommand.looksLikeCommand("انقر على الإعدادات"))
        assertTrue(EagerCommand.looksLikeCommand("ارجع للخلف"))
        assertTrue(EagerCommand.looksLikeCommand("مرر لأسفل"))
        assertTrue(EagerCommand.looksLikeCommand("اكتب رسالة لسالم"))
        assertTrue(EagerCommand.looksLikeCommand("شغل يوتيوب"))
        assertTrue(EagerCommand.looksLikeCommand("توقف"))
    }

    @Test
    fun `containsClause tolerates spelling variants`() {
        assertTrue(EagerCommand.containsClause("افتح الإعدادات وفعل الوضع الداكن", "افتح الاعدادات"))
        assertTrue(EagerCommand.containsClause("Open Twitter and post", "open twitter"))
        assertFalse(EagerCommand.containsClause("افتح واتساب", "افتح تويتر"))
        assertFalse(EagerCommand.containsClause("", "open twitter"))
    }

    @Test
    fun `remainder returns only the rest of the sentence`() {
        assertEquals(
            "post a new message",
            EagerCommand.remainder("open twitter and post a new message", "open twitter")
        )
        assertEquals(
            "search cats",
            EagerCommand.remainder("open twitter then search cats", "open twitter")
        )
        assertEquals(
            "وانشر تغريدة",
            EagerCommand.remainder("افتح تويتر وانشر تغريدة", "افتح تويتر")
        )
        assertEquals(
            "send a message",
            EagerCommand.remainder("open whatsapp and send a message", "open whats")
        )
        assertNull(EagerCommand.remainder("open twitter", "open twitter"))
    }

    @Test
    fun `stop is recognized only for stop utterances`() {
        assertTrue(EagerCommand.isStop("توقف"))
        assertTrue(EagerCommand.isStop("أوقف"))
        assertTrue(EagerCommand.isStop("من فضلك توقف"))
        assertTrue(EagerCommand.isStop("خلاص"))
        assertTrue(EagerCommand.isStop("stop"))
        assertTrue(EagerCommand.isStop("Stop it now!"))
        assertTrue(EagerCommand.isStop("إلغاء"))
        assertFalse(EagerCommand.isStop("وقف التايمر"))
        assertFalse(EagerCommand.isStop("stop the timer"))
        assertFalse(EagerCommand.isStop("افتح تويتر"))
    }

    @Test
    fun `command detection`() {
        assertTrue(EagerCommand.looksLikeCommand("open twitter and post a message"))
        assertTrue(EagerCommand.looksLikeCommand("توقف"))
        assertTrue(EagerCommand.looksLikeCommand("افتح الإعدادات وفعّل الوضع الداكن"))
        assertFalse(EagerCommand.looksLikeCommand("مرحبا كيف حالك"))
        assertFalse(EagerCommand.looksLikeCommand("open"))
        assertFalse(EagerCommand.looksLikeCommand("شكرا جزيلا"))
    }

    @Test
    fun `guidance detection ignores background chatter`() {
        assertTrue(EagerCommand.looksLikeGuidance("لا مو هذا"))
        assertTrue(EagerCommand.looksLikeGuidance("wait"))
        assertTrue(EagerCommand.looksLikeGuidance("open the settings"))
        assertTrue(EagerCommand.looksLikeGuidance("يا سكاي افتح تويتر"))
        assertFalse(EagerCommand.looksLikeGuidance("شو أخبارك اليوم"))
        assertFalse(EagerCommand.looksLikeGuidance("الجو حلو اليوم"))
    }

    @Test
    fun `gate fires once for an installed app`() {
        val installed = setOf("twitter", "x", "تويتر")
        val gate = EagerVoiceGate { it in installed }

        assertNull(gate.onPartial("open twit"))
        assertNull(gate.onPartial("open nothing"))
        assertNull(gate.goal)

        assertEquals("open twitter", gate.onPartial("open twitter and post a new message"))
        assertEquals("open twitter", gate.goal)
        assertNull(gate.onPartial("open twitter and post a new message"))
        assertNull(gate.onPartial("open X"))

        gate.reset()
        assertNull(gate.goal)
        assertEquals("افتح تويتر", gate.onPartial("افتح تويتر وانشر تغريدة"))
        assertNotNull(gate.goal)
    }

    @Test
    fun `gate does not fire for non app commands`() {
        val gate = EagerVoiceGate { true }
        assertNull(gate.onPartial("send a message to Salem"))
        assertNull(gate.onPartial("search for cats"))
        assertNull(gate.onPartial("open"))
        assertNull(gate.goal)
    }
}
