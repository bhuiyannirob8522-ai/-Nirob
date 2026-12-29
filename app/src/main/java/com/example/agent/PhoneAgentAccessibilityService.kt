package com.example.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.example.AppContainer
import com.example.data.ActionType
import com.example.data.AgentPreferences
import com.example.data.AgentRuntimeState
import com.example.data.PlannedAction
import com.example.data.ScreenNode
import com.example.data.ScreenSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.ref.WeakReference
import kotlin.coroutines.resume

private const val TAG = "PhoneAgentService"

class PhoneAgentAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlayHud: FloatingOverlayHud? = null
    private var panelSpeechRecognizer: SpeechRecognizer? = null
    private var lastPartialTranscript: String = ""
    private var pendingStartSpeechRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        _isConnected.value = true

        val container = AppContainer.getInstance(applicationContext)
        val hud = FloatingOverlayHud(
            service = this,
            onSubmitCommand = { cmd ->
                stopPanelSpeech()
                container.agentController.startTask(cmd)
            },
            onApprove = { container.agentController.approvePendingAction() },
            onDeny = { container.agentController.denyPendingAction() },
            onStop = { container.agentController.stopTask() },
            onDismissVoice = {
                stopPanelSpeech()
                resumeWakeWordIfEnabled()
            },
            onUserTypingStarted = {
                // Stop active listening immediately so the recognizer never overwrites typed text.
                stopPanelSpeech()
            }
        )
        overlayHud = hud
        hud.attach()
        applyPreferences(container.currentPreferences)
        hud.updateState(container.agentController.runtimeState.value)
        Log.d(TAG, "Nirob AccessibilityService connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted.")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        stopPanelSpeech()
        overlayHud?.detach()
        overlayHud = null
        _isConnected.value = false
        instanceRef = null
    }

    private fun resumeWakeWordIfEnabled() {
        val enabled = runCatching {
            AppContainer.getInstance(applicationContext).currentPreferences.wakeWordEnabled
        }.getOrDefault(false)
        if (enabled) {
            WakeWordForegroundService.getInstance()?.resumeAfterCommand()
        }
    }

    fun applyPreferences(prefs: AgentPreferences) {
        overlayHud?.applyConfig(
            overlayEnabled = prefs.overlayEnabled,
            showIdleBubble = prefs.showIdleBubble,
            themeMode = prefs.themeMode
        )
    }

    fun updateOverlayState(state: AgentRuntimeState) {
        overlayHud?.updateState(state)
    }

    fun showActivePanelWithText(command: String) {
        overlayHud?.showInlineStart(command)
    }

    fun triggerHaptic() {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(40L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(40L)
            }
        }
    }

    /**
     * Opens the Siri-style compact bottom overlay panel and begins capturing the user's command.
     */
    fun openSiriVoicePanel() {
        triggerHaptic()
        lastPartialTranscript = ""
        WakeWordForegroundService.getInstance()?.pauseForActiveCommand()
        stopPanelSpeech()
        overlayHud?.showVoiceListeningPanel("")
        // Slight delay gives Android's audio stack time to release the wake-word mic cleanly.
        val r = Runnable { startPanelSpeech() }
        pendingStartSpeechRunnable = r
        mainHandler.postDelayed(r, 180L)
    }

    private fun startPanelSpeech() {
        pendingStartSpeechRunnable = null
        stopPanelSpeech()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            overlayHud?.updateVoiceStatus("Type your command below")
            return
        }
        val container = AppContainer.getInstance(applicationContext)
        val locale = container.currentPreferences.speechLocale
        val autoRun = container.currentPreferences.autoRunAfterSpeech

        runCatching {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            panelSpeechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    overlayHud?.updateVoiceStatus("Listening…")
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    // Preserve whatever transcript was already captured instead of clearing it.
                    overlayHud?.updateVoiceStatus("Got it…")
                }

                override fun onError(error: Int) {
                    stopPanelSpeech()
                    if (lastPartialTranscript.isNotBlank()) {
                        overlayHud?.updateVoiceStatus("Tap Send to run")
                    } else {
                        overlayHud?.updateVoiceStatus("Type a command or tap Nirob again")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (text.isNotBlank()) {
                        lastPartialTranscript = text
                        overlayHud?.updateVoiceTranscript(text, "Listening…")
                    }
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                        .ifBlank { lastPartialTranscript.trim() }
                    stopPanelSpeech()
                    if (text.isNotEmpty()) {
                        lastPartialTranscript = text
                        if (autoRun) {
                            overlayHud?.showInlineStart(text)
                            container.agentController.startTask(text)
                        } else {
                            overlayHud?.updateVoiceTranscript(text, "Tap Send to start")
                        }
                    } else {
                        overlayHud?.updateVoiceStatus("Tap Send or type below")
                        resumeWakeWordIfEnabled()
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1_200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_600L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            }
            sr.startListening(intent)
        }.onFailure {
            stopPanelSpeech()
            overlayHud?.updateVoiceStatus("Type your command below")
        }
    }

    private fun stopPanelSpeech() {
        pendingStartSpeechRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStartSpeechRunnable = null
        val sr = panelSpeechRecognizer
        panelSpeechRecognizer = null
        if (sr != null) {
            runCatching {
                sr.cancel()
                sr.destroy()
            }
        }
    }

    suspend fun captureSnapshot(includeScreenshot: Boolean): ScreenSnapshot {
        val baseSnapshot = ScreenTreeExtractor.extract(this)
        if (!includeScreenshot || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return baseSnapshot
        }
        val bitmap = captureScaledScreenshot()
        return baseSnapshot.copy(screenshot = bitmap)
    }

    private suspend fun captureScaledScreenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            try {
                                val hwBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace
                                )
                                val softwareBitmap = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBitmap?.recycle()
                                screenshot.hardwareBuffer.close()

                                val scaled = softwareBitmap?.let { downscaleForAi(it, maxWidth = 640) }
                                if (scaled != null && scaled !== softwareBitmap) {
                                    softwareBitmap.recycle()
                                }
                                if (cont.isActive) cont.resume(scaled)
                            } catch (e: Exception) {
                                Log.w(TAG, "Screenshot conversion failed", e)
                                if (cont.isActive) cont.resume(null)
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            } catch (e: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun downscaleForAi(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (bitmap.width <= maxWidth) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width.toFloat()
        val targetHeight = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, targetHeight, true)
    }

    suspend fun executeAction(
        planned: PlannedAction,
        targetNode: ScreenNode?,
        screenWidth: Int,
        screenHeight: Int
    ): Result<String> {
        return when (planned.action) {
            ActionType.TAP -> {
                val clickedNode = if (targetNode != null) clickNodeOrParent(targetNode) else false
                if (clickedNode) {
                    Result.success("Tapped ${targetNode?.label.orEmpty()}")
                } else {
                    val tx = targetNode?.centerX ?: planned.x?.toFloat() ?: (screenWidth / 2f)
                    val ty = targetNode?.centerY ?: planned.y?.toFloat() ?: (screenHeight / 2f)
                    val ok = dispatchTapGesture(tx, ty, durationMs = 55L)
                    if (ok) Result.success("Tapped (${tx.toInt()}, ${ty.toInt()})")
                    else Result.failure(IllegalStateException("Tap gesture failed"))
                }
            }
            ActionType.LONG_PRESS -> {
                val tx = targetNode?.centerX ?: planned.x?.toFloat() ?: (screenWidth / 2f)
                val ty = targetNode?.centerY ?: planned.y?.toFloat() ?: (screenHeight / 2f)
                val ok = dispatchTapGesture(tx, ty, durationMs = 580L)
                if (ok) Result.success("Long pressed")
                else Result.failure(IllegalStateException("Long press failed"))
            }
            ActionType.TYPE -> {
                val inputText = planned.text.orEmpty()
                if (inputText.isEmpty()) return Result.failure(IllegalArgumentException("Empty text"))
                val node = if (targetNode != null) {
                    ScreenTreeExtractor.findNodeAtBounds(rootInActiveWindow, targetNode.bounds)
                } else {
                    rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                } ?: return Result.failure(IllegalStateException("Input field not found"))
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, inputText)
                }
                if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    Result.success("Typed \"$inputText\"")
                } else {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("nirob", inputText))
                    if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                        Result.success("Pasted \"$inputText\"")
                    } else {
                        Result.failure(IllegalStateException("Could not enter text"))
                    }
                }
            }
            ActionType.SCROLL -> {
                val dir = planned.direction?.lowercase() ?: "down"
                val ok = dispatchScrollGesture(dir, screenWidth, screenHeight)
                if (ok) Result.success("Scrolled $dir")
                else Result.failure(IllegalStateException("Scroll failed"))
            }
            ActionType.BACK -> if (performGlobalAction(GLOBAL_ACTION_BACK)) Result.success("Back") else Result.failure(IllegalStateException("Back failed"))
            ActionType.HOME -> if (performGlobalAction(GLOBAL_ACTION_HOME)) Result.success("Home") else Result.failure(IllegalStateException("Home failed"))
            ActionType.RECENTS -> if (performGlobalAction(GLOBAL_ACTION_RECENTS)) Result.success("Recents") else Result.failure(IllegalStateException("Recents failed"))
            ActionType.NOTIFICATIONS -> if (performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)) Result.success("Notifications") else Result.failure(IllegalStateException("Notifications failed"))
            ActionType.QUICK_SETTINGS -> if (performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)) Result.success("Quick Settings") else Result.failure(IllegalStateException("Quick Settings failed"))
            ActionType.OPEN_APP -> AppLauncherHelper.launchApp(this, planned.appName.orEmpty())
            ActionType.WAIT -> Result.success("Waited")
            ActionType.COMPLETE -> Result.success(planned.reasoning)
            ActionType.FAIL -> Result.failure(IllegalStateException(planned.reasoning))
        }
    }

    private fun clickNodeOrParent(targetNode: ScreenNode): Boolean {
        var node = ScreenTreeExtractor.findNodeAtBounds(rootInActiveWindow, targetNode.bounds)
        var hops = 0
        while (node != null && hops < 4) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            node = node.parent
            hops++
        }
        return false
    }

    private suspend fun dispatchTapGesture(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path = Path().apply { moveTo(x.coerceAtLeast(1f), y.coerceAtLeast(1f)) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!accepted && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchScrollGesture(
        direction: String,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean = suspendCancellableCoroutine { cont ->
        val cx = screenWidth / 2f
        val cy = screenHeight / 2f
        val path = Path()
        when (direction) {
            "up" -> {
                path.moveTo(cx, screenHeight * 0.25f)
                path.lineTo(cx, screenHeight * 0.75f)
            }
            "left" -> {
                path.moveTo(screenWidth * 0.2f, cy)
                path.lineTo(screenWidth * 0.8f, cy)
            }
            "right" -> {
                path.moveTo(screenWidth * 0.8f, cy)
                path.lineTo(screenWidth * 0.2f, cy)
            }
            else -> {
                path.moveTo(cx, screenHeight * 0.75f)
                path.lineTo(cx, screenHeight * 0.25f)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!accepted && cont.isActive) cont.resume(false)
    }

    companion object {
        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        private var instanceRef: WeakReference<PhoneAgentAccessibilityService>? = null

        fun getInstance(): PhoneAgentAccessibilityService? = instanceRef?.get()
    }
}
