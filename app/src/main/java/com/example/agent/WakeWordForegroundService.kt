package com.example.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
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
import androidx.core.content.ContextCompat
import com.example.AppContainer
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.sqrt

private const val TAG = "WakeWordService"
private const val CHANNEL_ID = "nirob_wake_channel_v2"
private const val NOTIFICATION_ID = 4091
private const val SAMPLE_RATE = 16_000
private const val VAD_FRAME_SAMPLES = 640 // ~40ms at 16kHz
private const val MIN_VOICE_RMS = 950.0
private const val REQUIRED_ACTIVE_FRAMES = 3 // ~120ms of sustained speech before checking wake phrase

/**
 * Quiet, Siri-style background wake-word service.
 *
 * Uses a completely silent local AudioRecord voice-activity gate while idle so
 * Android's SpeechRecognizer is never looped in a quiet room (eliminating the
 * repeated system beep / tap-tap sound and mic on/off flapping).
 */
class WakeWordForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var vadJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var recognizer: SpeechRecognizer? = null
    private var audioManager: AudioManager? = null

    @Volatile
    private var isPausedForCommand = false
    @Volatile
    private var isDestroyed = false
    @Volatile
    private var isCheckingWakePhrase = false
    @Volatile
    private var wakeMutedMusic = false

    private val unmuteSafetyRunnable = Runnable { restoreAudioIfMuted() }

    private val resumeVadRunnable = Runnable {
        if (!isDestroyed && !isPausedForCommand && !isCheckingWakePhrase) {
            startSilentVadLoop()
        }
    }

    override fun onCreate() {
        super.onCreate()
        isDestroyed = false
        instance = this
        audioManager = getSystemService(AudioManager::class.java)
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
        isCheckingWakePhrase = false
        scheduleVadRestart(200L)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isDestroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        restoreAudioIfMuted()
        stopVadLoop()
        destroyRecognizer()
        serviceScope.cancel()
        _isRunning.value = false
        instance = null
        super.onDestroy()
    }

    fun pauseForActiveCommand() {
        isPausedForCommand = true
        isCheckingWakePhrase = false
        mainHandler.removeCallbacks(resumeVadRunnable)
        stopVadLoop()
        mainHandler.post {
            restoreAudioIfMuted()
            destroyRecognizer()
        }
    }

    fun resumeAfterCommand() {
        if (isDestroyed) return
        val enabled = runCatching {
            AppContainer.getInstance(applicationContext).currentPreferences.wakeWordEnabled
        }.getOrDefault(false)
        if (!enabled) {
            isPausedForCommand = true
            return
        }
        isPausedForCommand = false
        isCheckingWakePhrase = false
        scheduleVadRestart(900L)
    }

    private fun scheduleVadRestart(delayMs: Long) {
        mainHandler.removeCallbacks(resumeVadRunnable)
        if (!isDestroyed && !isPausedForCommand && !isCheckingWakePhrase) {
            mainHandler.postDelayed(resumeVadRunnable, delayMs)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startSilentVadLoop() {
        if (isDestroyed || isPausedForCommand || isCheckingWakePhrase) return
        if (vadJob?.isActive == true) return
        if (!hasMicPermission()) {
            Log.w(TAG, "Microphone permission missing; stopping wake-word service.")
            stopSelf()
            return
        }

        vadJob = serviceScope.launch {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                Log.w(TAG, "Invalid AudioRecord buffer size: $minBuffer")
                return@launch
            }
            val bufferSize = max(minBuffer * 2, VAD_FRAME_SAMPLES * 4)
            var recorder: AudioRecord? = null

            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    delay(2_500L)
                    scheduleVadRestart(500L)
                    return@launch
                }
                audioRecord = recorder
                recorder.startRecording()

                val pcm = ShortArray(VAD_FRAME_SAMPLES)
                var noiseFloor = 280.0
                var activeFrames = 0

                // Let initial mic DC offset settle quietly
                delay(220L)

                while (isActive && !isDestroyed && !isPausedForCommand && !isCheckingWakePhrase) {
                    val read = recorder.read(pcm, 0, pcm.size)
                    if (read <= 0) {
                        delay(40L)
                        continue
                    }

                    var sumSquares = 0.0
                    for (i in 0 until read) {
                        val sample = pcm[i].toDouble()
                        sumSquares += sample * sample
                    }
                    val rms = sqrt(sumSquares / read)
                    val threshold = max(noiseFloor * 3.1, MIN_VOICE_RMS)

                    if (rms >= threshold) {
                        activeFrames++
                        if (activeFrames >= REQUIRED_ACTIVE_FRAMES) {
                            // Voice detected! Release AudioRecord completely before invoking SpeechRecognizer.
                            break
                        }
                    } else {
                        activeFrames = 0
                        // Slowly adapt ambient noise floor upward/downward
                        noiseFloor = (noiseFloor * 0.94 + rms * 0.06).coerceIn(120.0, 900.0)
                    }
                }

                if (activeFrames >= REQUIRED_ACTIVE_FRAMES && !isDestroyed && !isPausedForCommand) {
                    releaseAudioRecord(recorder)
                    recorder = null
                    mainHandler.post { checkWakePhraseOnce() }
                    return@launch
                }
            } catch (se: SecurityException) {
                Log.w(TAG, "AudioRecord permission denied", se)
                stopSelf()
            } catch (e: Exception) {
                Log.w(TAG, "Silent VAD loop error", e)
                if (!isDestroyed && !isPausedForCommand && !isCheckingWakePhrase) {
                    delay(2_000L)
                    scheduleVadRestart(400L)
                }
            } finally {
                recorder?.let { releaseAudioRecord(it) }
                if (audioRecord === recorder) audioRecord = null
            }
        }
    }

    private fun stopVadLoop() {
        vadJob?.cancel()
        vadJob = null
        audioRecord?.let { releaseAudioRecord(it) }
        audioRecord = null
    }

    private fun releaseAudioRecord(recorder: AudioRecord) {
        runCatching {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        }
        runCatching { recorder.release() }
    }

    private fun muteChimeBriefly() {
        val am = audioManager ?: return
        // Never silence media if the user is actively listening to music or watching video.
        if (am.isMusicActive) return
        if (wakeMutedMusic) return
        runCatching {
            if (!am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
                wakeMutedMusic = true
                mainHandler.removeCallbacks(unmuteSafetyRunnable)
                mainHandler.postDelayed(unmuteSafetyRunnable, 950L)
            }
        }
    }

    private fun restoreAudioIfMuted() {
        mainHandler.removeCallbacks(unmuteSafetyRunnable)
        if (!wakeMutedMusic) return
        val am = audioManager
        wakeMutedMusic = false
        if (am != null) {
            runCatching {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
    }

    private fun checkWakePhraseOnce() {
        if (isDestroyed || isPausedForCommand || isCheckingWakePhrase) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Log.w(TAG, "SpeechRecognizer unavailable on device.")
            return
        }

        isCheckingWakePhrase = true
        val sr = ensureRecognizer()
        if (sr == null) {
            isCheckingWakePhrase = false
            scheduleVadRestart(2_200L)
            return
        }

        val locale = runCatching {
            AppContainer.getInstance(applicationContext).currentPreferences.speechLocale
        }.getOrDefault("bn-BD")

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1_100L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }

        muteChimeBriefly()
        runCatching {
            sr.startListening(intent)
        }.onFailure {
            Log.w(TAG, "startListening failed during wake check", it)
            restoreAudioIfMuted()
            destroyRecognizer()
            isCheckingWakePhrase = false
            scheduleVadRestart(2_500L)
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        return runCatching {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            sr.setRecognitionListener(wakeListener)
            recognizer = sr
            sr
        }.onFailure {
            Log.w(TAG, "Failed creating SpeechRecognizer", it)
        }.getOrNull()
    }

    private val wakeListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            // Unmute shortly after the recognizer start chime finishes
            mainHandler.removeCallbacks(unmuteSafetyRunnable)
            mainHandler.postDelayed(unmuteSafetyRunnable, 160L)
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            muteChimeBriefly()
        }

        override fun onError(error: Int) {
            restoreAudioIfMuted()
            if (isDestroyed || isPausedForCommand) return
            isCheckingWakePhrase = false
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    stopSelf()
                    return
                }
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT,
                SpeechRecognizer.ERROR_AUDIO -> {
                    destroyRecognizer()
                    scheduleVadRestart(2_800L)
                }
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    scheduleVadRestart(1_200L)
                }
                else -> {
                    scheduleVadRestart(2_000L)
                }
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isCheckingWakePhrase || isPausedForCommand) return
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            handleWakeMatches(matches, isFinal = false)
        }

        override fun onResults(results: Bundle?) {
            restoreAudioIfMuted()
            if (isDestroyed || isPausedForCommand) return
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val triggered = handleWakeMatches(matches, isFinal = true)
            if (!triggered) {
                isCheckingWakePhrase = false
                // Smooth cooldown before returning to silent local VAD listening
                scheduleVadRestart(1_100L)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handleWakeMatches(matches: List<String>?, isFinal: Boolean): Boolean {
        if (matches.isNullOrEmpty() || isPausedForCommand) return false
        for (raw in matches) {
            val lower = raw.trim().lowercase()
            val wakeMatch = WAKE_PHRASES.firstOrNull { lower.contains(it) } ?: continue
            val trailing = lower.substringAfter(wakeMatch).trim()
                .trimStart(',', '.', '!', '?')
                .trim()

            // If user seems to be speaking a command immediately after the wake word, wait for final result.
            if (!isFinal && trailing.isNotEmpty()) {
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
                // Short delay ensures the wake recognizer has completely released the microphone before Siri panel opens.
                mainHandler.postDelayed({
                    if (isDestroyed) return@postDelayed
                    val liveService = PhoneAgentAccessibilityService.getInstance()
                    if (liveService != null) {
                        liveService.openSiriVoicePanel()
                    } else {
                        val launch = Intent(this, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            putExtra(EXTRA_START_VOICE, true)
                        }
                        startActivity(launch)
                    }
                }, 180L)
            }
            return true
        }
        return false
    }

    private fun destroyRecognizer() {
        val sr = recognizer ?: return
        recognizer = null
        runCatching {
            sr.cancel()
            sr.destroy()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Hey Nirob Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Quietly listens for Hey Nirob"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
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
            .setContentTitle("Nirob is ready")
            .setContentText("Say \"Hey Nirob\" or \"হেই নিরব\"")
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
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
