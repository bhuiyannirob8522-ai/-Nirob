package com.example.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

object AppLauncherHelper {
    data class LaunchableApp(
        val label: String,
        val packageName: String
    )

    fun listLaunchableApps(context: Context): List<LaunchableApp> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PackageManager.ResolveInfoFlags.of(0L)
        } else null

        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && flags != null) {
            pm.queryIntentActivities(intent, flags)
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }

        return resolveInfos
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isBlank()) null else LaunchableApp(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun launchApp(context: Context, query: String): Result<String> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("App name is empty"))

        // Common system shortcuts
        when (cleaned.lowercase()) {
            "settings", "setting", "সেটিংস" -> {
                val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Result.success("Opened Settings")
            }
            "wifi", "wi-fi", "wifi settings", "ওয়াইফাই" -> {
                val intent = Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Result.success("Opened Wi-Fi Settings")
            }
            "bluetooth", "bluetooth settings", "ব্লুটুথ" -> {
                val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Result.success("Opened Bluetooth Settings")
            }
            "display", "display settings" -> {
                val intent = Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Result.success("Opened Display Settings")
            }
        }

        val pm = context.packageManager
        // Direct package name match
        pm.getLaunchIntentForPackage(cleaned)?.let { launchIntent ->
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            return Result.success("Opened $cleaned")
        }

        val apps = listLaunchableApps(context)
        val exact = apps.firstOrNull {
            it.label.equals(cleaned, ignoreCase = true) ||
                it.packageName.equals(cleaned, ignoreCase = true)
        }
        val partial = exact ?: apps.firstOrNull {
            it.label.contains(cleaned, ignoreCase = true) ||
                cleaned.contains(it.label, ignoreCase = true) ||
                it.packageName.contains(cleaned, ignoreCase = true)
        }

        return if (partial != null) {
            val intent = pm.getLaunchIntentForPackage(partial.packageName)
                ?: return Result.failure(IllegalStateException("No launch intent for ${partial.label}"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            Result.success("Opened ${partial.label}")
        } else {
            Result.failure(IllegalStateException("App not found: $cleaned"))
        }
    }
}
