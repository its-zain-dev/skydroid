package com.itszain.skydroid.api

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DecisionProtocolTest {

    private fun sampleInput(
        goal: String = "افتح الإعدادات وفعّل الوضع الداكن",
        guidance: String? = "من الشاشة الرئيسية",
        image: String = "base64jpeg"
    ) = DecisionStepInput(
        goal = goal,
        guidance = guidance,
        stepNumber = 2,
        maxSteps = 25,
        elapsedMs = 4200,
        appLabel = "الإعدادات",
        appPackage = "com.android.settings",
        orientation = "portrait",
        screenWidth = 1600,
        screenHeight = 2560,
        fastest = true,
        imageBase64 = image,
        imageResolution = "low",
        nodeOptions = listOf(
            NodeOption("n0", "[n0] Button \"الوضع الداكن\" [clickable] @center(500,500)", "node n0"),
            NodeOption("n1", "[n1] EditText \"بحث\" [editable] @center(500,200)", "node n1")
        ),
        contextLines = listOf("\"الإعدادات\" @(500,100)"),
        grid = GridSpec(4, 4),
        apps = listOf(AppOption("a0", "الإعدادات", "com.android.settings")),
        historyLines = listOf("#1 tap[n0] -> ok"),
        noChangeStreak = 1,
        advice = "Try a different target."
    )

    @Test
    fun `request contains input image questions and context`() {
        val request = DecisionProtocol.buildRequest(sampleInput())
        assertEquals("", request["model"]!!.jsonPrimitive.content)
        val input = request["input"]!!.jsonArray
        assertEquals(2, input.size)
        assertEquals("text", input[0].jsonObject["type"]!!.jsonPrimitive.content)
        val context = input[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(context.contains("افتح الإعدادات"))
        assertTrue(context.contains("من الشاشة الرئيسية"))
        assertTrue(context.contains("com.android.settings"))
        assertTrue(context.contains("COACH NOTE"))
        assertTrue(context.contains("#1 tap[n0] -> ok"))
        assertEquals("base64jpeg", input[1].jsonObject["data"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", input[1].jsonObject["mime_type"]!!.jsonPrimitive.content)

        val questions = request["questions"]!!.jsonObject
        listOf("progress", "next_action", "target", "target_zoom", "app_choice", "risk").forEach {
            assertTrue("missing question $it", questions.containsKey(it))
        }
        val targetCriteria = questions["target"]!!.jsonObject["criteria"]!!.jsonObject
        assertTrue(targetCriteria.containsKey("n0"))
        assertTrue(targetCriteria.containsKey("n1"))
        assertTrue(targetCriteria.containsKey("g0_0"))
        assertTrue(targetCriteria.containsKey("g3_3"))
        val appCriteria = questions["app_choice"]!!.jsonObject["criteria"]!!.jsonObject
        assertTrue(appCriteria.containsKey("a0"))
        assertTrue(appCriteria.containsKey("none"))
    }

    @Test
    fun `request omits app_choice when no apps`() {
        val request = DecisionProtocol.buildRequest(sampleInput().copy(apps = emptyList()))
        assertFalse(request["questions"]!!.jsonObject.containsKey("app_choice"))
    }

    @Test
    fun `withModel replaces placeholder`() {
        val request = DecisionProtocol.buildRequest(sampleInput())
        val updated = DecisionProtocol.withModel(request, "gemini-decision-2")
        assertEquals("gemini-decision-2", updated["model"]!!.jsonPrimitive.content)
        // original is untouched
        assertEquals("", request["model"]!!.jsonPrimitive.content)
    }

    @Test
    fun `parseResponse reads choices and confidences`() {
        val body = """
            {
              "answers": {
                "progress": {"choice": "in_progress", "confidence": 0.91},
                "next_action": {"choice": "tap", "confidence": 0.88},
                "target": {"choice": "n0", "confidence": 0.77},
                "target_zoom": {"choice": "mc", "confidence": 0.6},
                "app_choice": {"choice": "none", "confidence": 0.9},
                "risk": {"choice": "safe", "confidence": 0.95}
              }
            }
        """.trimIndent()
        val answers = DecisionProtocol.parseResponse(body)
        assertEquals("in_progress", answers.progress)
        assertEquals(0.91, answers.progressConfidence!!, 0.0001)
        assertEquals("tap", answers.nextAction)
        assertEquals("n0", answers.target)
        assertEquals("mc", answers.zoom)
        assertEquals("none", answers.appChoice)
        assertEquals("safe", answers.risk)
        assertEquals(0.95, answers.riskConfidence!!, 0.0001)
        assertFalse(answers.isGoalReached)
        assertFalse(answers.isBlocked)
        assertFalse(answers.needsConfirmation)
        assertFalse(answers.isRefused)
        assertEquals(body, answers.rawJson)
    }

    @Test
    fun `parseResponse rejects missing answers`() {
        assertThrows(IllegalArgumentException::class.java) {
            DecisionProtocol.parseResponse("{}")
        }
    }

    @Test
    fun `parseResponse tolerates partial answers`() {
        val answers = DecisionProtocol.parseResponse("""{"answers":{"risk":{"choice":"confirm"}}}""")
        assertEquals("confirm", answers.risk)
        assertEquals(null, answers.progress)
        assertEquals(null, answers.target)
        assertTrue(answers.needsConfirmation)
    }

    @Test
    fun `error message for invalid api key is friendly arabic`() {
        val body = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        val (apiMessage, friendly) = DecisionProtocol.parseErrorMessage(400, body)
        assertTrue(apiMessage.contains("API key"))
        assertTrue(friendly.contains("غير صالح"))
    }

    @Test
    fun `error message for quota and server errors`() {
        val quota = DecisionProtocol.parseErrorMessage(
            429,
            """{"error":{"code":429,"message":"Resource has been exhausted","status":"RESOURCE_EXHAUSTED"}}"""
        )
        assertTrue(quota.second.contains("حد الطلبات") || quota.second.contains("الحصة"))

        val server = DecisionProtocol.parseErrorMessage(503, "upstream unavailable")
        assertTrue(server.second.contains("غير متاحة"))

        val notFound = DecisionProtocol.parseErrorMessage(404, """{"error":{"message":"model not found"}}""")
        assertTrue(notFound.second.contains("النموذج"))
    }

    @Test
    fun `error message with non json body still returns text`() {
        val (apiMessage, friendly) = DecisionProtocol.parseErrorMessage(500, "<html>oops</html>")
        assertEquals("<html>oops</html>", apiMessage)
        assertTrue(friendly.isNotBlank())
    }
}
