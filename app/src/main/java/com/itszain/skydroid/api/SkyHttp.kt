package com.itszain.skydroid.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class SkyApiException(
    val statusCode: Int,
    val apiMessage: String,
    val friendly: String
) : Exception(friendly)

/**
 * Removes whitespace, bidi marks and any other invisible characters that can sneak in when a key
 * is copied on an Arabic keyboard. Google API keys only contain ASCII letters, digits, '-' and '_'.
 */
fun sanitizeApiKey(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        if ((ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9') || ch == '-' || ch == '_') append(ch)
    }
}

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

internal object SkyHttp {
    const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(55, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .callTimeout(70, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun postJson(
        url: String,
        apiKey: String,
        body: String,
        callTimeoutSeconds: Long = 45,
        onCall: ((Call) -> Unit)? = null
    ): String {
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        val call = client.newBuilder()
            .callTimeout(callTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout((callTimeoutSeconds - 2).coerceAtLeast(1), TimeUnit.SECONDS)
            .build()
            .newCall(request)
        onCall?.invoke(call)
        try {
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val (apiMessage, friendly) = DecisionProtocol.parseErrorMessage(response.code, text)
                    throw SkyApiException(response.code, apiMessage, friendly)
                }
                return text
            }
        } catch (e: SkyApiException) {
            throw e
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val friendly = if (msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true)) {
                "انتهت مهلة الاتصال بخدمة Gemini. تحقق من الإنترنت ثم أعد المحاولة."
            } else {
                "تعذّر الاتصال بخدمة Gemini. تحقق من اتصالك بالإنترنت ثم أعد المحاولة."
            }
            throw SkyApiException(-1, msg.ifBlank { "network error" }, friendly)
        }
    }
}

class DecisionClient {
    suspend fun decide(apiKey: String, model: String, request: JsonObject): DecisionAnswers =
        withContext(Dispatchers.IO) {
            val body = DecisionProtocol.withModel(request, model).toString()
            val raw = SkyHttp.postJson("${SkyHttp.BASE_URL}/decisions", apiKey, body, callTimeoutSeconds = 40)
            try {
                DecisionProtocol.parseResponse(raw)
            } catch (t: Throwable) {
                throw SkyApiException(-2, t.message ?: "invalid response", "وصل رد غير متوقع من Gemini Decisions. أعد المحاولة.")
            }
        }

    /** Real connection test: throws [SkyApiException] when the key, model or endpoint is rejected. */
    suspend fun validateKey(apiKey: String, model: String) = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("input") {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", "SkyDroid connection test message. This is a connectivity check.")
                })
            }
            putJsonObject("questions") {
                putJsonObject("is_test") {
                    put("type", "choice")
                    put("instructions", "Is this message a connection test?")
                    putJsonObject("criteria") {
                        put("yes", "The message says it is a SkyDroid connectivity check.")
                        put("no", "The message is about anything else.")
                    }
                }
            }
        }.toString()
        val raw = SkyHttp.postJson("${SkyHttp.BASE_URL}/decisions", apiKey, body, callTimeoutSeconds = 25)
        try {
            DecisionProtocol.parseResponse(raw)
        } catch (t: Throwable) {
            throw SkyApiException(
                -2,
                t.message ?: "invalid response",
                "وصل رد غير متوقع من Gemini Decisions أثناء اختبار الاتصال."
            )
        }
        Unit
    }
}

data class ScribeResult(
    val text: String,
    val explanation: String
)

/**
 * The "typing module": Decisions cannot generate free-form strings, so when the reflex
 * layer chooses type_text we ask a text model for the exact string to type.
 */
