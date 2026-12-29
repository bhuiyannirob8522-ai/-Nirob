package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.agent.FastLocalRouter
import com.example.agent.RiskGuardrail
import com.example.ai.GeminiAgentEngine
import com.example.data.ActionType
import com.example.data.PlannedAction
import com.example.data.ScreenNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NirobVerificationTest {

    @Test
    fun `app identity and standalone App Check resources are present`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Nirob", context.getString(R.string.app_name))
        assertEquals("com.aistudio.niyontron.kxvrqm", context.packageName)

        val recaptchaResId = context.resources.getIdentifier(
            "recaptcha_site_key",
            "string",
            context.packageName
        )
        assertTrue("Expected recaptcha_site_key resource to exist", recaptchaResId != 0)
        assertTrue(
            "Expected recaptcha_site_key to be non-blank",
            context.getString(recaptchaResId).isNotBlank()
        )
    }

    @Test
    fun `fast local router matches bilingual instant commands and skips multi-step`() {
        assertEquals(ActionType.HOME, FastLocalRouter.matchInstantAction("হোমে যাও")?.action)
        assertEquals(ActionType.BACK, FastLocalRouter.matchInstantAction("go back")?.action)
        assertEquals(ActionType.OPEN_APP, FastLocalRouter.matchInstantAction("youtube open koro")?.action)
        assertEquals("youtube", FastLocalRouter.matchInstantAction("youtube open koro")?.appName)
        assertEquals(ActionType.SCROLL, FastLocalRouter.matchInstantAction("নিচে স্ক্রল করো")?.action)
        assertEquals("down", FastLocalRouter.matchInstantAction("নিচে স্ক্রল করো")?.direction)
        assertNull(FastLocalRouter.matchInstantAction("open youtube and search nasheed"))
        assertNull(FastLocalRouter.matchInstantAction("ইউটিউব খোলো এবং গান চালাও"))
    }

    @Test
    fun `risk guardrail respects autonomous default and optional confirmation mode`() {
        val deleteAction = PlannedAction(
            action = ActionType.TAP,
            reasoning = "Delete chat",
            spokenSummary = "Deleting chat",
            isRisky = true
        )
        val node = ScreenNode(
            id = 1,
            className = "android.widget.Button",
            text = "Delete",
            contentDescription = "",
            hintText = "",
            viewId = "btn_delete",
            bounds = android.graphics.Rect(0, 0, 100, 100),
            isClickable = true,
            isEditable = false,
            isScrollable = false,
            isCheckable = false,
            isChecked = false
        )

        assertFalse(RiskGuardrail.evaluate(deleteAction, node, confirmRiskyEnabled = false).requiresConfirmation)
        assertTrue(RiskGuardrail.evaluate(deleteAction, node, confirmRiskyEnabled = true).requiresConfirmation)
    }

    @Test
    fun `gemini json parser extracts structured action fields accurately`() {
        val engine = GeminiAgentEngine()
        val parsed = engine.parseActionJson(
            """
            {
              "action": "tap",
              "targetNodeId": 12,
              "x": null,
              "y": null,
              "text": null,
              "direction": "down",
              "appName": null,
              "reasoning": "Opening search bar",
              "spokenSummary": "Opening search",
              "isRisky": false,
              "riskReason": null
            }
            """.trimIndent()
        )
        assertEquals(ActionType.TAP, parsed.action)
        assertEquals(12, parsed.targetNodeId)
        assertNull(parsed.x)
        assertEquals("Opening search bar", parsed.reasoning)
        assertEquals("Opening search", parsed.spokenSummary)
        assertFalse(parsed.isRisky)
        assertNotNull(parsed.direction)
    }

    @Test
    fun `retry succeeds on transient IOException without touching fallback`() = runTest {
        val engine = GeminiAgentEngine()
        var primaryCalls = 0
        var fallbackCalls = 0

        val result = engine.runWithRetryAndFallback(
            primaryAttempt = {
                primaryCalls++
                if (primaryCalls == 1) throw IOException("Temporary network drop")
                "ok-primary"
            },
            fallbackAttempt = {
                fallbackCalls++
                "ok-fallback"
            }
        )

        assertEquals("ok-primary", result)
        assertEquals(2, primaryCalls)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `fallback triggers after repeated transient errors`() = runTest {
        val engine = GeminiAgentEngine()
        var primaryCalls = 0
        var fallbackCalls = 0

        val result = engine.runWithRetryAndFallback(
            primaryAttempt = {
                primaryCalls++
                throw IOException("Still unreachable")
            },
            fallbackAttempt = {
                fallbackCalls++
                "ok-fallback"
            }
        )

        assertEquals("ok-fallback", result)
        assertEquals(2, primaryCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun `non-transient app check error never retries or falls back`() = runTest {
        val engine = GeminiAgentEngine()
        var primaryCalls = 0
        var fallbackCalls = 0

        val thrown = runCatching {
            engine.runWithRetryAndFallback(
                primaryAttempt = {
                    primaryCalls++
                    throw IllegalStateException("HTTP 403: Firebase App Check token is invalid.")
                },
                fallbackAttempt = {
                    fallbackCalls++
                    "should-not-run"
                }
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertEquals(1, primaryCalls)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `cancellation exception propagates immediately`() = runTest {
        val engine = GeminiAgentEngine()
        var fallbackCalls = 0

        val thrown = runCatching {
            engine.runWithRetryAndFallback(
                primaryAttempt = { throw CancellationException("User cancelled") },
                fallbackAttempt = {
                    fallbackCalls++
                    "should-not-run"
                }
            )
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `transient failure classifier rejects app check 403 and accepts 503`() {
        val engine = GeminiAgentEngine()
        assertFalse(engine.isTransientAiFailure(IllegalStateException("App check token is invalid")))
        assertTrue(engine.isTransientAiFailure(IOException("Network reset")))
        assertFalse(engine.isTransientServerErrorMessage("403 App Check rejected"))
        assertFalse(engine.isTransientServerErrorMessage("400 Invalid thinking level"))
        assertTrue(engine.isTransientServerErrorMessage("503 Service unavailable"))
        assertTrue(engine.isTransientServerErrorMessage("429 Too many requests"))
    }
}
