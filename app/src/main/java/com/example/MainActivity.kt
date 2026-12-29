package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.agent.WakeWordForegroundService
import com.example.ai.configureAppCheck
import com.example.ui.MainViewModel
import com.example.ui.components.MinimalDisclosureDialog
import com.example.ui.i18n.copyFor
import com.example.ui.screens.CommandScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.RoutinesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.NirobTheme

const val ROUTE_ASSISTANT = "assistant"
const val ROUTE_SHORTCUTS = "shortcuts"
const val ROUTE_HISTORY = "history"
const val ROUTE_SETTINGS = "settings"

private data class NavTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before Compose UI, ViewModels, or Firebase calls.
        configureAppCheck(this, intent)

        val shouldStartVoice = intent?.getBooleanExtra(WakeWordForegroundService.EXTRA_START_VOICE, false) == true

        enableEdgeToEdge()
        setContent {
            val viewModel: MainViewModel = viewModel()
            val preferences by viewModel.preferences.collectAsStateWithLifecycle()

            LaunchedEffect(shouldStartVoice) {
                if (shouldStartVoice) {
                    viewModel.startVoiceListening()
                }
            }

            NirobTheme(themeMode = preferences.themeMode) {
                NirobApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun NirobApp(viewModel: MainViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_ASSISTANT

    val runtimeState by viewModel.runtimeState.collectAsStateWithLifecycle()
    val liveSteps by viewModel.liveSteps.collectAsStateWithLifecycle()
    val serviceConnected by viewModel.serviceConnected.collectAsStateWithLifecycle()
    val wakeWordRunning by viewModel.wakeWordRunning.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val routines by viewModel.routines.collectAsStateWithLifecycle()
    val sessions by viewModel.filteredSessions.collectAsStateWithLifecycle()
    val logSearch by viewModel.logSearchQuery.collectAsStateWithLifecycle()
    val logFilter by viewModel.logStatusFilter.collectAsStateWithLifecycle()
    val commandInput by viewModel.commandInput.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val showDisclosure by viewModel.showDisclosure.collectAsStateWithLifecycle()

    val copy = copyFor(preferences.language)

    val tabs = listOf(
        NavTab(ROUTE_ASSISTANT, copy.navAssistant, Icons.Rounded.GraphicEq, Icons.Outlined.GraphicEq),
        NavTab(ROUTE_SHORTCUTS, copy.navShortcuts, Icons.Rounded.Bolt, Icons.Outlined.Bolt),
        NavTab(ROUTE_HISTORY, copy.navHistory, Icons.Rounded.History, Icons.Outlined.History),
        NavTab(ROUTE_SETTINGS, copy.navSettings, Icons.Rounded.Settings, Icons.Outlined.Settings)
    )

    val navigateTo: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail && !imeVisible) {
                    Column {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ) {
                            tabs.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(tab.route) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onSurface,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        indicatorColor = Color.Transparent,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag("nav_${tab.route}")
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onSurface,
                                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                    indicatorColor = Color.Transparent,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag("nav_rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = ROUTE_ASSISTANT,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp)
                    ) {
                        composable(ROUTE_ASSISTANT) {
                            CommandScreen(
                                runtimeState = runtimeState,
                                liveSteps = liveSteps,
                                serviceConnected = serviceConnected,
                                wakeWordRunning = wakeWordRunning,
                                preferences = preferences,
                                routines = routines,
                                commandInput = commandInput,
                                voiceState = voiceState,
                                copy = copy,
                                onCommandInputChange = viewModel::updateCommandInput,
                                onSubmitCommand = viewModel::submitCommand,
                                onEnableControl = viewModel::openDisclosure,
                                onOpenVoicePanel = viewModel::openSiriOverlayPanel,
                                onApprove = viewModel::approvePending,
                                onDeny = viewModel::denyPending,
                                onStop = viewModel::stopTask,
                                onStartVoice = viewModel::startVoiceListening,
                                onStopVoice = viewModel::stopVoiceListening,
                                onToggleSpeechLocale = viewModel::toggleSpeechLocale,
                                onResetIdle = viewModel::resetToIdle
                            )
                        }
                        composable(ROUTE_SHORTCUTS) {
                            RoutinesScreen(
                                routines = routines,
                                language = preferences.language,
                                copy = copy,
                                onRunRoutine = { routine ->
                                    viewModel.runRoutine(routine) { navigateTo(ROUTE_ASSISTANT) }
                                },
                                onSaveRoutine = viewModel::saveRoutine,
                                onDeleteRoutine = viewModel::deleteRoutine
                            )
                        }
                        composable(ROUTE_HISTORY) {
                            LogsScreen(
                                sessions = sessions,
                                searchQuery = logSearch,
                                activeFilter = logFilter,
                                copy = copy,
                                onSearchChange = viewModel::updateLogSearch,
                                onFilterChange = viewModel::updateLogFilter,
                                onDeleteSession = viewModel::deleteSession,
                                onClearAll = viewModel::clearAllLogs
                            )
                        }
                        composable(ROUTE_SETTINGS) {
                            SettingsScreen(
                                preferences = preferences,
                                serviceConnected = serviceConnected,
                                wakeWordRunning = wakeWordRunning,
                                copy = copy,
                                onOpenDisclosure = viewModel::openDisclosure,
                                onOpenSystemSettings = viewModel::openAccessibilitySettingsDirect,
                                onThemeSelected = viewModel::setThemeMode,
                                onLanguageSelected = viewModel::setLanguage,
                                onWakeWordToggle = viewModel::setWakeWordEnabled,
                                onAutoRunToggle = viewModel::setAutoRunAfterSpeech,
                                onOverlayToggle = viewModel::setOverlayEnabled,
                                onIdleBubbleToggle = viewModel::setShowIdleBubble,
                                onVisionToggle = viewModel::setVisionEnabled,
                                onConfirmRiskyToggle = viewModel::setConfirmRisky,
                                onVoiceFeedbackToggle = viewModel::setVoiceFeedback,
                                onMaxStepsChange = viewModel::setMaxSteps
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDisclosure) {
        MinimalDisclosureDialog(
            copy = copy,
            onAccept = viewModel::acceptDisclosureAndOpenSettings,
            onDismiss = viewModel::dismissDisclosure
        )
    }
}
