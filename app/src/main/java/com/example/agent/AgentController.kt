package com.example.agent

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.ai.GeminiAgentEngine
import com.example.data.ActionType
import com.example.data.AgentPreferences
import com.example.data.AgentRepository
import com.example.data.AgentRuntimeState
import com.example.data.AgentStepLog
import com.example.data.AppLanguage
import com.example.data.PreferencesRepository
import com.example.data.TaskStatus
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

private const val TAG = "AgentController"

class AgentController(
    private val context: Context,
    private val repository: AgentRepository,
    private val preferencesRepository: PreferencesRepository,
    private val geminiEngine: GeminiAgentEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _runtimeState = MutableStateFlow<AgentRuntimeState>(AgentRuntimeState.Idle)
    val runtimeState: StateFlow<AgentRuntimeState> = _runtimeState.asStateFlow()

    private val _liveSteps = MutableStateFlow<List<AgentStepLog>>(emptyList())
    val liveSteps: StateFlow<List<AgentStepLog>> = _liveSteps.asStateFlow()

    private var activeJob: Job? = null
    private var activeSessionId: Long? = null
    private var currentCommand: String = ""
    private var currentStep: Int = 0
    private var isPaused: Boolean = false
    private var confirmationDeferred: CompletableDeferred<Boolean>? = null
    private var pauseDeferred: CompletableDeferred<Unit>? = null
    private var cachedPrefs: AgentPreferences = AgentPreferences()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    init {
        scope.launch {
            preferencesRepository.preferencesFlow.collect { prefs ->
                cachedPrefs = prefs
                PhoneAgentAccessibilityService.getInstance()?.applyPreferences(prefs)
            }
        }
        scope.launch {
            _runtimeState.collect { state ->
                PhoneAgentAccessibilityService.getInstance()?.updateOverlayState(state)
            }
        }
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
            }
        }
    }

    private fun speak(text: String) {
        if (!cachedPrefs.voiceFeedbackEnabled || !ttsReady || text.isBlank()) return
        val localeTag = when (cachedPrefs.language) {
            AppLanguage.BN -> "bn-BD"
            AppLanguage.EN -> "en-US"
            AppLanguage.AUTO -> cachedPrefs.speechLocale
        }
        runCatching {
            tts?.language = Locale.forLanguageTag(localeTag)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nirob_${System.currentTimeMillis()}")
        }
    }

    fun startTask(rawCommand: String) {
        val command = rawCommand.trim()
        if (command.isEmpty()) return

        val service = PhoneAgentAccessibilityService.getInstance()
        if (service == null) {
            _runtimeState.value = AgentRuntimeState.Failed(
                taskId = null,
                command = command,
                errorMessage = "Enable Nirob Assistant in Accessibility Settings first.",
                totalSteps = 0
            )
            return
        }

        stopTaskInternal(recordCancel = false)
        WakeWordForegroundService.getInstance()?.pauseForActiveCommand()
        currentCommand = command
        currentStep = 0
        isPaused = false
        _liveSteps.value = emptyList()

        activeJob = scope.launch {
            val prefs = cachedPrefs
            val maxSteps = prefs.maxSteps
            val sessionId = repository.createSession(command)
            activeSessionId = sessionId

            try {
                // TIER 1: Instant 0ms on-device local command execution (zero API latency!)
                val instant = FastLocalRouter.matchInstantAction(command)
                if (instant != null) {
                    currentStep = 1
                    _runtimeState.value = AgentRuntimeState.Executing(
                        taskId = sessionId,
                        command = command,
                        step = 1,
                        maxSteps = maxSteps,
                        actionLabel = instant.action.name,
                        reasoning = instant.reasoning
                    )
                    val res = service.executeAction(
                        planned = instant,
                        targetNode = null,
                        screenWidth = context.resources.displayMetrics.widthPixels,
                        screenHeight = context.resources.displayMetrics.heightPixels
                    )
                    val outcome = res.fold(onSuccess = { "OK: $it" }, onFailure = { "ERR: ${it.message}" })
                    val stepLog = AgentStepLog(
                        stepNumber = 1,
                        actionType = instant.action.name,
                        targetSummary = instant.appName ?: instant.direction ?: instant.action.wireName,
                        reasoning = instant.reasoning,
                        outcome = outcome,
                        riskStatus = "FAST"
                    )
                    _liveSteps.value = listOf(stepLog)
                    repository.recordStep(sessionId, stepLog)
                    if (res.isSuccess) {
                        repository.finishSession(sessionId, TaskStatus.COMPLETED, instant.reasoning, 1)
                        _runtimeState.value = AgentRuntimeState.Completed(sessionId, command, instant.reasoning, 1)
                        speak(instant.spokenSummary)
                        return@launch
                    }
                    // If instant route failed (e.g. app not found locally), fall through cleanly to Gemini
                }

                // TIER 2: Fast Gemini 3.5 Flash-Lite multi-step loop
                val installedApps = runCatching {
                    AppLauncherHelper.listLaunchableApps(context).map { it.label }
                }.getOrDefault(emptyList())
                val history = mutableListOf<AgentStepLog>()
                history.addAll(_liveSteps.value)

                val startStep = if (history.isEmpty()) 1 else 2
                for (step in startStep..maxSteps) {
                    currentStep = step
                    awaitIfPaused(sessionId, command, step, maxSteps)

                    val liveService = PhoneAgentAccessibilityService.getInstance()
                        ?: throw IllegalStateException("Accessibility service stopped.")

                    val snapshot = liveService.captureSnapshot(includeScreenshot = prefs.visionScreenshotsEnabled)
                    _runtimeState.value = AgentRuntimeState.Observing(
                        taskId = sessionId,
                        command = command,
                        step = step,
                        maxSteps = maxSteps,
                        activePackage = snapshot.packageName
                    )

                    _runtimeState.value = AgentRuntimeState.Thinking(
                        taskId = sessionId,
                        command = command,
                        step = step,
                        maxSteps = maxSteps,
                        previewText = "Working…"
                    )

                    if (FirebaseApp.getApps(context).isEmpty()) {
                        FirebaseApp.initializeApp(context)
                            ?: throw IllegalStateException(
                                "Firebase is not configured in this APK (missing app/google-services.json during build). Rebuild with the GOOGLE_SERVICES_JSON GitHub secret."
                            )
                    }

                    val planned = geminiEngine.planNextAction(
                        goal = command,
                        snapshot = snapshot,
                        history = history,
                        stepNumber = step,
                        maxSteps = maxSteps,
                        language = prefs.language,
                        installedAppsHint = installedApps,
                        onStreamPreview = { preview ->
                            _runtimeState.value = AgentRuntimeState.Thinking(
                                taskId = sessionId,
                                command = command,
                                step = step,
                                maxSteps = maxSteps,
                                previewText = preview
                            )
                        }
                    )

                    snapshot.screenshot?.let { if (!it.isRecycled) it.recycle() }

                    val targetNode = planned.targetNodeId?.let { id ->
                        snapshot.nodes.firstOrNull { it.id == id }
                    }
                    val targetSummary = when {
                        planned.action == ActionType.OPEN_APP -> planned.appName.orEmpty()
                        planned.action == ActionType.TYPE -> "\"${planned.text.orEmpty()}\""
                        planned.action == ActionType.SCROLL -> planned.direction ?: "down"
                        targetNode != null -> targetNode.label.ifBlank { targetNode.className.substringAfterLast('.') }
                        planned.x != null && planned.y != null -> "${planned.x},${planned.y}"
                        else -> planned.action.wireName
                    }

                    if (planned.action == ActionType.COMPLETE) {
                        val doneStep = AgentStepLog(step, "DONE", "Completed", planned.reasoning, "OK", "AUTO")
                        history.add(doneStep)
                        _liveSteps.value = history.toList()
                        repository.recordStep(sessionId, doneStep)
                        repository.finishSession(sessionId, TaskStatus.COMPLETED, planned.reasoning, step)
                        _runtimeState.value = AgentRuntimeState.Completed(sessionId, command, planned.reasoning, step)
                        speak(planned.spokenSummary)
                        return@launch
                    }

                    if (planned.action == ActionType.FAIL) {
                        val failStep = AgentStepLog(step, "FAIL", "Stopped", planned.reasoning, "ERR", "AUTO")
                        history.add(failStep)
                        _liveSteps.value = history.toList()
                        repository.recordStep(sessionId, failStep)
                        repository.finishSession(sessionId, TaskStatus.FAILED, planned.reasoning, step)
                        _runtimeState.value = AgentRuntimeState.Failed(sessionId, command, planned.reasoning, step)
                        speak(planned.spokenSummary)
                        return@launch
                    }

                    // Autonomous mode by default (confirmRiskyActions == false skips all popups!)
                    var riskStatus = "AUTO"
                    if (prefs.confirmRiskyActions) {
                        val riskCheck = RiskGuardrail.evaluate(planned, targetNode, confirmRiskyEnabled = true)
                        if (riskCheck.requiresConfirmation) {
                            _runtimeState.value = AgentRuntimeState.AwaitingConfirmation(
                                taskId = sessionId,
                                command = command,
                                step = step,
                                maxSteps = maxSteps,
                                plannedAction = planned,
                                targetSummary = targetSummary,
                                riskReason = riskCheck.reason ?: "Confirmation requested"
                            )
                            val deferred = CompletableDeferred<Boolean>()
                            confirmationDeferred = deferred
                            val approved = deferred.await()
                            confirmationDeferred = null
                            if (!approved) {
                                repository.finishSession(sessionId, TaskStatus.CANCELLED, "Cancelled.", step)
                                _runtimeState.value = AgentRuntimeState.Cancelled(sessionId, command, step)
                                return@launch
                            }
                            riskStatus = "APPROVED"
                        }
                    }

                    awaitIfPaused(sessionId, command, step, maxSteps)

                    _runtimeState.value = AgentRuntimeState.Executing(
                        taskId = sessionId,
                        command = command,
                        step = step,
                        maxSteps = maxSteps,
                        actionLabel = planned.action.name,
                        reasoning = planned.reasoning
                    )
                    speak(planned.spokenSummary)

                    val execResult = liveService.executeAction(
                        planned = planned,
                        targetNode = targetNode,
                        screenWidth = snapshot.screenWidth,
                        screenHeight = snapshot.screenHeight
                    )
                    val outcome = execResult.fold(
                        onSuccess = { "OK: $it" },
                        onFailure = { "ERR: ${it.message ?: "Failed"}" }
                    )
                    val stepLog = AgentStepLog(step, planned.action.name, targetSummary, planned.reasoning, outcome, riskStatus)
                    history.add(stepLog)
                    _liveSteps.value = history.toList()
                    repository.recordStep(sessionId, stepLog)

                    // Aggressive low-latency settle pacing for fast execution
                    delay(
                        when (planned.action) {
                            ActionType.OPEN_APP -> 750L
                            ActionType.TYPE -> 220L
                            ActionType.SCROLL -> 380L
                            ActionType.WAIT -> 450L
                            else -> 320L
                        }
                    )
                }

                val limitMsg = "Stopped after $maxSteps steps."
                repository.finishSession(sessionId, TaskStatus.FAILED, limitMsg, maxSteps)
                _runtimeState.value = AgentRuntimeState.Failed(sessionId, command, limitMsg, maxSteps)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Timed out", e)
                val msg = "Timed out. Please try again."
                repository.finishSession(sessionId, TaskStatus.FAILED, msg, currentStep)
                _runtimeState.value = AgentRuntimeState.Failed(sessionId, command, msg, currentStep)
            } catch (e: CancellationException) {
                repository.finishSession(sessionId, TaskStatus.CANCELLED, "Stopped.", currentStep)
                _runtimeState.value = AgentRuntimeState.Cancelled(sessionId, command, currentStep)
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Execution error", e)
                val msg = e.localizedMessage ?: "Something went wrong."
                repository.finishSession(sessionId, TaskStatus.FAILED, msg, currentStep)
                _runtimeState.value = AgentRuntimeState.Failed(sessionId, command, msg, currentStep)
            } finally {
                confirmationDeferred = null
                pauseDeferred = null
                activeJob = null
                activeSessionId = null
                if (cachedPrefs.wakeWordEnabled) {
                    WakeWordForegroundService.getInstance()?.resumeAfterCommand()
                }
            }
        }
    }

    private suspend fun awaitIfPaused(sessionId: Long, command: String, step: Int, maxSteps: Int) {
        if (!isPaused) return
        _runtimeState.value = AgentRuntimeState.Paused(sessionId, command, step, maxSteps, "Paused")
        val deferred = CompletableDeferred<Unit>()
        pauseDeferred = deferred
        deferred.await()
        pauseDeferred = null
    }

    fun approvePendingAction() { confirmationDeferred?.complete(true) }
    fun denyPendingAction() { confirmationDeferred?.complete(false) }

    fun togglePause() {
        if (activeJob == null) return
        isPaused = !isPaused
        if (!isPaused) {
            pauseDeferred?.complete(Unit)
        } else {
            val sessionId = activeSessionId ?: return
            _runtimeState.value = AgentRuntimeState.Paused(sessionId, currentCommand, currentStep, cachedPrefs.maxSteps, "Paused")
        }
    }

    fun stopTask() {
        stopTaskInternal(recordCancel = true)
    }

    private fun stopTaskInternal(recordCancel: Boolean) {
        confirmationDeferred?.complete(false)
        pauseDeferred?.complete(Unit)
        val hadActive = activeJob?.isActive == true
        activeJob?.cancel()
        activeJob = null
        isPaused = false
        if (recordCancel && !hadActive) {
            _runtimeState.value = AgentRuntimeState.Idle
        }
    }

    fun resetToIdle() {
        if (activeJob?.isActive != true) {
            _runtimeState.value = AgentRuntimeState.Idle
        }
    }
}
