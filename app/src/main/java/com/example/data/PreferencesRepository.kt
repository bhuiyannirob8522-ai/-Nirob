package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.agentDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "nirob_preferences"
)

class PreferencesRepository(private val context: Context) {
    private object Keys {
        val LANGUAGE = stringPreferencesKey("language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val SHOW_IDLE_BUBBLE = booleanPreferencesKey("show_idle_bubble")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val AUTO_RUN_AFTER_SPEECH = booleanPreferencesKey("auto_run_after_speech")
        val VISION_ENABLED = booleanPreferencesKey("vision_enabled")
        val CONFIRM_RISKY = booleanPreferencesKey("confirm_risky")
        val VOICE_FEEDBACK = booleanPreferencesKey("voice_feedback")
        val MAX_STEPS = intPreferencesKey("max_steps")
        val DISCLOSURE_ACCEPTED = booleanPreferencesKey("disclosure_accepted")
        val SPEECH_LOCALE = stringPreferencesKey("speech_locale")
    }

    val preferencesFlow: Flow<AgentPreferences> = context.agentDataStore.data.map { prefs ->
        AgentPreferences(
            language = AppLanguage.fromCode(prefs[Keys.LANGUAGE]),
            themeMode = ThemeMode.fromCode(prefs[Keys.THEME_MODE]),
            overlayEnabled = prefs[Keys.OVERLAY_ENABLED] ?: true,
            showIdleBubble = prefs[Keys.SHOW_IDLE_BUBBLE] ?: false,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            autoRunAfterSpeech = prefs[Keys.AUTO_RUN_AFTER_SPEECH] ?: true,
            visionScreenshotsEnabled = prefs[Keys.VISION_ENABLED] ?: false,
            confirmRiskyActions = prefs[Keys.CONFIRM_RISKY] ?: false,
            voiceFeedbackEnabled = prefs[Keys.VOICE_FEEDBACK] ?: false,
            maxSteps = (prefs[Keys.MAX_STEPS] ?: 15).coerceIn(5, 30),
            disclosureAccepted = prefs[Keys.DISCLOSURE_ACCEPTED] ?: false,
            speechLocale = prefs[Keys.SPEECH_LOCALE] ?: "bn-BD"
        )
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.agentDataStore.edit {
            it[Keys.LANGUAGE] = language.code
            it[Keys.SPEECH_LOCALE] = language.speechLocale
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.agentDataStore.edit { it[Keys.THEME_MODE] = mode.code }
    }

    suspend fun setOverlayEnabled(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.OVERLAY_ENABLED] = enabled }
    }

    suspend fun setShowIdleBubble(show: Boolean) {
        context.agentDataStore.edit { it[Keys.SHOW_IDLE_BUBBLE] = show }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.WAKE_WORD_ENABLED] = enabled }
    }

    suspend fun setAutoRunAfterSpeech(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.AUTO_RUN_AFTER_SPEECH] = enabled }
    }

    suspend fun setVisionEnabled(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.VISION_ENABLED] = enabled }
    }

    suspend fun setConfirmRisky(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.CONFIRM_RISKY] = enabled }
    }

    suspend fun setVoiceFeedback(enabled: Boolean) {
        context.agentDataStore.edit { it[Keys.VOICE_FEEDBACK] = enabled }
    }

    suspend fun setMaxSteps(steps: Int) {
        context.agentDataStore.edit { it[Keys.MAX_STEPS] = steps.coerceIn(5, 30) }
    }

    suspend fun setDisclosureAccepted(accepted: Boolean) {
        context.agentDataStore.edit { it[Keys.DISCLOSURE_ACCEPTED] = accepted }
    }

    suspend fun setSpeechLocale(locale: String) {
        context.agentDataStore.edit { it[Keys.SPEECH_LOCALE] = locale }
    }
}
