package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.ActionType
import com.example.data.AgentStepLog
import com.example.data.AppLanguage
import com.example.data.PlannedAction
import com.example.data.ScreenSnapshot
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException

private const val TAG = "GeminiAgentEngine"
private const val PRIMARY_TIMEOUT_MS = 14_000L
private const val FALLBACK_TIMEOUT_MS = 26_000L
private const val TRANSIENT_RETRY_DELAY_MS = 450L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
)

class GeminiAgentEngine {
    private val systemPrompt: Content = content {
        text(
            """
            You are Nirob, a fast Android phone assistant.
            Each turn, inspect the compact screen element list (format: id|class|flags|l,t,r,b|label, flags: c=click,e=edit,s=scroll) and emit ONE JSON action.
            Rules:
            - Understand Bangla (বাংলা), Banglish, and English. Match user's language in reasoning & spokenSummary.
            - Keep reasoning super short (under 10 words). Keep spokenSummary under 8 words.
            - Prefer targetNodeId for tap/long_press/type. Use x,y only if element isn't listed.
            - Use open_app for launching apps by name.
            - Use scroll direction up/down/left/right.
            - Return complete as soon as the user's goal is achieved on screen.
            - Never repeat the same failed tap more than twice; try scrolling or going back.
            - Set isRisky=true only for send/post/pay/delete/uninstall/call/password/otp actions.
            """.trimIndent()
        )
    }

    private val actionSchema: Schema = Schema.obj(
        properties = mapOf(
            "action" to Schema.enumeration(
                values = ActionType.entries.map { it.wireName },
                description = "Next single phone action."
            ),
            "targetNodeId" to Schema.integer(nullable = true),
            "x" to Schema.integer(nullable = true),
            "y" to Schema.integer(nullable = true),
            "text" to Schema.string(nullable = true),
            "direction" to Schema.enumeration(values = listOf("up", "down", "left", "right")),
            "appName" to Schema.string(nullable = true),
            "reasoning" to Schema.string(description = "Brief update under 10 words."),
            "spokenSummary" to Schema.string(description = "Brief voice update under 8 words."),
            "isRisky" to Schema.boolean(),
            "riskReason" to Schema.string(nullable = true)
        ),
        optionalProperties = listOf(
            "targetNodeId", "x", "y", "text", "direction", "appName", "riskReason"
        )
    )

    private fun buildConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = actionSchema
        // maxOutputTokens is shared with internal thinking tokens; 4096 avoids ResponseStoppedException.
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = buildConfig(level),
            systemInstruction = systemPrompt
        )

    // Speed-first primary model: gemini-3.5-flash-lite with MINIMAL thinking for sub-second responses
    private val primaryModel by lazy {
        createModel(modelName = "gemini-3.5-flash-lite", level = ThinkingLevel.MINIMAL)
    }

    // Resilient fallback model: gemini-4-hydrogen with LOW thinking (never MINIMAL)
    private val fallbackModel by lazy {
        createModel(modelName = "gemini-4-hydrogen", level = ThinkingLevel.LOW)
    }

    internal fun isTransientServerErrorMessage(rawMessage: String): Boolean {
        val msg = rawMessage.lowercase()
        if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
    }

    internal fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException || e is IOException) return true
        if (e is ServerException) {
            return isTransientServerErrorMessage(e.message.orEmpty())
        }
        return false
    }

    internal suspend fun <T> runWithRetryAndFallback(
        primaryAttempt: suspend () -> T,
        fallbackAttempt: suspend () -> T
    ): T {
        // Primary attempt + one quick bounded retry on transient network/503/429 errors
        for (attempt in 1..2) {
            try {
                return withTimeout(PRIMARY_TIMEOUT_MS) { primaryAttempt() }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Fast primary attempt $attempt timed out after ${PRIMARY_TIMEOUT_MS}ms", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isTransientAiFailure(e)) throw e
                Log.w(TAG, "Fast primary attempt $attempt hit transient error", e)
            }
            if (attempt == 1) {
                currentCoroutineContext().ensureActive()
                delay(TRANSIENT_RETRY_DELAY_MS)
            }
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { fallbackAttempt() }
    }

    private suspend fun <T> runWithFallback(block: suspend (GenerativeModel) -> T): T =
        runWithRetryAndFallback(
            primaryAttempt = { block(primaryModel) },
            fallbackAttempt = { block(fallbackModel) }
        )

    suspend fun planNextAction(
        goal: String,
        snapshot: ScreenSnapshot,
        history: List<AgentStepLog>,
        stepNumber: Int,
        maxSteps: Int,
        language: AppLanguage,
        installedAppsHint: List<String>,
        onStreamPreview: (String) -> Unit = {}
    ): PlannedAction {
        val langHint = when (language) {
            AppLanguage.BN -> "bn"
            AppLanguage.EN -> "en"
            AppLanguage.AUTO -> "match"
        }
        val historyText = if (history.isEmpty()) "none" else {
            history.takeLast(5).joinToString(" | ") {
                "${it.stepNumber}:${it.actionType}(${it.targetSummary.take(20)})->${it.outcome.take(16)}"
            }
        }
        val promptText = buildString {
            append("goal=").append(goal).append('\n')
            append("step=").append(stepNumber).append('/').append(maxSteps)
            append(" lang=").append(langHint).append('\n')
            if (stepNumber == 1 && installedAppsHint.isNotEmpty()) {
                append("apps=").append(installedAppsHint.take(30).joinToString(",")).append('\n')
            }
            append("hist=").append(historyText).append('\n')
            append(snapshot.toCompactPrompt())
        }

        val inputContent = content {
            val shot: Bitmap? = snapshot.screenshot
            if (shot != null && !shot.isRecycled) image(shot)
            text(promptText)
        }

        val rawJson = runWithFallback { model ->
            val buffer = StringBuilder()
            var emitted = false
            model.generateContentStream(inputContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    if (!emitted && buffer.length > 10) {
                        emitted = true
                        onStreamPreview("Step $stepNumber…")
                    }
                }
            }
            buffer.toString()
        }

        if (rawJson.isBlank()) throw IllegalStateException("Empty AI response.")
        return parseActionJson(rawJson)
    }

    internal fun parseActionJson(rawJson: String): PlannedAction {
        val json = JSONObject(rawJson)
        return PlannedAction(
            action = ActionType.fromWire(json.getString("action")),
            targetNodeId = if (json.has("targetNodeId") && !json.isNull("targetNodeId")) json.optInt("targetNodeId") else null,
            x = if (json.has("x") && !json.isNull("x")) json.optInt("x") else null,
            y = if (json.has("y") && !json.isNull("y")) json.optInt("y") else null,
            text = if (json.has("text") && !json.isNull("text")) json.optString("text") else null,
            direction = if (json.has("direction") && !json.isNull("direction")) json.optString("direction") else null,
            appName = if (json.has("appName") && !json.isNull("appName")) json.optString("appName") else null,
            reasoning = json.optString("reasoning", "Done."),
            spokenSummary = json.optString("spokenSummary", json.optString("reasoning", "Done.")),
            isRisky = json.optBoolean("isRisky", false),
            riskReason = if (json.has("riskReason") && !json.isNull("riskReason")) json.optString("riskReason").takeIf { it.isNotBlank() } else null
        )
    }
}