class ScribeClient {
    suspend fun composeText(
        apiKey: String,
        model: String,
        prompt: String
    ): ScribeResult = withContext(Dispatchers.IO) {
        val thinking = GeminiThinking.configFor(model)
        var legacyError: SkyApiException? = null
        var raw: String? = null
        try {
            raw = SkyHttp.postJson(
                "${SkyHttp.BASE_URL}/models/$model:generateContent",
                apiKey,
                generateBody(prompt, thinking),
                callTimeoutSeconds = 50
            )
        } catch (e: SkyApiException) {
            if (e.statusCode == 400 && thinking != null) {
                // Some model/endpoint combinations reject thinkingConfig. Retry once
                // without it; the answer is still valid, only a little slower.
                try {
                    raw = SkyHttp.postJson(
                        "${SkyHttp.BASE_URL}/models/$model:generateContent",
                        apiKey,
                        generateBody(prompt, null),
                        callTimeoutSeconds = 50
                    )
                } catch (retry: SkyApiException) {
                    legacyError = retry
                }
            } else {
                legacyError = e
            }
        }
        val response = raw
        if (response != null) {
            val parsed = parseScribePayload(extractGenerateContentText(response))
            if (parsed != null) return@withContext parsed
            legacyError = SkyApiException(-2, "unparseable text model response", "تعذّر فهم رد نموذج الكتابة. أعد المحاولة.")
        }

        // Fallback: Interactions API (the newer recommended endpoint).
        try {
            val interactionBody = buildJsonObject {
                put("model", model)
                put("store", false)
                put("input", prompt)
                putJsonObject("response_format") {
                    put("type", "text")
                    put("mime_type", "application/json")
                    putJsonObject("schema") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("text") { put("type", "string") }
                            putJsonObject("explanation") { put("type", "string") }
                        }
                        putJsonArray("required") { add(JsonPrimitive("text")); add(JsonPrimitive("explanation")) }
                    }
                }
            }.toString()
            val raw = SkyHttp.postJson(
                "${SkyHttp.BASE_URL}/interactions",
                apiKey,
                interactionBody,
                callTimeoutSeconds = 50
            )
            val parsed = parseScribePayload(extractInteractionText(raw))
            if (parsed != null) return@withContext parsed
            throw SkyApiException(-2, "unparseable interaction response", "تعذّر فهم رد نموذج الكتابة. أعد المحاولة.")
        } catch (second: SkyApiException) {
            throw legacyError ?: second
        }
    }

    private fun generateBody(prompt: String, thinking: JsonObject?): String =
        buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { add(buildJsonObject { put("text", prompt) }) }
                })
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.25)
                put("maxOutputTokens", GeminiThinking.outputBudget(1024, thinking))
                if (thinking != null) put("thinkingConfig", thinking)
            }
        }.toString()

    private fun extractGenerateContentText(raw: String): String {
        val root = SkyJson.parseToJsonElement(raw).jsonObject
        val candidates = root["candidates"] as? JsonArray ?: return ""
        val parts = candidates.firstOrNull()?.jsonObject?.get("content")?.jsonObject?.get("parts") as? JsonArray ?: return ""
        return parts.joinToString("") { part ->
            val obj = part.jsonObject
            val isThought = (obj["thought"] as? JsonPrimitive)?.contentOrNull == "true"
            if (isThought) "" else (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        }
    }

    private fun extractInteractionText(raw: String): String {
        val root = SkyJson.parseToJsonElement(raw).jsonObject
        (root["output_text"] as? JsonPrimitive)?.contentOrNull?.let { return it }
        val builder = StringBuilder()
        (root["outputs"] as? JsonArray)?.forEach { el ->
            val obj = el as? JsonObject ?: return@forEach
            (obj["text"] as? JsonPrimitive)?.contentOrNull?.let { builder.append(it) }
            (obj["content"] as? JsonArray)?.forEach { block ->
                val b = block as? JsonObject ?: return@forEach
                if ((b["type"] as? JsonPrimitive)?.contentOrNull == "text") {
                    (b["text"] as? JsonPrimitive)?.contentOrNull?.let { builder.append(it) }
                }
            }
        }
        if (builder.isNotEmpty()) return builder.toString()
        (root["steps"] as? JsonArray)?.forEach { el ->
            val step = el as? JsonObject ?: return@forEach
            val type = (step["type"] as? JsonPrimitive)?.contentOrNull
            if (type == "model_output" || type == null) {
                (step["content"] as? JsonArray)?.forEach { block ->
                    val b = block as? JsonObject ?: return@forEach
                    (b["text"] as? JsonPrimitive)?.contentOrNull?.let { builder.append(it) }
                }
            }
        }
        return builder.toString()
    }

    private fun parseScribePayload(raw: String): ScribeResult? {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        if (cleaned.isEmpty()) return null
        return try {
            val obj = SkyJson.parseToJsonElement(cleaned).jsonObject
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val explanation = (obj["explanation"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            ScribeResult(text, explanation)
        } catch (_: Throwable) {
            null
        }
    }
}
