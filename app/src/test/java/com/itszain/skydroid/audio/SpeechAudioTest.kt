package com.itszain.skydroid.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SpeechAudioTest {

    private fun toneChunk(ms: Int = 30, amplitude: Int = 10_000, rate: Int = SpeechAudio.DEFAULT_RATE): ByteArray {
        val samples = rate * ms / 1000
        val out = ByteArray(samples * 2)
        for (i in 0 until samples) {
            val s = (sin(2.0 * PI * 440.0 * i / rate) * amplitude).toInt().coerceIn(-32768, 32767).toShort()
            out[i * 2] = (s.toInt() and 0xFF).toByte()
            out[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun silenceChunk(ms: Int = 30, rate: Int = SpeechAudio.DEFAULT_RATE): ByteArray =
        ByteArray((rate * ms / 1000) * 2)

    @Test
    fun `rmsDbfs handles silence and loud tones`() {
        assertEquals(-120.0, SpeechAudio.rmsDbfs(silenceChunk()), 0.01)
        val loud = SpeechAudio.rmsDbfs(toneChunk(amplitude = 16_000))
        assertTrue("Expected loud tone > -20 dBFS, got $loud", loud > -20.0)
        assertFalse(SpeechAudio.heardSpeech(silenceChunk(300)))
        assertTrue(SpeechAudio.heardSpeech(toneChunk(300, amplitude = 3_000)))
    }

    @Test
    fun `micLevelFromDbfs stays normalized between zero and one`() {
        assertEquals(0f, SpeechAudio.micLevelFromDbfs(-90.0), 0.001f)
        assertEquals(1f, SpeechAudio.micLevelFromDbfs(0.0), 0.001f)
        val mid = SpeechAudio.micLevelFromDbfs(-35.0)
        assertTrue(mid in 0.4f..0.6f)
    }

    @Test
    fun `cleanTranscript removes non speech tags`() {
        assertEquals("", SpeechAudio.cleanTranscript("[BLANK_AUDIO]"))
        assertEquals("", SpeechAudio.cleanTranscript("(coughing) ♪♪"))
        assertEquals("افتح واتساب", SpeechAudio.cleanTranscript("  [noise] افتح   واتساب (sigh) "))
        assertEquals("open youtube", SpeechAudio.cleanTranscript("*click* open youtube ♪"))
    }

    @Test
    fun `pcmToWav writes valid riff wave header`() {
        val pcm = toneChunk(ms = 100)
        val wav = SpeechAudio.pcmToWav(pcm, SpeechAudio.DEFAULT_RATE)
        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun `vad opens after speech and closes after hangover silence`() {
        val vad = EnergyVad(startMs = 90, hangoverMs = 500)
        var started = false
        var ended: VadEvent.End? = null

        repeat(4) {
            vad.feed(silenceChunk()).forEach { if (it is VadEvent.Start) started = true }
        }
        assertFalse(started)

        repeat(4) {
            vad.feed(toneChunk(amplitude = 8_000)).forEach { if (it is VadEvent.Start) started = true }
        }
        assertTrue(started)

        repeat(20) {
            vad.feed(silenceChunk()).forEach { if (it is VadEvent.End) ended = it }
        }
        assertTrue("Expected VAD to close utterance after ~500 ms silence", ended != null)
        assertTrue(ended!!.pcm.isNotEmpty())
    }

    @Test
    fun `vad escapes steady low noise after noiseEscapeMs`() {
        val vad = EnergyVad(startMs = 90, hangoverMs = 2000, noiseEscapeMs = 750)
        repeat(4) { vad.feed(toneChunk(amplitude = 15_000)) }
        assertTrue(vad.isActive)

        var ended = false
        repeat(35) {
            vad.feed(toneChunk(amplitude = 2_000)).forEach { if (it is VadEvent.End) ended = true }
        }
        assertTrue("Expected steady background noise to trigger noise escape", ended)
    }

    @Test
    fun `energy vad flush closes active utterance`() {
        val vad = EnergyVad(startMs = 90, hangoverMs = 5000)
        repeat(4) { vad.feed(toneChunk(amplitude = 8_000)) }
        assertTrue(vad.isActive)

        val events = vad.flush()
        assertEquals(1, events.size)
        val end = events.first() as VadEvent.End
        assertTrue(end.pcm.isNotEmpty())
        assertFalse(vad.isActive)
        assertTrue(vad.flush().isEmpty())
    }

    @Test
    fun `early speech detector starts on pause and discards when speech resumes`() {
        val early = EarlySpeechDetector(pauseMs = 250)
        repeat(3) {
            assertEquals(EarlySpeechDetector.Action.NONE, early.feed(toneChunk(amplitude = 8_000)))
        }
        var triggered = false
        repeat(10) {
            if (early.feed(silenceChunk()) == EarlySpeechDetector.Action.START_EARLY) triggered = true
        }
        assertTrue(triggered)
        assertTrue(early.hasValidSnapshot)

        val resumed = early.feed(toneChunk(amplitude = 6_000))
        assertEquals(EarlySpeechDetector.Action.DISCARD, resumed)
        assertFalse(early.hasValidSnapshot)
    }

    @Test
    fun `energy vad detects quiet speech above the adaptive floor`() {
        val vad = EnergyVad(
            marginDb = 8.0,
            minDb = -55.0,
            startMs = 90,
            hangoverMs = 500,
            initialNoiseDb = -65.0
        )
        repeat(4) { vad.feed(toneChunk(amplitude = 200)) }
        assertTrue("Expected quiet speech around -47 dBFS to open VAD", vad.isActive)
    }

    @Test
    fun `flash vad keeps softer speech after a loud opening without noise escape cutoff`() {
        val vad = EnergyVad(
            marginDb = 8.0,
            minDb = -55.0,
            startMs = 90,
            hangoverMs = 500,
            noiseEscapeMs = 0,
            maxUtteranceS = 20.0,
            initialNoiseDb = -65.0
        )
        repeat(4) { vad.feed(toneChunk(amplitude = 15_000)) }
        assertTrue(vad.isActive)

        var ended = false
        repeat(40) {
            vad.feed(toneChunk(amplitude = 2_000)).forEach { if (it is VadEvent.End) ended = true }
        }
        assertFalse("Softer speech after a loud peak must not trigger noise escape", ended)
        assertTrue(vad.isActive)

        repeat(20) {
            vad.feed(silenceChunk()).forEach { if (it is VadEvent.End) ended = true }
        }
        assertTrue(ended)
        assertFalse(vad.isActive)
    }

    @Test
    fun `early speech detector triggers at most once per utterance`() {
        val early = EarlySpeechDetector(pauseMs = 250)
        repeat(3) { early.feed(toneChunk(amplitude = 8_000)) }

        var triggers = 0
        repeat(10) {
            if (early.feed(silenceChunk()) == EarlySpeechDetector.Action.START_EARLY) triggers++
        }
        assertEquals(1, triggers)
        assertEquals(EarlySpeechDetector.Action.DISCARD, early.feed(toneChunk(amplitude = 8_000)))
        assertFalse(early.hasValidSnapshot)

        triggers = 0
        repeat(10) {
            if (early.feed(silenceChunk()) == EarlySpeechDetector.Action.START_EARLY) triggers++
        }
        assertEquals("A resumed utterance waits for its final VAD snapshot", 0, triggers)
        assertFalse(early.hasValidSnapshot)
    }
}
