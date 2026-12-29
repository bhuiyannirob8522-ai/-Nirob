package com.example.agent

import com.example.data.ActionType
import com.example.data.PlannedAction
import com.example.data.RiskCheckResult
import com.example.data.ScreenNode

object RiskGuardrail {
    private val HIGH_RISK_KEYWORDS = listOf(
        // Financial & purchases
        "pay", "payment", "purchase", "buy now", "checkout", "place order", "transfer",
        "send money", "cash out", "bkash", "nagad", "rocket", "bank", "confirm payment",
        "পেমেন্ট", "টাকা পাঠান", "ক্যাশ আউট", "কিনুন", "অর্ডার করুন", "ট্রান্সফার",
        // Messaging & publishing
        "send", "send message", "post", "publish", "tweet", "reply", "submit", "email",
        "পাঠান", "মেসেজ পাঠান", "পোস্ট করুন", "সাবমিট",
        // Destructive actions
        "delete", "remove", "erase", "uninstall", "factory reset", "reset", "clear data",
        "clear storage", "format", "wipe", "block", "report",
        "ডিলিট", "মুছুন", "মুছে ফেলুন", "আনইনস্টল", "রিসেট", "ফ্যাক্টরি রিসেট", "ব্লক",
        // Security / credentials / calls
        "password", "passcode", "pin", "otp", "verification code", "security code",
        "call", "dial", "emergency", "sos", "power off", "restart", "shutdown",
        "পাসওয়ার্ড", "পিন", "ওটিপি", "কল করুন", "ডায়াল", "রিস্টার্ট", "বন্ধ করুন"
    )

    private val SAFE_NAVIGATION_ACTIONS = setOf(
        ActionType.BACK,
        ActionType.HOME,
        ActionType.RECENTS,
        ActionType.SCROLL,
        ActionType.WAIT,
        ActionType.NOTIFICATIONS,
        ActionType.QUICK_SETTINGS,
        ActionType.COMPLETE,
        ActionType.FAIL
    )

    fun evaluate(
        plannedAction: PlannedAction,
        targetNode: ScreenNode?,
        confirmRiskyEnabled: Boolean
    ): RiskCheckResult {
        if (!confirmRiskyEnabled) {
            return RiskCheckResult(requiresConfirmation = false)
        }
        if (plannedAction.action in SAFE_NAVIGATION_ACTIONS) {
            return RiskCheckResult(requiresConfirmation = false)
        }

        if (plannedAction.isRisky) {
            return RiskCheckResult(
                requiresConfirmation = true,
                reason = plannedAction.riskReason?.takeIf { it.isNotBlank() }
                    ?: "Sensitive action flagged by AI / ঝুঁকিপূর্ণ অ্যাকশন"
            )
        }

        val combinedText = buildString {
            append(targetNode?.text.orEmpty()).append(' ')
            append(targetNode?.contentDescription.orEmpty()).append(' ')
            append(targetNode?.hintText.orEmpty()).append(' ')
            append(targetNode?.viewId.orEmpty()).append(' ')
            append(plannedAction.reasoning).append(' ')
            append(plannedAction.text.orEmpty())
        }.lowercase()

        val matched = HIGH_RISK_KEYWORDS.firstOrNull { keyword ->
            combinedText.contains(keyword)
        }

        // Avoid blocking harmless app search typing like "search youtube"
        if (plannedAction.action == ActionType.TYPE) {
            val isPasswordField = targetNode?.viewId?.contains("password", ignoreCase = true) == true ||
                targetNode?.hintText?.contains("password", ignoreCase = true) == true ||
                targetNode?.hintText?.contains("otp", ignoreCase = true) == true ||
                targetNode?.hintText?.contains("pin", ignoreCase = true) == true
            if (isPasswordField) {
                return RiskCheckResult(
                    requiresConfirmation = true,
                    reason = "Sensitive credential/password input detected / পাসওয়ার্ড বা OTP ইনপুট"
                )
            }
            if (matched != null && matched in listOf("password", "otp", "pin", "passcode", "পাসওয়ার্ড", "ওটিপি", "পিন")) {
                return RiskCheckResult(
                    requiresConfirmation = true,
                    reason = "Sensitive field ($matched) requires approval / সংবেদনশীল তথ্য প্রবেশের অনুমতি প্রয়োজন"
                )
            }
            return RiskCheckResult(requiresConfirmation = false)
        }

        if (matched != null && (plannedAction.action == ActionType.TAP || plannedAction.action == ActionType.LONG_PRESS)) {
            return RiskCheckResult(
                requiresConfirmation = true,
                reason = "Matched safety keyword \"$matched\" / নিরাপত্তা যাচাই প্রয়োজন ($matched)"
            )
        }

        return RiskCheckResult(requiresConfirmation = false)
    }
}
