package com.itszain.skydroid.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Lowest-latency thinking configuration, ported from Freefall's Gemini provider.
 *
 * SkyDroid's control loop uses Gemini Decisions, which returns closed answers and never
 * generates text, so it has no thinking step at all. The only model that can think is the
 * Scribe text model used when an action needs a free-form string. For that model we ask for
 * the lowest thinking level the model supports:
 *
 *  - Gemini 2.x Flash: `thinkingBudget: 0` (thinking off)
 *  - Gemini 3.x Flash: `thinkingLevel: minimal` (3.8+ uses `low`, its minimum)
 *  - Gemini 4: `thinkingLevel: low` (its minimum; `minimal` is rejected)
 *  - decision/live/image/tts/embedding models: no thinking field at all
 *
 * Gemini counts thinking tokens against `maxOutputTokens`, so a thinking model gets a little
 * headroom. Unused output tokens are not billed, so the extra room is free.
 */
object GeminiThinking {
    const val THINKING_HEADROOM = 2048
    const val MAX_OUTPUT_CAP = 32768

    private val VERSION = Regex("gemini-(\\d+)(?:\\.(\\d+))?")
    private val NO_THINKING_TAGS = listOf("live", "image", "tts", "embedding", "decision")

    /** The `thinkingConfig` object for [model], or null when the model must not receive one. */
    fun configFor(model: String): JsonObject? {
        val name = model.lowercase(Locale.ROOT)
        val match = VERSION.find(name) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0

        if (major >= 4) {
            if (NO_THINKING_TAGS.any { it in name }) return null
            return buildJsonObject { put("thinkingLevel", "low") }
        }
        if ("flash" !in name) return null
        if (major < 3) return buildJsonObject { put("thinkingBudget", 0) }
        if (major == 3 && minor >= 8) return buildJsonObject { put("thinkingLevel", "low") }
        return buildJsonObject { put("thinkingLevel", "minimal") }
    }

    /**
     * `maxOutputTokens` for [maxTokens] visible tokens. No headroom is needed when thinking is
     * off (`thinkingBudget: 0`) or minimal; otherwise the model may spend tokens thinking.
     */
    fun outputBudget(maxTokens: Int, thinking: JsonObject?): Int {
        if (thinking == null) return maxTokens
        val budget = (thinking["thinkingBudget"] as? JsonPrimitive)?.contentOrNull
        val level = (thinking["thinkingLevel"] as? JsonPrimitive)?.contentOrNull
        if (budget == "0" || level == "minimal") return maxTokens
        return maxOf(maxTokens, minOf(maxTokens + THINKING_HEADROOM, MAX_OUTPUT_CAP))
    }
}
