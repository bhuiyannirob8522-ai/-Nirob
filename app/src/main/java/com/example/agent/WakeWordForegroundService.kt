package com.example.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.AppContainer
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "WakeWordService"
private const val CHANNEL_ID = "nirob_wake_channel"
private const val NOTIFICATION_ID = 4091

class WakeWordForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var isPausedForCommand = false
    private var isDestroyed = false

    private val restartRunnable = Runnable {
        if (!isDestroyed && !isPausedForCommand) {
            beginListeningCycle()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isDestroyed = false
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        _isRunning.value = true
        isPausedForCommand = false
        scheduleRestart(120L)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isDestroyed = true
        handler.removeCallbacks(restartRunnable)
        destroyRecognizer()
        _isRunning.value = false
        instance = null
        super.onDestroy()
    }

    fun pauseForActiveCommand() {
        isPausedForCommand = true
        handler.removeCallbacks(restartRunnable)
        destroyRecognizer()
    }

    fun resumeAfterCommand() {
        if (isDestroyed) return
        isPausedForCommand = false
        scheduleRestart(600L)
    }

    private fun scheduleRestart(delayMs: Long) {
        handler.removeCallbacks(restartRunnable)
        if (!isDestroyed && !isPausedForCommand) {
            handler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun beginListeningCycle() {
        if (isDestroyed || isPausedForCommand) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.w(TAG, "SpeechRecognizer unavailable on device.")
            return
        }
        destroyRecognizer()

        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    if (isDestroyed || isPausedForCommand) return
                    val delay = when (error) {
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 900L
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            stopSelf()
                            return
                        }
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 220L
                        else -> 700L
                    }
                    scheduleRestart(delay)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    checkMatchesForWakeWord(matches, isFinal = false)
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val triggered = checkMatchesForWakeWord(matches, isFinal = true)
                    if (!triggered) {
                        scheduleRestart(200L)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val locale = AppContainer.getInstance(applicationContext).currentPreferences.speechLocale
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            }
            sr.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed starting wake-word recognizer", e)
            scheduleRestart(1200L)
        }
    }

    private fun checkMatchesForWakeWord(matches: List<String>?, isFinal: Boolean): Boolean {
        if (matches.isNullOrEmpty() || isPausedForCommand) return false
        for (raw in matches) {
            val lower = raw.trim().lowercase()
            val wakeMatch = WAKE_PHRASES.firstOrNull { lower.contains(it) } ?: continue
            val trailing = lower.substringAfter(wakeMatch).trim()
                .trimStart(',', '.', '!', '?')
                .trim()

            // Wait for final result if the user appears to be speaking an inline command
            if (!isFinal && trailing.isNotEmpty() && trailing.length < 4) {
                continue
            }

            pauseForActiveCommand()
            val container = AppContainer.getInstance(applicationContext)
            val accessService = PhoneAgentAccessibilityService.getInstance()
            if (trailing.length >= 3 && isFinal) {
                accessService?.triggerHaptic()
                accessService?.showActivePanelWithText(trailing)
                container.agentController.startTask(trailing)
            } else {
                if (accessService != null) {
                    accessService.openSiriVoicePanel()
                } else {
                    val launch = Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(EXTRA_START_VOICE, true)
                    }
                    startActivity(launch)
                }
            }
            return true
        }
        return false
    }

    private fun destroyRecognizer() {
        runCatching {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hey Nirob Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active while listening for Hey Nirob"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeWordForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nirob_logo)
            .setContentTitle("Nirob is listening")
            .setContentText("Say \"Hey Nirob\" or \"হেই নিরব\"")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent)
            .addAction(0, "Turn Off", stopIntent)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.example.action.STOP_WAKE_WORD"
        const val EXTRA_START_VOICE = "extra_start_voice"

        private val WAKE_PHRASES = listOf(
            "hey nirob", "hey niro", "hey neero", "hi nirob", "ok nirob",
            "okay nirob", "hello nirob", "hey nirab", "hi nirab",
            "হেই নিরব", "হাই নিরব", "ওকে নিরব", "নিরব"
        )

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        @Volatile
        private var instance: WakeWordForegroundService? = null

        fun getInstance(): WakeWordForegroundService? = instance

        fun start(context: Context) {
            val intent = Intent(context, WakeWordForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordForegroundService::class.java))
        }
    }
}
