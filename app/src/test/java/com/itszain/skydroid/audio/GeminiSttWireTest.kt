package com.itszain.skydroid.audio

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiSttWireTest {

    @Test
    fun `live setup uses documented transcription and automatic vad fields`() {
        val root = Json.parseToJsonElement(
            GeminiSttWire.liveSetupPayload(
                "gemini-transcribe-live-1",
                "",
                listOf("واتساب", "WhatsApp", "X", " ")
            )
        ).jsonObject
        val setup = root["setup"]!!.jsonObject
        assertEquals("models/gemini-transcribe-live-1", setup["model"]!!.jsonPrimitive.content)

        val modalities = setup["generationConfig"]!!.jsonObject["responseModalities"]!!.jsonArray
        assertEquals(listOf("TEXT"), modalities.map { it.jsonPrimitive.content })

        val transcription = setup["inputAudioTranscription"]!!.jsonObject
        assertEquals("VERBATIM", transcription["mode"]!!.jsonPrimitive.content)
        assertFalse("auto language must not pin a language", transcription.containsKey("languageCodes"))
        val vocab = transcription["customVocabulary"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("واتساب", "WhatsApp"), vocab)

        val realtime = setup["realtimeInputConfig"]!!.jsonObject
        assertFalse(realtime.containsKey("activityHandling"))
        val vad = realtime["automaticActivityDetection"]!!.jsonObject
        assertEquals("false", vad["disabled"]!!.jsonPrimitive.content)
        assertEquals("START_SENSITIVITY_HIGH", vad["startOfSpeechSensitivity"]!!.jsonPrimitive.content)
        assertEquals("END_SENSITIVITY_LOW", vad["endOfSpeechSensitivity"]!!.jsonPrimitive.content)
        assertEquals("150", vad["prefixPaddingMs"]!!.jsonPrimitive.content)
        assertEquals("480", vad["silenceDurationMs"]!!.jsonPrimitive.content)
    }

    @Test
    fun `explicit language is sent as a bcp47 hint`() {
        val setup = Json.parseToJsonElement(
            GeminiSttWire.liveSetupPayload("models/gemini-transcribe-live-1", "en-US", emptyList())
        ).jsonObject["setup"]!!.jsonObject
        assertEquals("models/gemini-transcribe-live-1", setup["model"]!!.jsonPrimitive.content)
        val codes = setup["inputAudioTranscription"]!!.jsonObject["languageCodes"]!!.jsonArray
        assertEquals(listOf("en-US"), codes.map { it.jsonPrimitive.content })
    }

    @Test
    fun `live audio uses audio blob instead of deprecated mediaChunks`() {
        val realtime = Json.parseToJsonElement(GeminiSttWire.liveAudioPayload("AQID", 16000))
            .jsonObject["realtimeInput"]!!.jsonObject
        assertFalse(realtime.containsKey("mediaChunks"))
        val audio = realtime["audio"]!!.jsonObject
        assertEquals("audio/pcm;rate=16000", audio["mimeType"]!!.jsonPrimitive.content)
        assertEquals("AQID", audio["data"]!!.jsonPrimitive.content)
    }

    @Test
    fun `auto flash prompt detects languages and forbids translation`() {
        val auto = GeminiSttWire.flashPrompt("")
        assertTrue(auto.contains("automatically", ignoreCase = true))
        assertTrue(auto.contains("never translate", ignoreCase = true))
        assertFalse(auto.contains("The speaker may use Arabic"))

        assertTrue(GeminiSttWire.flashPrompt("ar-SA").contains("The speaker may use Arabic"))
        assertTrue(GeminiSttWire.flashPrompt("en-US").contains("The speaker may use English"))
    }
}
