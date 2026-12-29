package com.example.agent

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.example.data.AgentRuntimeState
import com.example.data.ThemeMode
import kotlin.math.abs

/**
 * Clean, minimal, iOS Siri-inspired floating voice sheet & compact status pill
 * rendered via TYPE_ACCESSIBILITY_OVERLAY (zero extra overlay permission needed).
 *
 * Shifts smoothly above the soft keyboard via SOFT_INPUT_ADJUST_RESIZE + IME
 * WindowInsets padding and hides the keyboard cleanly when submitted or closed.
 */
class FloatingOverlayHud(
    private val service: AccessibilityService,
    private val onSubmitCommand: (String) -> Unit,
    private val onApprove: () -> Unit,
    private val onDeny: () -> Unit,
    private val onStop: () -> Unit,
    private val onDismissVoice: () -> Unit,
    private val onUserTypingStarted: () -> Unit = {}
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val inputMethodManager = service.getSystemService(InputMethodManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var rootFrame: FrameLayout? = null
    private var panelCard: LinearLayout? = null
    private var headerLabel: TextView? = null
    private var stepText: TextView? = null
    private var transcriptInput: EditText? = null
    private var waveformRow: LinearLayout? = null
    private var waveformBars: MutableList<View> = mutableListOf()
    private var voiceActionsRow: LinearLayout? = null
    private var cancelVoiceBtn: Button? = null
    private var sendVoiceBtn: Button? = null
    private var confirmRow: LinearLayout? = null
    private var stopButton: Button? = null
    private var idlePill: TextView? = null

    private var panelParams: WindowManager.LayoutParams? = null
    private var idleParams: WindowManager.LayoutParams? = null

    private var isPanelAttached = false
    private var isIdleAttached = false
    private var isVoiceMode = false
    private var isProgrammaticTextUpdate = false
    private var waveAnimator: ValueAnimator? = null
    private var autoHideRunnable: Runnable? = null

    private var overlayEnabled = true
    private var showIdleBubble = false
    private var themeMode = ThemeMode.SYSTEM

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        service.resources.displayMetrics
    ).toInt()

    private fun isDarkMode(): Boolean = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> {
            val mask = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            mask == Configuration.UI_MODE_NIGHT_YES
        }
    }

    private fun panelBgColor() = Color.parseColor(if (isDarkMode()) "#F2181A20" else "#F7FFFFFF")
    private fun panelStrokeColor() = Color.parseColor(if (isDarkMode()) "#FF2A2D36" else "#FFE3E6EC")
    private fun primaryTextColor() = Color.parseColor(if (isDarkMode()) "#FFF4F5F7" else "#FF111318")
    private fun invertedTextColor() = Color.parseColor(if (isDarkMode()) "#FF111318" else "#FFFFFFFF")
    private fun mutedTextColor() = Color.parseColor(if (isDarkMode()) "#FF9CA3AF" else "#FF6B7280")
    private fun subtleFillColor() = Color.parseColor(if (isDarkMode()) "#FF23262F" else "#FFF1F3F6")
    private fun voiceBlue() = Color.parseColor(if (isDarkMode()) "#FF3B82F6" else "#FF2563EB")

    fun attach() {
        buildBottomPanel()
        buildIdlePill()
        applyVisibilityForIdle()
    }

    @Suppress("DEPRECATION")
    private fun buildBottomPanel() {
        if (isPanelAttached) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
            y = dp(12)
        }
        panelParams = params

        val wrapper = FrameLayout(service).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
            visibility = View.GONE
            setOnApplyWindowInsetsListener { view, insets ->
                val bottomInset = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
                    val navBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                    maxOf(imeBottom, navBottom)
                } else {
                    insets.systemWindowInsetBottom
                }
                view.setPadding(dp(16), dp(8), dp(16), dp(16) + bottomInset)
                insets
            }
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            elevation = dp(18).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(panelBgColor())
                setStroke(dp(1), panelStrokeColor())
            }
        }

        // Top row: Minimal blue waveform + Nirob label + Stop button
        val topRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val waveContainer = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, dp(10), 0)
        }
        waveformBars.clear()
        val barHeights = listOf(8, 16, 22, 14, 9)
        barHeights.forEach { baseH ->
            val bar = View(service).apply {
                layoutParams = LinearLayout.LayoutParams(dp(3), dp(baseH)).apply {
                    marginEnd = dp(3)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(voiceBlue())
                }
            }
            waveContainer.addView(bar)
            waveformBars.add(bar)
        }
        waveformRow = waveContainer

        val labelCol = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(service).apply {
            text = "Nirob"
            setTextColor(primaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val status = TextView(service).apply {
            text = "Listening…"
            setTextColor(mutedTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        labelCol.addView(title)
        labelCol.addView(status)

        val stopBtn = Button(service).apply {
            text = "Stop"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#FFDC2626"))
            }
            minHeight = dp(48)
            minimumWidth = dp(72)
            setPadding(dp(16), 0, dp(16), 0)
            visibility = View.GONE
            setOnClickListener {
                if (isVoiceMode) {
                    closeVoicePanel()
                    onDismissVoice()
                } else {
                    onStop()
                }
            }
        }

        topRow.addView(waveContainer)
        topRow.addView(labelCol)
        topRow.addView(stopBtn)

        // Editable transcript box (shown in Siri-style listening mode)
        val input = EditText(service).apply {
            hint = "Say a command or type…"
            setTextColor(primaryTextColor())
            setHintTextColor(mutedTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_ACTION_SEND
            setHorizontallyScrolling(false)
            maxLines = 4
            minHeight = dp(48)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(subtleFillColor())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            visibility = View.GONE

            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (!isProgrammaticTextUpdate && isVoiceMode) {
                        onUserTypingStarted()
                        stepText?.text = "Ready to send"
                        stopWaveformAnimation()
                    }
                }
                override fun afterTextChanged(s: Editable?) {}
            })

            setOnEditorActionListener { view, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    val cmd = view.text?.toString()?.trim().orEmpty()
                    if (cmd.isNotEmpty()) {
                        hideKeyboard(view)
                        closeVoicePanel()
                        onSubmitCommand(cmd)
                    } else {
                        hideKeyboard(view)
                    }
                    true
                } else false
            }
        }

        // Send / Cancel row for Siri-style voice capture
        val vRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            visibility = View.GONE
        }
        val cancelBtn = Button(service).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(primaryTextColor())
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(subtleFillColor())
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                hideKeyboard(input)
                closeVoicePanel()
                onDismissVoice()
            }
        }
        val sendBtn = Button(service).apply {
            text = "Send"
            isAllCaps = false
            setTextColor(invertedTextColor())
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(primaryTextColor())
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener {
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    hideKeyboard(input)
                    closeVoicePanel()
                    onSubmitCommand(text)
                }
            }
        }
        vRow.addView(cancelBtn)
        vRow.addView(sendBtn)

        // Optional confirmation row (only when user enables Confirm Risky Actions in Settings)
        val cRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
            }
            visibility = View.GONE
        }
        val denyBtn = Button(service).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(primaryTextColor())
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(subtleFillColor())
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { onDeny() }
        }
        val approveBtn = Button(service).apply {
            text = "Continue"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#FF16A34A"))
            }
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
            setOnClickListener { onApprove() }
        }
        cRow.addView(denyBtn)
        cRow.addView(approveBtn)

        card.addView(topRow)
        card.addView(input)
        card.addView(vRow)
        card.addView(cRow)
        wrapper.addView(card)

        rootFrame = wrapper
        panelCard = card
        headerLabel = title
        stepText = status
        transcriptInput = input
        voiceActionsRow = vRow
        cancelVoiceBtn = cancelBtn
        sendVoiceBtn = sendBtn
        confirmRow = cRow
        stopButton = stopBtn

        runCatching {
            windowManager.addView(wrapper, params)
            isPanelAttached = true
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildIdlePill() {
        if (isIdleAttached) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            x = dp(10)
            y = dp(120)
        }
        idleParams = params

        val pill = TextView(service).apply {
            text = "Nirob"
            setTextColor(primaryTextColor())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            minHeight = dp(48)
            gravity = Gravity.CENTER
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(panelBgColor())
                setStroke(dp(1), panelStrokeColor())
            }
            contentDescription = "Tap to speak to Nirob"
            visibility = View.GONE
        }

        var startX = 0
        var startY = 0
        var rawStartX = 0f
        var rawStartY = 0f
        var moved = false

        pill.setOnTouchListener { _, event ->
            val lp = idleParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    rawStartX = event.rawX
                    rawStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (rawStartX - event.rawX).toInt()
                    val dy = (event.rawY - rawStartY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        lp.x = (startX + dx).coerceAtLeast(0)
                        lp.y = startY + dy
                        runCatching { windowManager.updateViewLayout(pill, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        (service as? PhoneAgentAccessibilityService)?.openSiriVoicePanel()
                    }
                    true
                }
                else -> false
            }
        }

        idlePill = pill
        runCatching {
            windowManager.addView(pill, params)
            isIdleAttached = true
        }
    }

    fun applyConfig(overlayEnabled: Boolean, showIdleBubble: Boolean, themeMode: ThemeMode) {
        this.overlayEnabled = overlayEnabled
        this.showIdleBubble = showIdleBubble
        this.themeMode = themeMode
        handler.post {
            refreshColors()
            applyVisibilityForIdle()
        }
    }

    private fun refreshColors() {
        (panelCard?.background as? GradientDrawable)?.apply {
            setColor(panelBgColor())
            setStroke(dp(1), panelStrokeColor())
        }
        headerLabel?.setTextColor(primaryTextColor())
        stepText?.setTextColor(mutedTextColor())
        transcriptInput?.setTextColor(primaryTextColor())
        transcriptInput?.setHintTextColor(mutedTextColor())
        (transcriptInput?.background as? GradientDrawable)?.setColor(subtleFillColor())
        cancelVoiceBtn?.setTextColor(primaryTextColor())
        (cancelVoiceBtn?.background as? GradientDrawable)?.setColor(subtleFillColor())
        sendVoiceBtn?.setTextColor(invertedTextColor())
        (sendVoiceBtn?.background as? GradientDrawable)?.setColor(primaryTextColor())
        waveformBars.forEach { (it.background as? GradientDrawable)?.setColor(voiceBlue()) }
        (idlePill?.background as? GradientDrawable)?.apply {
            setColor(panelBgColor())
            setStroke(dp(1), panelStrokeColor())
        }
        idlePill?.setTextColor(primaryTextColor())
    }

    private fun applyVisibilityForIdle() {
        idlePill?.visibility = if (overlayEnabled && showIdleBubble && !isVoiceMode) {
            View.VISIBLE
        } else View.GONE
    }

    private fun setInputTextProgrammatically(text: String) {
        val input = transcriptInput ?: return
        isProgrammaticTextUpdate = true
        input.setText(text)
        input.setSelection(text.length.coerceAtLeast(0))
        isProgrammaticTextUpdate = false
    }

    private fun hideKeyboard(view: View?) {
        val target = view ?: transcriptInput ?: rootFrame ?: return
        runCatching {
            target.clearFocus()
            inputMethodManager?.hideSoftInputFromWindow(target.windowToken, 0)
        }
    }

    fun showVoiceListeningPanel(initialTranscript: String = "") {
        if (!overlayEnabled) return
        cancelAutoHide()
        handler.post {
            isVoiceMode = true
            idlePill?.visibility = View.GONE
            setPanelFocusable(true)
            rootFrame?.visibility = View.VISIBLE
            rootFrame?.requestApplyInsets()
            rootFrame?.translationY = dp(48).toFloat()
            rootFrame?.alpha = 0f
            rootFrame?.animate()
                ?.translationY(0f)
                ?.alpha(1f)
                ?.setDuration(220L)
                ?.setInterpolator(DecelerateInterpolator())
                ?.start()

            headerLabel?.text = "Nirob"
            stepText?.text = "Listening…"
            setInputTextProgrammatically(initialTranscript)
            transcriptInput?.visibility = View.VISIBLE
            voiceActionsRow?.visibility = View.VISIBLE
            confirmRow?.visibility = View.GONE
            stopButton?.visibility = View.GONE
            waveformRow?.visibility = View.VISIBLE
            startWaveformAnimation()
        }
    }

    fun updateVoiceStatus(statusLabel: String) {
        handler.post {
            if (!isVoiceMode) return@post
            stepText?.text = statusLabel
        }
    }

    fun updateVoiceTranscript(partial: String, statusLabel: String = "Listening…") {
        handler.post {
            if (!isVoiceMode) return@post
            stepText?.text = statusLabel
            if (partial.isNotBlank()) {
                setInputTextProgrammatically(partial)
            }
        }
    }

    fun showInlineStart(command: String) {
        if (!overlayEnabled) return
        cancelAutoHide()
        handler.post {
            isVoiceMode = false
            hideKeyboard(transcriptInput)
            setPanelFocusable(false)
            idlePill?.visibility = View.GONE
            rootFrame?.visibility = View.VISIBLE
            headerLabel?.text = "Nirob"
            stepText?.text = command
            transcriptInput?.visibility = View.GONE
            voiceActionsRow?.visibility = View.GONE
            confirmRow?.visibility = View.GONE
            stopButton?.visibility = View.VISIBLE
            waveformRow?.visibility = View.VISIBLE
            startWaveformAnimation()
        }
    }

    private fun closeVoicePanel() {
        isVoiceMode = false
        stopWaveformAnimation()
        hideKeyboard(transcriptInput)
        setPanelFocusable(false)
        rootFrame?.visibility = View.GONE
        applyVisibilityForIdle()
    }

    @Suppress("DEPRECATION")
    private fun setPanelFocusable(focusable: Boolean) {
        val lp = panelParams ?: return
        val newFlags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        val newSoftInput = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED
        if (lp.flags != newFlags || lp.softInputMode != newSoftInput) {
            lp.flags = newFlags
            lp.softInputMode = newSoftInput
            rootFrame?.let { runCatching { windowManager.updateViewLayout(it, lp) } }
        }
    }

    private fun startWaveformAnimation() {
        stopWaveformAnimation()
        waveAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 620L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                val heights = listOf(
                    dp((6 + (14 * f)).toInt()),
                    dp((18 - (10 * f)).toInt()),
                    dp((8 + (18 * f)).toInt()),
                    dp((16 - (8 * f)).toInt()),
                    dp((7 + (10 * f)).toInt())
                )
                waveformBars.forEachIndexed { idx, bar ->
                    val lp = bar.layoutParams
                    lp.height = heights[idx]
                    bar.layoutParams = lp
                }
            }
            start()
        }
    }

    private fun stopWaveformAnimation() {
        waveAnimator?.cancel()
        waveAnimator = null
    }

    private fun cancelAutoHide() {
        autoHideRunnable?.let { handler.removeCallbacks(it) }
        autoHideRunnable = null
    }

    private fun scheduleAutoHide(delayMs: Long) {
        cancelAutoHide()
        val r = Runnable {
            if (!isVoiceMode) {
                stopWaveformAnimation()
                rootFrame?.animate()
                    ?.alpha(0f)
                    ?.translationY(dp(24).toFloat())
                    ?.setDuration(180L)
                    ?.withEndAction {
                        rootFrame?.visibility = View.GONE
                        rootFrame?.alpha = 1f
                        rootFrame?.translationY = 0f
                        applyVisibilityForIdle()
                    }
                    ?.start()
            }
        }
        autoHideRunnable = r
        handler.postDelayed(r, delayMs)
    }

    fun updateState(state: AgentRuntimeState) {
        if (!overlayEnabled) {
            handler.post {
                if (!isVoiceMode) rootFrame?.visibility = View.GONE
                idlePill?.visibility = View.GONE
            }
            return
        }
        handler.post {
            when (state) {
                is AgentRuntimeState.Idle -> {
                    if (!isVoiceMode) {
                        stopWaveformAnimation()
                        rootFrame?.visibility = View.GONE
                        applyVisibilityForIdle()
                    }
                }
                is AgentRuntimeState.Observing -> {
                    cancelAutoHide()
                    isVoiceMode = false
                    hideKeyboard(transcriptInput)
                    setPanelFocusable(false)
                    idlePill?.visibility = View.GONE
                    rootFrame?.visibility = View.VISIBLE
                    transcriptInput?.visibility = View.GONE
                    voiceActionsRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.VISIBLE
                    waveformRow?.visibility = View.VISIBLE
                    headerLabel?.text = "Nirob"
                    stepText?.text = "Looking at ${state.activePackage.substringAfterLast('.')}…"
                    startWaveformAnimation()
                }
                is AgentRuntimeState.Thinking -> {
                    cancelAutoHide()
                    rootFrame?.visibility = View.VISIBLE
                    transcriptInput?.visibility = View.GONE
                    voiceActionsRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.VISIBLE
                    headerLabel?.text = "Nirob"
                    stepText?.text = state.previewText
                    startWaveformAnimation()
                }
                is AgentRuntimeState.Executing -> {
                    cancelAutoHide()
                    rootFrame?.visibility = View.VISIBLE
                    transcriptInput?.visibility = View.GONE
                    voiceActionsRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.VISIBLE
                    headerLabel?.text = "Nirob"
                    stepText?.text = state.reasoning
                }
                is AgentRuntimeState.AwaitingConfirmation -> {
                    cancelAutoHide()
                    rootFrame?.visibility = View.VISIBLE
                    transcriptInput?.visibility = View.GONE
                    voiceActionsRow?.visibility = View.GONE
                    confirmRow?.visibility = View.VISIBLE
                    stopButton?.visibility = View.GONE
                    headerLabel?.text = "Confirmation"
                    stepText?.text = state.plannedAction.reasoning
                }
                is AgentRuntimeState.Paused -> {
                    cancelAutoHide()
                    stopWaveformAnimation()
                    stepText?.text = "Paused"
                }
                is AgentRuntimeState.Completed -> {
                    stopWaveformAnimation()
                    waveformRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.GONE
                    headerLabel?.text = "Done"
                    stepText?.text = state.summary
                    rootFrame?.visibility = View.VISIBLE
                    scheduleAutoHide(2_400L)
                }
                is AgentRuntimeState.Failed -> {
                    stopWaveformAnimation()
                    waveformRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.GONE
                    headerLabel?.text = "Couldn't finish"
                    stepText?.text = state.errorMessage
                    rootFrame?.visibility = View.VISIBLE
                    scheduleAutoHide(3_200L)
                }
                is AgentRuntimeState.Cancelled -> {
                    stopWaveformAnimation()
                    waveformRow?.visibility = View.GONE
                    confirmRow?.visibility = View.GONE
                    stopButton?.visibility = View.GONE
                    headerLabel?.text = "Stopped"
                    stepText?.text = "Cancelled."
                    rootFrame?.visibility = View.VISIBLE
                    scheduleAutoHide(1_400L)
                }
            }
        }
    }

    fun detach() {
        cancelAutoHide()
        stopWaveformAnimation()
        hideKeyboard(transcriptInput)
        if (isPanelAttached) {
            rootFrame?.let { runCatching { windowManager.removeView(it) } }
            isPanelAttached = false
        }
        if (isIdleAttached) {
            idlePill?.let { runCatching { windowManager.removeView(it) } }
            isIdleAttached = false
        }
        rootFrame = null
        idlePill = null
    }
}
