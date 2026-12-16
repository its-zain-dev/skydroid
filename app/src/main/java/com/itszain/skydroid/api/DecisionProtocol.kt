package com.itszain.skydroid.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One selectable target derived from an accessibility node. */
data class NodeOption(
    val id: String,
    val promptLine: String,
    val criteria: String
)

data class AppOption(
    val id: String,
    val label: String,
    val packageName: String
)

data class DecisionStepInput(
    val goal: String,
    val guidance: String?,
    val stepNumber: Int,
    val maxSteps: Int,
    val elapsedMs: Long,
    val appLabel: String,
    val appPackage: String,
    val orientation: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val fastest: Boolean,
    val imageBase64: String,
    val imageResolution: String,
    val nodeOptions: List<NodeOption>,
    val contextLines: List<String> = emptyList(),
    val grid: GridSpec,
    val apps: List<AppOption>,
    val historyLines: List<String>,
    val noChangeStreak: Int,
    val advice: String? = null
)

data class DecisionAnswers(
    val progress: String?,
    val progressConfidence: Double?,
    val nextAction: String?,
    val nextActionConfidence: Double?,
    val target: String?,
    val targetConfidence: Double?,
    val zoom: String?,
    val zoomConfidence: Double?,
    val appChoice: String?,
    val risk: String?,
    val riskConfidence: Double?,
    val rawJson: String? = null
) {
    val isGoalReached: Boolean get() = progress == "goal_reached"
    val isBlocked: Boolean get() = progress == "blocked_need_user" || progress == "cannot"
    val needsConfirmation: Boolean get() = risk == "confirm"
    val isRefused: Boolean get() = risk == "refuse"
}

internal val SkyJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
}

object DecisionProtocol {
    const val ACTION_TAP = "tap"
    const val ACTION_LONG_PRESS = "long_press"
    const val ACTION_TYPE_TEXT = "type_text"
    const val ACTION_PRESS_ENTER = "press_enter"
    const val ACTION_SCROLL_DOWN = "scroll_down"
    const val ACTION_SCROLL_UP = "scroll_up"
    const val ACTION_SCROLL_LEFT = "scroll_left"
    const val ACTION_SCROLL_RIGHT = "scroll_right"
    const val ACTION_BACK = "press_back"
    const val ACTION_HOME = "press_home"
    const val ACTION_RECENTS = "press_recents"
    const val ACTION_OPEN_APP = "open_app"
    const val ACTION_WAIT = "wait"
    const val ACTION_ASK_USER = "ask_user"
    const val ACTION_DONE = "done"

    val ALL_ACTIONS = listOf(
        ACTION_TAP, ACTION_LONG_PRESS, ACTION_TYPE_TEXT, ACTION_PRESS_ENTER,
        ACTION_SCROLL_DOWN, ACTION_SCROLL_UP, ACTION_SCROLL_LEFT, ACTION_SCROLL_RIGHT,
        ACTION_BACK, ACTION_HOME, ACTION_RECENTS, ACTION_OPEN_APP, ACTION_WAIT,
        ACTION_ASK_USER, ACTION_DONE
    )

    const val PROGRESS_GOAL_REACHED = "goal_reached"
    const val PROGRESS_IN_PROGRESS = "in_progress"
    const val PROGRESS_BLOCKED = "blocked_need_user"
    const val PROGRESS_CANNOT = "cannot"

    const val RISK_SAFE = "safe"
    const val RISK_CONFIRM = "confirm"
    const val RISK_REFUSE = "refuse"

    private const val MAX_APPS = 200

