package com.example.ui

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.agent.PhoneAgentAccessibilityService
import com.example.agent.VoiceCommandHelper
import com.example.agent.VoiceState
import com.example.agent.WakeWordForegroundService
import com.example.data.AgentPreferences
import com.example.data.AgentRuntimeState
import com.example.data.AgentStepLog
import com.example.data.AppLanguage
import com.example.data.QuickRoutineEntity
import com.example.data.SessionWithSteps
import com.example.data.ThemeMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = AppContainer.getInstance(application)
    private val voiceHelper = VoiceCommandHelper(application)

    val runtimeState: StateFlow<AgentRuntimeState> = container.agentController.runtimeState
    val liveSteps: StateFlow<List<AgentStepLog>> = container.agentController.liveSteps
    val serviceConnected: StateFlow<Boolean> = PhoneAgentAccessibilityService.isConnected
    val wakeWordRunning: StateFlow<Boolean> = WakeWordForegroundService.isRunning
    val voiceState: StateFlow<VoiceState> = voiceHelper.voiceState

    val preferences: StateFlow<AgentPreferences> = container.preferencesRepository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AgentPreferences())

    val routines: StateFlow<List<QuickRoutineEntity>> = container.repository.routines
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _logSearchQuery = MutableStateFlow("")
    val logSearchQuery: StateFlow<String> = _logSearchQuery.asStateFlow()

    private val _logStatusFilter = MutableStateFlow("ALL")
    val logStatusFilter: StateFlow<String> = _logStatusFilter.asStateFlow()

    val filteredSessions: StateFlow<List<SessionWithSteps>> = combine(
        container.repository.sessionsWithSteps,
        _logSearchQuery,
        _logStatusFilter
    ) { all, query, filter ->
        all.filter { item ->
            val matchesFilter = filter == "ALL" || item.session.status.equals(filter, ignoreCase = true)
            val q = query.trim()
            val matchesQuery = q.isEmpty() ||
                item.session.command.contains(q, ignoreCase = true) ||
                item.session.summary.contains(q, ignoreCase = true)
            matchesFilter && matchesQuery
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _commandInput = MutableStateFlow("")
    val commandInput: StateFlow<String> = _commandInput.asStateFlow()

    private val _showDisclosure = MutableStateFlow(false)
    val showDisclosure: StateFlow<Boolean> = _showDisclosure.asStateFlow()

    private var voiceStartJob: Job? = null

    fun updateCommandInput(text: String) {
        if (voiceHelper.voiceState.value is VoiceState.Listening) {
            stopVoiceForTyping()
        }
        _commandInput.value = text
    }

    fun stopVoiceForTyping() {
        voiceStartJob?.cancel()
        voiceStartJob = null
        if (voiceHelper.voiceState.value !is VoiceState.Idle) {
            voiceHelper.stop()
        }
    }

    fun updateLogSearch(query: String) {
        _logSearchQuery.value = query
    }

    fun updateLogFilter(filter: String) {
        _logStatusFilter.value = filter
    }

    fun submitCommand(overridePrompt: String? = null) {
        stopVoiceForTyping()
        val text = (overridePrompt ?: _commandInput.value).trim()
        if (text.isEmpty()) return
        if (!serviceConnected.value) {
            _showDisclosure.value = true
            return
        }
        if (overridePrompt != null) _commandInput.value = text
        container.agentController.startTask(text)
    }

    fun openSiriOverlayPanel() {
        val service = PhoneAgentAccessibilityService.getInstance()
        if (service != null) {
            service.openSiriVoicePanel()
        } else {
            _showDisclosure.value = true
        }
    }

    fun runRoutine(routine: QuickRoutineEntity, onNavigateHome: () -> Unit) {
        viewModelScope.launch { container.repository.markRoutineRun(routine.id) }
        _commandInput.value = routine.prompt
        onNavigateHome()
        if (!serviceConnected.value) {
            _showDisclosure.value = true
            return
        }
        container.agentController.startTask(routine.prompt)
    }

    fun saveRoutine(id: Long, titleEn: String, titleBn: String, prompt: String, category: String, iconKey: String) {
        if (titleEn.isBlank() || prompt.isBlank()) return
        viewModelScope.launch {
            container.repository.saveRoutine(id, titleEn, titleBn, prompt, category, iconKey)
        }
    }

    fun deleteRoutine(id: Long) {
        viewModelScope.launch { container.repository.deleteRoutine(id) }
    }

    fun approvePending() = container.agentController.approvePendingAction()
    fun denyPending() = container.agentController.denyPendingAction()
    fun togglePause() = container.agentController.togglePause()
    fun stopTask() = container.agentController.stopTask()
    fun resetToIdle() = container.agentController.resetToIdle()

    fun openDisclosure() { _showDisclosure.value = true }
    fun dismissDisclosure() { _showDisclosure.value = false }

    fun acceptDisclosureAndOpenSettings() {
        _showDisclosure.value = false
        viewModelScope.launch { container.preferencesRepository.setDisclosureAccepted(true) }
        openAccessibilitySettingsDirect()
    }

    fun openAccessibilitySettingsDirect() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        getApplication<Application>().startActivity(intent)
    }

    private fun resumeWakeWordIfEnabled() {
        if (preferences.value.wakeWordEnabled) {
            WakeWordForegroundService.getInstance()?.resumeAfterCommand()
        }
    }

    fun startVoiceListening() {
        val locale = preferences.value.speechLocale
        val autoRun = preferences.value.autoRunAfterSpeech
        voiceStartJob?.cancel()
        val wakeWasRunning = wakeWordRunning.value
        WakeWordForegroundService.getInstance()?.pauseForActiveCommand()
        voiceStartJob = viewModelScope.launch {
            if (wakeWasRunning) delay(180L)
            voiceHelper.startListening(
                localeTag = locale,
                onPartial = { partial -> _commandInput.value = partial },
                onResult = { transcript ->
                    _commandInput.value = transcript
                    if (autoRun && serviceConnected.value) {
                        container.agentController.startTask(transcript)
                    } else {
                        resumeWakeWordIfEnabled()
                    }
                },
                onEnded = { resumeWakeWordIfEnabled() }
            )
        }
    }

    fun stopVoiceListening() {
        voiceStartJob?.cancel()
        voiceStartJob = null
        voiceHelper.stop()
        resumeWakeWordIfEnabled()
    }

    fun toggleSpeechLocale() {
        val next = if (preferences.value.speechLocale == "bn-BD") "en-US" else "bn-BD"
        viewModelScope.launch { container.preferencesRepository.setSpeechLocale(next) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { container.preferencesRepository.setThemeMode(mode) }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch { container.preferencesRepository.setLanguage(language) }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setWakeWordEnabled(enabled) }
        val app = getApplication<Application>()
        if (enabled) WakeWordForegroundService.start(app) else WakeWordForegroundService.stop(app)
    }

    fun setAutoRunAfterSpeech(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setAutoRunAfterSpeech(enabled) }
    }

    fun setOverlayEnabled(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setOverlayEnabled(enabled) }
    }

    fun setShowIdleBubble(show: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setShowIdleBubble(show) }
    }

    fun setVisionEnabled(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setVisionEnabled(enabled) }
    }

    fun setConfirmRisky(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setConfirmRisky(enabled) }
    }

    fun setVoiceFeedback(enabled: Boolean) {
        viewModelScope.launch { container.preferencesRepository.setVoiceFeedback(enabled) }
    }

    fun setMaxSteps(steps: Int) {
        viewModelScope.launch { container.preferencesRepository.setMaxSteps(steps) }
    }

    fun deleteSession(sessionId: Long) {
        viewModelScope.launch { container.repository.deleteSession(sessionId) }
    }

    fun clearAllLogs() {
        viewModelScope.launch { container.repository.clearAllSessions() }
    }

    override fun onCleared() {
        voiceStartJob?.cancel()
        voiceHelper.stop()
        super.onCleared()
    }
}
