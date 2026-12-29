package com.example.data

import android.graphics.Bitmap
import android.graphics.Rect

enum class ThemeMode(val code: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromCode(code: String?): ThemeMode =
            entries.firstOrNull { it.code == code } ?: SYSTEM
    }
}

enum class AppLanguage(val code: String, val speechLocale: String) {
    AUTO("auto", "bn-BD"),
    BN("bn", "bn-BD"),
    EN("en", "en-US");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class TaskStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class ActionType(val wireName: String) {
    TAP("tap"),
    LONG_PRESS("long_press"),
    TYPE("type"),
    SCROLL("scroll"),
    BACK("back"),
    HOME("home"),
    RECENTS("recents"),
    NOTIFICATIONS("notifications"),
    QUICK_SETTINGS("quick_settings"),
    OPEN_APP("open_app"),
    WAIT("wait"),
    COMPLETE("complete"),
    FAIL("fail");

    companion object {
        fun fromWire(value: String): ActionType =
            entries.firstOrNull { it.wireName.equals(value.trim(), ignoreCase = true) } ?: WAIT
    }
}

data class ScreenNode(
    val id: Int,
    val className: String,
    val text: String,
    val contentDescription: String,
    val hintText: String,
    val viewId: String,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isChecked: Boolean,
    val isCheckable: Boolean,
    val bounds: Rect
) {
    val label: String
        get() = listOf(text, contentDescription, hintText)
            .firstOrNull { it.isNotBlank() }
            .orEmpty()

    val centerX: Float get() = bounds.exactCenterX()
    val centerY: Float get() = bounds.exactCenterY()
}

data class ScreenSnapshot(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodes: List<ScreenNode>,
    val screenshot: Bitmap? = null,
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    fun toCompactPrompt(): String = buildString {
        append("pkg=").append(packageName.substringAfterLast('.').ifBlank { "unknown" })
        append(" size=").append(screenWidth).append('x').append(screenHeight).append('\n')
        if (nodes.isEmpty()) {
            append("elements: none\n")
        } else {
            nodes.forEach { n ->
                val flags = buildList {
                    if (n.isClickable) add("c")
                    if (n.isEditable) add("e")
                    if (n.isScrollable) add("s")
                    if (n.isCheckable) add(if (n.isChecked) "on" else "off")
                }.joinToString("")
                val shortClass = n.className.substringAfterLast('.').take(14)
                val label = n.label.take(64).replace('\n', ' ')
                append(n.id).append('|').append(shortClass)
                if (flags.isNotEmpty()) append('|').append(flags)
                append('|').append(n.bounds.left).append(',').append(n.bounds.top)
                    .append(',').append(n.bounds.right).append(',').append(n.bounds.bottom)
                if (label.isNotEmpty()) append("|").append(label)
                append('\n')
            }
        }
    }
}

data class PlannedAction(
    val action: ActionType,
    val targetNodeId: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val text: String? = null,
    val direction: String? = null,
    val appName: String? = null,
    val reasoning: String,
    val spokenSummary: String,
    val isRisky: Boolean = false,
    val riskReason: String? = null
)

data class RiskCheckResult(
    val requiresConfirmation: Boolean,
    val reason: String? = null
)

data class AgentStepLog(
    val stepNumber: Int,
    val actionType: String,
    val targetSummary: String,
    val reasoning: String,
    val outcome: String,
    val riskStatus: String = "SAFE",
    val timestampMs: Long = System.currentTimeMillis()
)

sealed interface AgentRuntimeState {
    data object Idle : AgentRuntimeState

    data class Observing(
        val taskId: Long,
        val command: String,
        val step: Int,
        val maxSteps: Int,
        val activePackage: String
    ) : AgentRuntimeState

    data class Thinking(
        val taskId: Long,
        val command: String,
        val step: Int,
        val maxSteps: Int,
        val previewText: String
    ) : AgentRuntimeState

    data class AwaitingConfirmation(
        val taskId: Long,
        val command: String,
        val step: Int,
        val maxSteps: Int,
        val plannedAction: PlannedAction,
        val targetSummary: String,
        val riskReason: String
    ) : AgentRuntimeState

    data class Executing(
        val taskId: Long,
        val command: String,
        val step: Int,
        val maxSteps: Int,
        val actionLabel: String,
        val reasoning: String
    ) : AgentRuntimeState

    data class Paused(
        val taskId: Long,
        val command: String,
        val step: Int,
        val maxSteps: Int,
        val reason: String
    ) : AgentRuntimeState

    data class Completed(
        val taskId: Long,
        val command: String,
        val summary: String,
        val totalSteps: Int
    ) : AgentRuntimeState

    data class Failed(
        val taskId: Long?,
        val command: String,
        val errorMessage: String,
        val totalSteps: Int
    ) : AgentRuntimeState

    data class Cancelled(
        val taskId: Long?,
        val command: String,
        val totalSteps: Int
    ) : AgentRuntimeState
}

data class AgentPreferences(
    val language: AppLanguage = AppLanguage.AUTO,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val overlayEnabled: Boolean = true,
    val showIdleBubble: Boolean = false,
    val wakeWordEnabled: Boolean = false,
    val autoRunAfterSpeech: Boolean = true,
    val visionScreenshotsEnabled: Boolean = false,
    val confirmRiskyActions: Boolean = false,
    val voiceFeedbackEnabled: Boolean = false,
    val maxSteps: Int = 15,
    val disclosureAccepted: Boolean = false,
    val speechLocale: String = "bn-BD"
)
