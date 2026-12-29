package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.agent.VoiceState
import com.example.data.AgentPreferences
import com.example.data.AgentRuntimeState
import com.example.data.AgentStepLog
import com.example.data.AppLanguage
import com.example.data.QuickRoutineEntity
import com.example.ui.components.MinimalStatusTag
import com.example.ui.components.MinimalWaveform
import com.example.ui.components.OptionalConfirmCard
import com.example.ui.i18n.LocalizedCopy
import com.example.ui.theme.ActiveGreen
import com.example.ui.theme.StopRed
import com.example.ui.theme.SubtleAmber
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun CommandScreen(
    runtimeState: AgentRuntimeState,
    liveSteps: List<AgentStepLog>,
    serviceConnected: Boolean,
    wakeWordRunning: Boolean,
    preferences: AgentPreferences,
    routines: List<QuickRoutineEntity>,
    commandInput: String,
    voiceState: VoiceState,
    copy: LocalizedCopy,
    onCommandInputChange: (String) -> Unit,
    onSubmitCommand: (String?) -> Unit,
    onEnableControl: () -> Unit,
    onOpenVoicePanel: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onStop: () -> Unit,
    onStartVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onToggleSpeechLocale: () -> Unit,
    onResetIdle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val listState = rememberLazyListState()
    val composerBringIntoView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val imeVisible = imeBottomPx > 0
    var isInputFocused by remember { mutableStateOf(false) }
    var micDenied by remember { mutableStateOf(false) }

    val composerItemIndex = if (!serviceConnected) 4 else 3

    LaunchedEffect(isInputFocused, imeVisible) {
        if (isInputFocused || imeVisible) {
            delay(80L)
            runCatching {
                listState.animateScrollToItem(composerItemIndex)
                composerBringIntoView.bringIntoView()
            }
        }
    }

    val submitAndHideKeyboard: (String?) -> Unit = { override ->
        keyboardController?.hide()
        focusManager.clearFocus()
        onSubmitCommand(override)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            micDenied = false
            keyboardController?.hide()
            focusManager.clearFocus()
            onStartVoice()
        } else {
            micDenied = true
        }
    }

    val isRunning = runtimeState is AgentRuntimeState.Observing ||
        runtimeState is AgentRuntimeState.Thinking ||
        runtimeState is AgentRuntimeState.Executing ||
        runtimeState is AgentRuntimeState.AwaitingConfirmation ||
        runtimeState is AgentRuntimeState.Paused

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 18.dp,
            bottom = if (imeVisible) 24.dp else 18.dp
        ),
        verticalArrangement = Arrangement.spacedBy(if (imeVisible) 12.dp else 18.dp)
    ) {
        // Minimal header row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Nirob",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (wakeWordRunning) {
                        MinimalStatusTag(
                            label = "Hey Nirob",
                            dotColor = MaterialTheme.colorScheme.secondary
                        )
                    }
                    MinimalStatusTag(
                        label = if (serviceConnected) copy.serviceOn else copy.serviceOff,
                        dotColor = if (serviceConnected) ActiveGreen else SubtleAmber
                    )
                }
            }
        }

        // Clean setup prompt banner only when Accessibility is turned off
        if (!serviceConnected) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = copy.setupTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = copy.setupBody,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onEnableControl,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("enable_control_button")
                        ) {
                            Text(copy.setupAction)
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // Calm Siri-style centerpiece greeting & waveform
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (imeVisible || liveSteps.isNotEmpty() || isRunning) 2.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (imeVisible) 8.dp else 14.dp)
            ) {
                MinimalWaveform(
                    active = isRunning || voiceState is VoiceState.Listening,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.height(if (imeVisible) 20.dp else 28.dp)
                )
                Text(
                    text = when {
                        voiceState is VoiceState.Listening -> copy.listening
                        runtimeState is AgentRuntimeState.Observing ->
                            "Checking ${runtimeState.activePackage.substringAfterLast('.')}…"
                        runtimeState is AgentRuntimeState.Thinking -> runtimeState.previewText
                        runtimeState is AgentRuntimeState.Executing -> runtimeState.reasoning
                        runtimeState is AgentRuntimeState.Completed -> runtimeState.summary
                        runtimeState is AgentRuntimeState.Failed -> runtimeState.errorMessage
                        else -> copy.greetingIdle
                    },
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = if (isRunning || runtimeState is AgentRuntimeState.Completed) 20.sp else 27.sp,
                        lineHeight = if (isRunning || runtimeState is AgentRuntimeState.Completed) 26.sp else 33.sp
                    ),
                    color = if (runtimeState is AgentRuntimeState.Failed) StopRed
                    else MaterialTheme.colorScheme.onBackground
                )

                if (serviceConnected && !isRunning) {
                    TextButton(
                        onClick = onOpenVoicePanel,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("open_voice_panel_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = copy.tryVoicePanel,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }

        // Optional confirmation card (only if user turns confirmation ON in Settings)
        item {
            AnimatedVisibility(visible = runtimeState is AgentRuntimeState.AwaitingConfirmation) {
                if (runtimeState is AgentRuntimeState.AwaitingConfirmation) {
                    OptionalConfirmCard(
                        state = runtimeState,
                        copy = copy,
                        onApprove = onApprove,
                        onDeny = onDeny
                    )
                }
            }
        }

        // Clean pill-style command composer
        item(key = "composer") {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(composerBringIntoView)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = commandInput,
                        onValueChange = onCommandInputChange,
                        placeholder = {
                            Text(
                                text = copy.commandHint,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        minLines = 1,
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitAndHideKeyboard(null) }),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                isInputFocused = state.isFocused
                                if (state.isFocused) {
                                    scope.launch {
                                        delay(120L)
                                        runCatching { composerBringIntoView.bringIntoView() }
                                    }
                                }
                            }
                            .testTag("command_input")
                    )

                    if (micDenied) {
                        Text(
                            text = "Allow microphone permission to speak commands.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SubtleAmber,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    } else if (voiceState is VoiceState.Error) {
                        Text(
                            text = voiceState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = StopRed,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                onClick = onToggleSpeechLocale,
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("speech_locale_chip")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                ) {
                                    Text(
                                        text = if (preferences.speechLocale == "bn-BD") "বাংলা" else "EN",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                            val listening = voiceState is VoiceState.Listening
                            IconButton(
                                onClick = {
                                    if (listening) onStopVoice() else {
                                        keyboardController?.hide()
                                        focusManager.clearFocus()
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) onStartVoice()
                                        else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = if (listening) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    contentColor = if (listening) Color.White
                                    else MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.testTag("voice_mic_button")
                            ) {
                                Icon(
                                    imageVector = if (listening) Icons.Rounded.Stop else Icons.Rounded.Mic,
                                    contentDescription = stringResource(R.string.cd_voice_input),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        if (!isRunning) {
                            IconButton(
                                onClick = { submitAndHideKeyboard(null) },
                                enabled = commandInput.isNotBlank(),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("run_command_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = stringResource(R.string.cd_send_command),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        } else {
                            Button(
                                onClick = onStop,
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = StopRed,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("stop_task_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(copy.stop)
                            }
                        }
                    }
                }
            }
        }

        // Quick shortcut pills
        if (routines.isNotEmpty() && !isRunning) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(routines.take(6), key = { it.id }) { r ->
                        val label = if (preferences.language == AppLanguage.BN) r.titleBn else r.titleEn
                        Surface(
                            onClick = { submitAndHideKeyboard(r.prompt) },
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("quick_chip_${r.id}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Clean completion dismiss bar
        if (runtimeState is AgentRuntimeState.Completed ||
            runtimeState is AgentRuntimeState.Failed ||
            runtimeState is AgentRuntimeState.Cancelled
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onResetIdle) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Clear")
                    }
                }
            }
        }

        // Clean step history sheet when steps exist
        if (liveSteps.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        liveSteps.forEachIndexed { idx, step ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (step.outcome.startsWith("ERR")) StopRed.copy(alpha = 0.12f)
                                            else ActiveGreen.copy(alpha = 0.12f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = if (step.outcome.startsWith("ERR")) StopRed else ActiveGreen,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = step.reasoning,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = step.targetSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (idx < liveSteps.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
