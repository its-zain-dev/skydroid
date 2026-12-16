package com.itszain.skydroid.api

import org.junit.Assert.assertEquals
import org.junit.Test

class ApiKeySanitizeTest {

    @Test
    fun `keeps ascii letters digits dash and underscore`() {
        assertEquals("AIzaSyABC-123_x", sanitizeApiKey("AIzaSyABC-123_x"))
    }

    @Test
    fun `strips spaces newlines non breaking spaces and bidi marks`() {
        assertEquals("AIzaSyABC-123_x", sanitizeApiKey(" \u200fAIzaSyABC-123_x\u00a0\n\u200e\t"))
    }

    @Test
    fun `removes arabic characters and punctuation`() {
        assertEquals("", sanitizeApiKey("مفتاح: — مرحبا!"))
        assertEquals("abc", sanitizeApiKey("a\u200bb\u2066c"))
    }
}
