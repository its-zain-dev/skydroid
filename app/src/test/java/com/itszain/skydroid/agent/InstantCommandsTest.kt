package com.itszain.skydroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantCommandsTest {

    private fun matched(
        raw: String,
        lastScroll: InstantCommands.ScrollState? = null,
        nowMs: Long = 0L,
        currentApp: String? = null
    ): InstantCommands.Intent =
        requireNotNull(InstantCommands.match(raw, lastScroll, nowMs, currentApp)) {
            "Expected an instant command for: $raw"
        }

    @Test
    fun `scroll and page commands match in english and arabic`() {
        val down = matched("scroll down")
        assertEquals(InstantCommands.Kind.SCROLL, down.kind)
        assertEquals(InstantCommands.Direction.DOWN, down.direction)
        assertEquals(3, down.notches)

        val fiveUp = matched("scroll up 5 times")
        assertEquals(InstantCommands.Direction.UP, fiveUp.direction)
        assertEquals(5, fiveUp.notches)

        val pageDown = matched("page down")
        assertEquals(1.0, pageDown.pages, 0.001)

        val halfPage = matched("scroll down half a page")
        assertEquals(0.5, halfPage.pages, 0.001)

        val arDown = matched("مرر لأسفل")
        assertEquals(InstantCommands.Kind.SCROLL, arDown.kind)
        assertEquals(InstantCommands.Direction.DOWN, arDown.direction)

        val arPage = matched("الصفحة التالية")
        assertEquals(InstantCommands.Kind.SCROLL, arPage.kind)
        assertEquals(1.0, arPage.pages, 0.001)

        val arHalf = matched("نص صفحة")
        assertEquals(0.5, arHalf.pages, 0.001)

        val arUp = matched("مرر لأعلى")
        assertEquals(InstantCommands.Direction.UP, arUp.direction)
    }

    @Test
    fun `scroll helpers compute fractions and minimum pixel deltas`() {
        val pageUp = InstantCommands.Intent(
            kind = InstantCommands.Kind.SCROLL,
            direction = InstantCommands.Direction.UP,
            pages = -1.0
        )
        val (dir, fraction) = InstantCommands.scrollFraction(pageUp, null)
        assertEquals(InstantCommands.Direction.UP, dir)
        assertEquals(0.85, fraction, 0.001)

        val prev = InstantCommands.ScrollState(
            timestampMs = 1_000L,
            direction = InstantCommands.Direction.DOWN,
            fraction = 0.42
        )
        val repeat = InstantCommands.Intent(kind = InstantCommands.Kind.REPEAT_SCROLL, scale = 0.5)
        val (repeatDir, repeatFraction) = InstantCommands.scrollFraction(repeat, prev)
        assertEquals(InstantCommands.Direction.DOWN, repeatDir)
        assertEquals(0.21, repeatFraction, 0.001)

        assertEquals(40, InstantCommands.scaleDelta(10, 0.5))
        assertEquals(-80, InstantCommands.scaleDelta(-80, 1.0))
        assertEquals(0, InstantCommands.scaleDelta(0, 2.0))
    }

    @Test
    fun `repeat scroll honors repeat window and half scale`() {
        val prev = InstantCommands.ScrollState(timestampMs = 10_000L, direction = InstantCommands.Direction.DOWN, fraction = 0.5)

        val again = matched("again", prev, 14_000L)
        assertEquals(InstantCommands.Kind.REPEAT_SCROLL, again.kind)
        assertEquals(1.0, again.scale, 0.001)

        val littleMore = matched("a little more", prev, 15_000L)
        assertEquals(InstantCommands.Kind.REPEAT_SCROLL, littleMore.kind)
        assertEquals(0.5, littleMore.scale, 0.001)

        val arMore = matched("شوية زيادة", prev, 12_000L)
        assertEquals(InstantCommands.Kind.REPEAT_SCROLL, arMore.kind)
        assertEquals(0.5, arMore.scale, 0.001)

        val arAgain = matched("كمان", prev, 20_000L)
        assertEquals(InstantCommands.Kind.REPEAT_SCROLL, arAgain.kind)
        assertEquals(1.0, arAgain.scale, 0.001)

        assertNull(InstantCommands.match("again", prev, 30_000L))
        assertNull(InstantCommands.match("more"))
    }

    @Test
    fun `clicks and zoom and text entry match`() {
        assertEquals(InstantCommands.Kind.CLICK, matched("tap here").kind)
        assertEquals(InstantCommands.Kind.DOUBLE_CLICK, matched("double tap").kind)
        assertEquals(InstantCommands.Kind.DOUBLE_CLICK, matched("نقر مزدوج").kind)
        assertEquals(InstantCommands.Kind.LONG_PRESS, matched("long press").kind)
        assertEquals(InstantCommands.Kind.LONG_PRESS, matched("ضغط مطول").kind)
        assertEquals(InstantCommands.Kind.ZOOM_IN, matched("zoom in").kind)
        assertEquals(InstantCommands.Kind.ZOOM_OUT, matched("صغّر").kind)
    }

    @Test
    fun `browser only shortcuts require a browser app`() {
        assertNull(InstantCommands.match("reload", currentApp = "com.whatsapp"))
        assertNull(InstantCommands.match("new tab", currentApp = "com.whatsapp"))
        assertNull(InstantCommands.match("find on page", currentApp = "com.whatsapp"))

        assertEquals(InstantCommands.Kind.RELOAD, matched("reload", currentApp = "com.android.chrome").kind)
        assertEquals(InstantCommands.Kind.NEW_TAB, matched("تبويب جديد", currentApp = "org.mozilla.firefox").kind)
        assertEquals(InstantCommands.Kind.FIND, matched("find on page", currentApp = "com.brave.browser").kind)
    }

    @Test
    fun `global android shortcuts and device controls match`() {
        assertEquals(InstantCommands.Kind.BACK, matched("ارجع للخلف").kind)
        assertEquals(InstantCommands.Kind.HOME, matched("الشاشة الرئيسية").kind)
        assertEquals(InstantCommands.Kind.RECENTS, matched("التطبيقات الأخيرة").kind)
        assertEquals(InstantCommands.Kind.NOTIFICATIONS, matched("افتح الإشعارات").kind)
        assertEquals(InstantCommands.Kind.QUICK_SETTINGS, matched("الإعدادات السريعة").kind)
        assertEquals(InstantCommands.Kind.SCREENSHOT, matched("لقطة شاشة").kind)
        assertEquals(InstantCommands.Kind.VOLUME_UP, matched("ارفع الصوت").kind)
        assertEquals(InstantCommands.Kind.VOLUME_DOWN, matched("volume down").kind)
        assertEquals(InstantCommands.Kind.VOLUME_MUTE, matched("اكتم الصوت").kind)
        assertEquals(InstantCommands.Kind.TORCH_ON, matched("شغّل الفلاش").kind)
        assertEquals(InstantCommands.Kind.TORCH_OFF, matched("أطفئ الكشاف").kind)
        assertEquals(InstantCommands.Kind.ZOOM_IN, matched("كبّر").kind)
        assertEquals(InstantCommands.Kind.ZOOM_OUT, matched("zoom out").kind)
    }

    @Test
    fun `open url validates schemes and upgrades bare domains`() {
        val url = matched("open youtube.com.")
        assertEquals(InstantCommands.Kind.OPEN_URL, url.kind)
        assertEquals("https://youtube.com", url.text)

        val arUrl = matched("افتح google.com")
        assertEquals(InstantCommands.Kind.OPEN_URL, arUrl.kind)
        assertEquals("https://google.com", arUrl.text)

        val path = matched("open example.com/watch?v=1")
        assertEquals(InstantCommands.Kind.OPEN_URL, path.kind)
        assertEquals("https://example.com/watch?v=1", path.text)

        assertNull(InstantCommands.linkError("https://example.com"))
        assertNull(InstantCommands.linkError("mailto:user@example.com"))
        assertNotNull(InstantCommands.linkError("file:///etc/passwd"))
        assertNotNull(InstantCommands.linkError("javascript:alert(1)"))
        assertNull(InstantCommands.instantLink("Notes.app"))
        assertNull(InstantCommands.instantLink("com.whatsapp.w4b"))
    }

    @Test
    fun `open system options and apps vs multi step tasks`() {
        val wifi = matched("افتح الواي فاي")
        assertEquals(InstantCommands.Kind.OPEN_SYSTEM_OPTION, wifi.kind)
        assertEquals("wifi", wifi.systemOption)

        val bt = matched("open bluetooth settings")
        assertEquals(InstantCommands.Kind.OPEN_SYSTEM_OPTION, bt.kind)
        assertEquals("bluetooth", bt.systemOption)

        assertEquals("location", matched("افتح الموقع").systemOption)
        assertEquals("display", matched("open display settings").systemOption)

        val app = matched("افتح ديسكورد")
        assertEquals(InstantCommands.Kind.OPEN_APP, app.kind)
        assertEquals("ديسكورد", app.text)

        // Multi-step requests must return null so the full agent handles them.
        assertNull(InstantCommands.match("open whatsapp and send a message to Salem"))
        assertNull(InstantCommands.match("افتح تويتر وانشر تغريدة جديدة"))
        assertNull(InstantCommands.match("افتح واتساب وأرسل رسالة"))
        assertNull(InstantCommands.match("type a reply to Anna"))
    }

    @Test
    fun `literal type accepts quoted or simple text only`() {
        val quoted = matched("type \"hello world\"")
        assertEquals(InstantCommands.Kind.TYPE_TEXT, quoted.kind)
        assertEquals("hello world", quoted.text)

        val simple = matched("اكتب مرحبا")
        assertEquals(InstantCommands.Kind.TYPE_TEXT, simple.kind)
        assertEquals("مرحبا", simple.text)

        assertNull(InstantCommands.match("type a long email to my boss"))
    }

    @Test
    fun `voice yes and no confirmation helpers normalize arabic`() {
        assertTrue(InstantCommands.isYes("نعم"))
        assertTrue(InstantCommands.isYes("نفّذ"))
        assertTrue(InstantCommands.isYes("أوكي"))
        assertTrue(InstantCommands.isYes("Yes please!"))
        assertFalse(InstantCommands.isYes("open twitter"))

        assertTrue(InstantCommands.isNo("لا"))
        assertTrue(InstantCommands.isNo("إلغاء"))
        assertTrue(InstantCommands.isNo("Cancel"))
        assertFalse(InstantCommands.isNo("continue"))
    }
}