    /** Builds the full Decisions API request body (input + questions). */
    fun buildRequest(input: DecisionStepInput): JsonObject = buildJsonObject {
        put("model", "") // filled by client; kept empty here so the protocol stays model-agnostic
        putJsonArray("input") {
            add(buildJsonObject {
                put("type", "text")
                put("text", buildContextText(input))
            })
            add(buildJsonObject {
                put("type", "image")
                put("data", input.imageBase64)
                put("mime_type", "image/jpeg")
                put("resolution", input.imageResolution)
            })
        }
        putJsonObject("questions") {
            putJsonObject("progress") {
                put("type", "choice")
                put("instructions", "What is the current status of the user's goal on the current screen? Judge strictly from what is visible and the action history.")
                putJsonObject("criteria") {
                    put(PROGRESS_GOAL_REACHED, "The user's goal is already fully accomplished and visible on this screen (or the requested information/result is clearly shown). No further action or confirmation is needed.")
                    put(PROGRESS_IN_PROGRESS, "The goal is not finished yet and another UI action can move it forward from this screen.")
                    put(PROGRESS_BLOCKED, "Progress now requires the user: login, password, OTP, CAPTCHA, payment details, missing personal information, an ambiguous choice, or the needed app/content is unavailable.")
                    put(PROGRESS_CANNOT, "The goal is unsafe, disallowed, impossible on Android, or is not a device-control task at all.")
                }
            }
            putJsonObject("next_action") {
                put("type", "choice")
                put("instructions", "Which single next action should SkyDroid execute on this screen to advance the user's goal? Choose type_text directly on a field to enter text into it. Do not repeat an action that just produced no visible change.")
                putJsonObject("criteria") {
                    put(ACTION_TAP, "Tap/click the chosen target once: open an item, press a button, toggle a switch, select a tab or focus a field.")
                    put(ACTION_LONG_PRESS, "Press and hold the chosen target, e.g. to open a context menu, select text, or drag.")
                    put(ACTION_TYPE_TEXT, "Type or replace text in the chosen input field. SkyDroid's typing module writes the exact text for the goal; no need to focus the field first.")
                    put(ACTION_PRESS_ENTER, "Press the keyboard Enter/Search/Send/Go key for the currently focused field to submit a search or message. Target is ignored.")
                    put(ACTION_SCROLL_DOWN, "Reveal content further down the page/list: swipe the finger upward on the chosen scrollable area (or screen center).")
                    put(ACTION_SCROLL_UP, "Reveal content further up the page/list: swipe the finger downward on the chosen scrollable area (or screen center).")
                    put(ACTION_SCROLL_RIGHT, "Reveal content to the right (e.g. horizontal carousels or tabs): swipe finger leftward on the chosen area.")
                    put(ACTION_SCROLL_LEFT, "Reveal content to the left (e.g. horizontal carousels or tabs): swipe finger rightward on the chosen area.")
                    put(ACTION_BACK, "Press Android Back: close the keyboard/dialog/menu or return to the previous screen. Target is ignored.")
                    put(ACTION_HOME, "Go to the Android home screen. Target is ignored.")
                    put(ACTION_RECENTS, "Open the recent-apps overview. Target is ignored.")
                    put(ACTION_OPEN_APP, "Launch or switch to an installed app chosen by the app_choice question. Target is ignored.")
                    put(ACTION_WAIT, "Touch nothing and wait for loading, animation, or a network response. Use this whenever the screen shows a spinner, skeleton, dimmed overlay, disabled controls or another transitional state; reassess on the next screen. Target is ignored.")
                    put(ACTION_ASK_USER, "Stop and ask the user for missing information, a decision, or to do a step manually. Use when blocked or ambiguous.")
                    put(ACTION_DONE, "Stop immediately because the goal is complete or cannot/should not proceed. Target is ignored.")
                }
            }
            putJsonObject("target") {
                put("type", "choice")
                put("instructions", TARGET_INSTRUCTIONS)
                putJsonObject("criteria") {
                    input.nodeOptions.forEach { put(it.id, it.criteria) }
                    input.grid.cells.forEach { cell ->
                        put(cell.id, "Screen grid cell row ${cell.row + 1} of ${input.grid.rows}, column ${cell.col + 1} of ${input.grid.cols}: normalized box x ${cell.x0}-${cell.x1}, y ${cell.y0}-${cell.y1} (0-1000).")
                    }
                }
            }
            putJsonObject("target_zoom") {
                put("type", "choice")
                put("instructions", "If the chosen target is a grid cell (g...), which one of its 3x3 sub-cells contains the target element's center? Use the screenshot. If the chosen target is an accessibility node (n...), or the action needs no target, choose mc.")
                putJsonObject("criteria") {
                    put("tl", "Top-left third of the target grid cell.")
                    put("tc", "Top-center third of the target grid cell.")
                    put("tr", "Top-right third of the target grid cell.")
                    put("ml", "Middle-left third of the target grid cell.")
                    put("mc", "Middle-center third (or an accessibility node target / no target).")
                    put("mr", "Middle-right third of the target grid cell.")
                    put("bl", "Bottom-left third of the target grid cell.")
                    put("bc", "Bottom-center third of the target grid cell.")
                    put("br", "Bottom-right third of the target grid cell.")
                }
            }
            if (input.apps.isNotEmpty()) {
                putJsonObject("app_choice") {
                    put("type", "choice")
                    put("instructions", "Only if next_action is open_app: which installed app should be opened? Otherwise choose none.")
                    putJsonObject("criteria") {
                        put("none", "Not opening an app now (any other action), or the needed app is not listed.")
                        input.apps.take(MAX_APPS).forEach { app ->
                            put(app.id, "Open ${app.label} (package ${app.packageName}).")
                        }
                    }
                }
            }
            putJsonObject("risk") {
                put("type", "choice")
                put("instructions", "Classify the risk of the single next action you selected in next_action (with its target) at this moment. Judge the concrete next action, not later steps. Composing a message without sending is safe; tapping Send is confirm. Entering passwords/OTPs or paying is refuse.")
                putJsonObject("criteria") {
                    put(RISK_SAFE, "Routine, reversible UI navigation or input: opening apps, scrolling, tapping navigation/controls, searching, typing non-sensitive text, changing benign settings, or composing a message without sending it.")
                    put(RISK_CONFIRM, "Externally visible, destructive, or commitment actions: sending/posting/sharing a message, email, comment, or call; deleting or clearing data; buying/ordering; accepting permission prompts; installing/uninstalling apps; changing privacy, account, notification, or device settings that meaningfully affect the user or others; logging out.")
                    put(RISK_REFUSE, "Strictly off-limits for SkyDroid: making payments/transfers, entering bank/card numbers, passwords, PINs, OTPs or recovery codes, changing Google/account/device security credentials, factory reset, or clearly harmful/illegal actions. The user must do these personally.")
                }
            }
        }
    }

