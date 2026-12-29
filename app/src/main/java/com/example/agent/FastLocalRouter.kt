package com.example.agent

import com.example.data.ActionType
import com.example.data.PlannedAction

/**
 * Zero-latency on-device command router for instant single-step navigation and app launches.
 * Bypasses cloud inference completely (< 100ms execution) when the command matches cleanly.
 */
object FastLocalRouter {
    fun matchInstantAction(rawCommand: String): PlannedAction? {
        val text = rawCommand.trim().lowercase()
        if (text.isEmpty()) return null

        // Multi-step conjunctions should always go to Gemini
        val multiStepMarkers = listOf(" and ", " then ", " kore ", " tarpor ", " এরপর ", " এবং ", " তারপর ", ",")
        if (multiStepMarkers.any { text.contains(it) }) return null

        return when (text) {
            "home", "go home", "হোম", "হোমে যাও", "home e jao" ->
                PlannedAction(ActionType.HOME, reasoning = "Going Home.", spokenSummary = "Home")
            "back", "go back", "ব্যাক", "ব্যাকে যাও", "pechone jao" ->
                PlannedAction(ActionType.BACK, reasoning = "Going back.", spokenSummary = "Back")
            "recents", "recent apps", "রিসেন্ট", "রিসেন্ট অ্যাপ" ->
                PlannedAction(ActionType.RECENTS, reasoning = "Opening Recents.", spokenSummary = "Recents")
            "notifications", "open notifications", "show notifications", "নোটিফিকেশন", "নোটিফিকেশন দেখাও" ->
                PlannedAction(ActionType.NOTIFICATIONS, reasoning = "Opening Notifications.", spokenSummary = "Notifications")
            "quick settings", "control center", "কুইক সেটিংস" ->
                PlannedAction(ActionType.QUICK_SETTINGS, reasoning = "Opening Quick Settings.", spokenSummary = "Quick Settings")
            "wifi", "wifi settings", "open wifi", "wi-fi settings", "ওয়াইফাই", "ওয়াইফাই সেটিংস" ->
                PlannedAction(ActionType.OPEN_APP, appName = "wifi settings", reasoning = "Opening Wi-Fi settings.", spokenSummary = "Wi-Fi settings")
            "bluetooth", "bluetooth settings", "open bluetooth", "ব্লুটুথ", "ব্লুটুথ সেটিংস" ->
                PlannedAction(ActionType.OPEN_APP, appName = "bluetooth settings", reasoning = "Opening Bluetooth settings.", spokenSummary = "Bluetooth settings")
            "settings", "open settings", "সেটিংস", "সেটিংস খোলো", "settings kholo" ->
                PlannedAction(ActionType.OPEN_APP, appName = "settings", reasoning = "Opening Settings.", spokenSummary = "Settings")
            "scroll down", "নিচে যাও", "নিচে স্ক্রল করো" ->
                PlannedAction(ActionType.SCROLL, direction = "down", reasoning = "Scrolling down.", spokenSummary = "Scrolling down")
            "scroll up", "উপরে যাও", "উপরে স্ক্রল করো" ->
                PlannedAction(ActionType.SCROLL, direction = "up", reasoning = "Scrolling up.", spokenSummary = "Scrolling up")
            else -> matchOpenApp(text)
        }
    }

    private fun matchOpenApp(lower: String): PlannedAction? {
        val prefixes = listOf("open ", "launch ", "start ", "খোলো ", "ওপেন ")
        for (prefix in prefixes) {
            if (lower.startsWith(prefix)) {
                val app = lower.removePrefix(prefix).trim().removeSuffix(" app").trim()
                if (app.isNotBlank() && app.split(" ").size <= 2) {
                    return PlannedAction(
                        action = ActionType.OPEN_APP,
                        appName = app,
                        reasoning = "Opening $app.",
                        spokenSummary = "Opening $app"
                    )
                }
            }
        }
        val suffixes = listOf(" open koro", " open", " খোলো", " ওপেন করো", " ওপেন")
        for (suffix in suffixes) {
            if (lower.endsWith(suffix)) {
                val app = lower.removeSuffix(suffix).trim()
                if (app.isNotBlank() && app.split(" ").size <= 2) {
                    return PlannedAction(
                        action = ActionType.OPEN_APP,
                        appName = app,
                        reasoning = "Opening $app.",
                        spokenSummary = "Opening $app"
                    )
                }
            }
        }
        return null
    }
}
