package com.itszain.skydroid.audio

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Pure-Kotlin wire payloads for the Gemini streaming STT backends.
 *
 * Kept outside the Android classes so unit tests can verify the exact JSON sent to
 * `BidiGenerateContent` (Live) and `generateContent` (Flash VAD) without a device.
 */
object GeminiSttWire {
    const val LIVE_SILENCE_MS = 480
    const val LIVE_PREFIX_PADDING_MS = 150

    fun liveSetupPayload(
        model: String,
        languageCode: String,
        customVocabulary: List<String>
    ): String {
        val modelRes = if (model.startsWith("models/")) model else "models/$model"
        val vocab = customVocabulary
            .map { it.trim() }
            .filter { it.length in 2..40 }
            .distinct()
            .take(150)
        return buildJsonObject {
            putJsonObject("setup") {
                put("model", modelRes)
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add(JsonPrimitive("TEXT")) }
                }
                putJsonObject("inputAudioTranscription") {
                    put("mode", "VERBATIM")
                    if (languageCode.isNotBlank()) {
                        putJsonArray("languageCodes") { add(JsonPrimitive(languageCode)) }
                    }
                    if (vocab.isNotEmpty()) {
                        putJsonArray("customVocabulary") { vocab.forEach { add(JsonPrimitive(it)) } }
                    }
                }
                // Hybrid-friendly automatic endpointing: server detects speech starts and
                // ends quickly after silence, with a small look-back so the first syllable
                // is not clipped. Do not disable automatic VAD: audioStreamEnd is not sent.
                putJsonObject("realtimeInputConfig") {
                    putJsonObject("automaticActivityDetection") {
                        put("disabled", false)
                        put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                        put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                        put("prefixPaddingMs", LIVE_PREFIX_PADDING_MS)
                        put("silenceDurationMs", LIVE_SILENCE_MS)
                    }
                }
            }
        }.toString()
    }

    /** Raw PCM16LE mono chunk for Live transcription; the API rejects/deprecates mediaChunks. */
    fun liveAudioPayload(
        base64Pcm: String,
        sampleRate: Int = SpeechAudio.DEFAULT_RATE
    ): String = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject("audio") {
                put("mimeType", "audio/pcm;rate=$sampleRate")
                put("data", base64Pcm)
            }
        }
    }.toString()

    /**
     * Language-agnostic unless the user explicitly pinned a language, so English commands
     * are not forced into Arabic script and mixed Arabic/English speech stays intact.
     */
    fun flashPrompt(languageCode: String): String {
        val prefix = when (languageCode.trim().lowercase().substringBefore('-')) {
            "ar" -> "The speaker may use Arabic, including English app names and commands. "
            "en" -> "The speaker may use English, including Arabic app names. "
            else -> "Detect the spoken language automatically, including Arabic, English, and mixed speech. "
        }
        return prefix +
            "Transcribe this audio verbatim in the language actually spoken. " +
            "Preserve English words when they are spoken in English, never translate, " +
            "and return only the spoken words, or an empty string if there is no speech."
    }
}