    private const val TARGET_INSTRUCTIONS =
        "Which target should the selected next_action use? Prefer an accessibility node ID (n...) when that listed element is the element to act on. Otherwise pick the single screen grid cell (g...) that contains the center of the desired visual element; target_zoom will refine it. For scroll actions pick the center of the scrollable area/content. For actions that ignore the target, pick the center-most cell (or any node)."

    private fun buildContextText(input: DecisionStepInput): String = buildString {
        appendLine("You are SkyDroid, a fast Android device-control agent. You only answer closed-ended questions about the current screen; you never write prose.")
        appendLine("The attached image is the live device screen. Screen coordinates are normalized 0..1000 (x to the right, y downward). The accessibility tree below lists interactive/important elements.")
        appendLine()
        appendLine("USER GOAL:")
        appendLine(input.goal.trim())
        appendLine()
        val guidance = input.guidance?.trim().orEmpty()
        if (guidance.isNotEmpty()) {
            appendLine("LATEST USER GUIDANCE (follow this over the original plan when relevant):")
            appendLine(guidance)
            appendLine()
        }
        appendLine("STEP: ${input.stepNumber} of ${input.maxSteps}   ELAPSED: ${input.elapsedMs / 1000.0}s")
        appendLine("CURRENT APP: ${input.appLabel} (${input.appPackage})")
        appendLine("SCREEN: ${input.orientation}, ${input.screenWidth}x${input.screenHeight}px, grid ${input.grid.cols}x${input.grid.rows}")
        appendLine("SPEED MODE: ${if (input.fastest) "Fastest (minimal latency)" else "Default"}")
        if (input.noChangeStreak > 0) {
            appendLine("WARNING: the last ${input.noChangeStreak} action(s) produced no visible screen change. Do not repeat the same action; try a different target, scroll, press back, or ask the user.")
        }
        if (!input.advice.isNullOrBlank()) {
            appendLine("COACH NOTE: ${input.advice}")
        }
        appendLine()
        appendLine("ACTION HISTORY (oldest to newest):")
        if (input.historyLines.isEmpty()) appendLine("- (none yet)")
        else input.historyLines.takeLast(12).forEach { appendLine("- $it") }
        appendLine()
        appendLine("ACCESSIBILITY NODES (prefer a matching node ID over a grid cell; coordinates are normalized 0-1000):")
        if (input.nodeOptions.isEmpty()) appendLine("(none available)")
        else input.nodeOptions.forEach { appendLine(it.promptLine) }
        if (input.contextLines.isNotEmpty()) {
            appendLine()
            appendLine("VISIBLE TEXTS (context only, not target IDs; use the accessibility node or grid cell nearest to them):")
            input.contextLines.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("RULES:")
        appendLine("- Pick the single best next_action for the current screen; then its target and zoom, the app if opening one, and the risk of that next action.")
        appendLine("- If the goal is already fully done, choose progress=${PROGRESS_GOAL_REACHED} and next_action=${ACTION_DONE}. Do not loop.")
        appendLine("- If login, password, OTP, CAPTCHA, payment, missing info, or an ambiguous choice blocks progress, choose progress=${PROGRESS_BLOCKED} and next_action=${ACTION_ASK_USER}.")
        appendLine("- Typing passwords, PINs, OTPs, card numbers or making payments is off-limits: mark risk=${RISK_REFUSE} and choose ${ACTION_ASK_USER}.")
        appendLine("- Prefer type_text with the field as target over tapping the field first. Use press_enter afterwards when the task needs submitting.")
        appendLine("- The screenshot is captured after the previous action had time to settle. The device may still be slow: if the screen looks like a loading/transitional state, choose next_action=wait instead of tapping repeatedly.")
        appendLine("- Never repeat an action that the action history marks as repeated, blocked as a duplicate, or unchanged; switch to a genuinely different target/action or ask_user.")
        appendLine("- Some actions (back, home, recents, wait, open_app, done, ask_user, press_enter) ignore the target; still choose a valid target ID.")
    }

    /** Parses a Decisions API response body. Throws IllegalArgumentException when malformed. */
    fun parseResponse(body: String): DecisionAnswers {
        val root = SkyJson.parseToJsonElement(body).jsonObject
        val answers = root["answers"]?.jsonObject
            ?: throw IllegalArgumentException("Missing 'answers' in Decisions response")
        return parseAnswers(answers, body)
    }

    internal fun parseAnswers(answers: JsonObject, raw: String? = null): DecisionAnswers {
        fun choice(key: String): Pair<String?, Double?> {
            val obj = answers[key] as? JsonObject ?: return null to null
            val value = obj["choice"]?.jsonPrimitive?.contentOrNull
            val confidence = (obj["confidence"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
            return value to confidence
        }

        val (progress, progressConf) = choice("progress")
        val (action, actionConf) = choice("next_action")
        val (target, targetConf) = choice("target")
        val (zoom, zoomConf) = choice("target_zoom")
        val (app, _) = choice("app_choice")
        val (risk, riskConf) = choice("risk")
        return DecisionAnswers(
            progress = progress,
            progressConfidence = progressConf,
            nextAction = action,
            nextActionConfidence = actionConf,
            target = target,
            targetConfidence = targetConf,
            zoom = zoom,
            zoomConfidence = zoomConf,
            appChoice = app,
            risk = risk,
            riskConfidence = riskConf,
            rawJson = raw
        )
    }

    /** Replaces the empty model placeholder in a request built by [buildRequest]. */
    fun withModel(request: JsonObject, model: String): JsonObject =
        JsonObject(request.toMutableMap().apply { put("model", JsonPrimitive(model)) })

    /** Extracts a human-readable message from a Gemini error response. */
    fun parseErrorMessage(statusCode: Int, body: String): Pair<String, String> {
        var apiMessage = body.trim().take(300)
        var apiStatus: String? = null
        var errorCode: String? = null
        try {
            val root = SkyJson.parseToJsonElement(body).jsonObject
            val error = root["error"] as? JsonObject
            if (error != null) {
                (error["message"] as? JsonPrimitive)?.contentOrNull?.let { apiMessage = it }
                (error["status"] as? JsonPrimitive)?.contentOrNull?.let { apiStatus = it }
                (error["code"] as? JsonPrimitive)?.contentOrNull?.let { errorCode = it }
            }
        } catch (_: Throwable) {
            // keep raw body
        }
        val lower = (apiMessage + " " + (errorCode ?: "")).lowercase()
        val friendly = when {
            lower.contains("api key") && (lower.contains("not valid") || lower.contains("invalid") || lower.contains("api_key_invalid")) ->
                "مفتاح Gemini API غير صالح. انسخه كاملاً من Google AI Studio وتأكد من أن Generative Language API مفعّلة في المشروع."
            statusCode == 401 || statusCode == 403 ->
                "المفتاح لا يملك صلاحية لاستخدام Gemini API. تحقق من المفتاح أو من تفعيل Gemini API في مشروعك."
            statusCode == 429 || lower.contains("resource_exhausted") || lower.contains("quota") ->
                "تم تجاوز حد الطلبات أو انتهت الحصة المتاحة حالياً. انتظر قليلاً ثم أعد المحاولة."
            lower.contains("safety") || lower.contains("prohibited") || lower.contains("blocked") ->
                "رفضت خدمة Gemini هذا الطلب لأسباب تتعلق بالسلامة."
            statusCode == 404 ->
                "النموذج المطلوب غير متوفر لهذا المفتاح. جرّب نموذجاً آخر من الإعدادات."
            statusCode >= 500 ->
                "خدمة Gemini غير متاحة مؤقتاً. أعد المحاولة بعد لحظات."
            else ->
                "خطأ من Gemini ($statusCode): ${apiMessage.take(180)}"
        }
        return apiMessage to friendly
    }
}
