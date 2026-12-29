package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.AgentPreferences
import com.example.data.AppLanguage
import com.example.data.ThemeMode
import com.example.ui.components.MinimalStatusTag
import com.example.ui.i18n.LocalizedCopy
import com.example.ui.theme.ActiveGreen
import com.example.ui.theme.SubtleAmber

@Composable
fun SettingsScreen(
    preferences: AgentPreferences,
    serviceConnected: Boolean,
    wakeWordRunning: Boolean,
    copy: LocalizedCopy,
    onOpenDisclosure: () -> Unit,
    onOpenSystemSettings: () -> Unit,
    onThemeSelected: (ThemeMode) -> Unit,
    onLanguageSelected: (AppLanguage) -> Unit,
    onWakeWordToggle: (Boolean) -> Unit,
    onAutoRunToggle: (Boolean) -> Unit,
    onOverlayToggle: (Boolean) -> Unit,
    onIdleBubbleToggle: (Boolean) -> Unit,
    onVisionToggle: (Boolean) -> Unit,
    onConfirmRiskyToggle: (Boolean) -> Unit,
    onVoiceFeedbackToggle: (Boolean) -> Unit,
    onMaxStepsChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val wakePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val micOk = result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micOk) {
            onWakeWordToggle(true)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Text(
                text = copy.settingsTitle,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        // System section
        item {
            SettingsGroup(title = "System") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSystemSettings() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Accessibility Service",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Required once for screen control",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    MinimalStatusTag(
                        label = if (serviceConnected) copy.serviceOn else copy.serviceOff,
                        dotColor = if (serviceConnected) ActiveGreen else SubtleAmber
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "“Hey Nirob” Wake Word",
                    subtitle = if (wakeWordRunning) "Listening in background for Hey Nirob / হেই নিরব"
                    else "Say Hey Nirob or হেই নিরব to open voice panel",
                    checked = preferences.wakeWordEnabled,
                    onCheckedChange = { enable ->
                        if (enable) {
                            val needs = buildList {
                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                    add(Manifest.permission.RECORD_AUDIO)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    add(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                            if (needs.isEmpty()) onWakeWordToggle(true)
                            else wakePermissionLauncher.launch(needs.toTypedArray())
                        } else {
                            onWakeWordToggle(false)
                        }
                    },
                    testTag = "toggle_wake_word"
                )
            }
        }

        // Control & Speed section
        item {
            SettingsGroup(title = "Control & Speed") {
                SwitchSettingRow(
                    title = "Auto-run after speaking",
                    subtitle = "Start executing immediately when you finish speaking",
                    checked = preferences.autoRunAfterSpeech,
                    onCheckedChange = onAutoRunToggle,
                    testTag = "toggle_auto_run"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "Compact floating panel",
                    subtitle = "Show Siri-style voice and status sheet over apps",
                    checked = preferences.overlayEnabled,
                    onCheckedChange = onOverlayToggle,
                    testTag = "toggle_overlay"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "Show idle pill",
                    subtitle = "Keep a small Nirob trigger visible on the edge",
                    checked = preferences.showIdleBubble,
                    onCheckedChange = onIdleBubbleToggle,
                    testTag = "toggle_idle_bubble"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "Ask before sensitive actions",
                    subtitle = "Off by default for uninterrupted autonomous control",
                    checked = preferences.confirmRiskyActions,
                    onCheckedChange = onConfirmRiskyToggle,
                    testTag = "toggle_confirm_risky"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "Visual screenshots",
                    subtitle = "Off for maximum speed; turn on for image-heavy apps",
                    checked = preferences.visionScreenshotsEnabled,
                    onCheckedChange = onVisionToggle,
                    testTag = "toggle_vision"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SwitchSettingRow(
                    title = "Spoken replies",
                    subtitle = "Speak short completion updates aloud",
                    checked = preferences.voiceFeedbackEnabled,
                    onCheckedChange = onVoiceFeedbackToggle,
                    testTag = "toggle_voice_feedback"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Max steps",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${preferences.maxSteps}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Slider(
                        value = preferences.maxSteps.toFloat(),
                        onValueChange = { onMaxStepsChange(it.toInt()) },
                        valueRange = 5f..30f,
                        steps = 24,
                        modifier = Modifier.testTag("max_steps_slider")
                    )
                }
            }
        }

        // Appearance & Language section
        item {
            SettingsGroup(title = "Appearance & Language") {
                SegmentedSettingRow(
                    label = "Theme",
                    options = listOf(
                        ThemeMode.SYSTEM to "System",
                        ThemeMode.LIGHT to "Light",
                        ThemeMode.DARK to "Dark"
                    ),
                    selected = preferences.themeMode,
                    onSelect = onThemeSelected,
                    tagPrefix = "theme"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(horizontal = 16.dp))
                SegmentedSettingRow(
                    label = "Language",
                    options = listOf(
                        AppLanguage.AUTO to "Auto",
                        AppLanguage.BN to "বাংলা",
                        AppLanguage.EN to "English"
                    ),
                    selected = preferences.language,
                    onSelect = onLanguageSelected,
                    tagPrefix = "lang"
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp)
        )
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun <T> SegmentedSettingRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    tagPrefix: String
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { (value, text) ->
                val isSelected = value == selected
                Surface(
                    onClick = { onSelect(value) },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("${tagPrefix}_${text.lowercase()}")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}
