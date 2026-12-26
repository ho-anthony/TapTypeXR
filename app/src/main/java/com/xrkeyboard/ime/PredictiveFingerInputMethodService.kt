package com.xrkeyboard.ime

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Vector3
import com.xrkeyboard.R
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.GestureUiState
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.model.Vec3
import com.xrkeyboard.domain.prediction.NeuralHybridPredictionEngine
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * System-wide Android InputMethodService for the 8-Finger Dynamic Predictive Spatial Keyboard.
 *
 * Attempts to attach to Android XR hand tracking via Jetpack XR SDK 1.0.0 when an input view
 * becomes active. If the Android XR compositor restricts raw hand-joint access in a background
 * IME (or when running on a non-XR device), it degrades gracefully with a clear status banner
 * and a full 2D tap fallback (8-finger predictive strip + compact QWERTY overlay).
 */
class PredictiveFingerInputMethodService : InputMethodService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var predictionEngine: PredictionEngine = TrieBigramEngine.defaultFallback()
    private lateinit var actionHandler: ImeKeyActionHandler
    private val gestureStateMachine = PinchGestureStateMachine()

    private var xrTrackingJob: Job? = null
    private var xrLifecycleOwner: ImeSessionLifecycleOwner? = null

    private var isLiveHandTracking: Boolean = false
    private var trackingStatusMessage: String = DEFAULT_FALLBACK_STATUS
    private var qwertyVisible: Boolean = false

    // View references updated dynamically on state changes
    private var statusDotView: View? = null
    private var statusTextView: TextView? = null
    private var topWordPillView: TextView? = null
    private var abcToggleButton: TextView? = null
    private var fingerKeysRow: LinearLayout? = null
    private var qwertyPanel: LinearLayout? = null
    private val fingerKeyHolders = LinkedHashMap<FingerSlot, FingerKeyViewHolder>()

    override fun onCreate() {
        super.onCreate()
        actionHandler = ImeKeyActionHandler(predictionEngine)
        loadPredictionEngineAsync()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        fingerKeyHolders.clear()
        val root = buildKeyboardView()
        applyTrackingBanner()
        setQwertyVisible(false)
        renderUiState(actionHandler.predictionState, gestureStateMachine.uiState)
        return root
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        actionHandler.reset()
        gestureStateMachine.reset()
        setQwertyVisible(false)
        renderUiState(actionHandler.predictionState, gestureStateMachine.uiState)
        startXrHandTracking()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopXrHandTracking()
        actionHandler.reset()
        gestureStateMachine.reset()
    }

    override fun onDestroy() {
        stopXrHandTracking()
        (predictionEngine as? AutoCloseable)?.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun loadPredictionEngineAsync() {
        serviceScope.launch {
            val loaded: PredictionEngine = withContext(Dispatchers.Default) {
                try {
                    val base = resources.openRawResource(R.raw.words_en).use { wordsStream ->
                        val bi = runCatching { resources.openRawResource(R.raw.bigrams_en) }.getOrNull()
                        val tri = runCatching { resources.openRawResource(R.raw.trigrams_en) }.getOrNull()
                        val priors = runCatching { resources.openRawResource(R.raw.first_char_priors_en) }.getOrNull()
                        val chars = runCatching { resources.openRawResource(R.raw.char_ngrams_en) }.getOrNull()
                        try {
                            TrieBigramEngine.fromStreams(
                                wordsStream = wordsStream,
                                bigramsStream = bi,
                                trigramsStream = tri,
                                firstCharPriorsStream = priors,
                                charNgramsStream = chars,
                            )
                        } finally {
                            bi?.close()
                            tri?.close()
                            priors?.close()
                            chars?.close()
                        }
                    }

                    runCatching {
                        resources.openRawResource(R.raw.xr_pythia14m_int8).use { onnxStream ->
                            resources.openRawResource(R.raw.pythia14m_vocab).use { vocabStream ->
                                resources.openRawResource(R.raw.pythia14m_head_words).use { headStream ->
                                    com.xrkeyboard.domain.prediction.PythiaKvHybridEngine.fromStreams(
                                        baseEngine = base,
                                        onnxStream = onnxStream,
                                        vocabStream = vocabStream,
                                        headWordsStream = headStream,
                                        maxCtx = 84,
                                        runWarmUp = true,
                                    )
                                }
                            }
                        }
                    }.getOrElse {
                        runCatching {
                            resources.openRawResource(R.raw.xr_gru_context_int8).use { onnxStream ->
                                resources.openRawResource(R.raw.gru_input_vocab).use { vocabStream ->
                                    resources.openRawResource(R.raw.gru_suffix_vocab).use { sufStream ->
                                        resources.openRawResource(R.raw.gru_head_words).use { headStream ->
                                            com.xrkeyboard.domain.prediction.StatefulGruHybridEngine.fromStreams(
                                                baseEngine = base,
                                                onnxModelStream = onnxStream,
                                                inputVocabStream = vocabStream,
                                                suffixVocabStream = sufStream,
                                                headWordsStream = headStream,
                                            ).also { it.warmUp() }
                                        }
                                    }
                                }
                            }
                        }.getOrElse { base }
                    }
                } catch (_: Throwable) {
                    TrieBigramEngine.defaultFallback()
                }
            }
            val old = predictionEngine
            predictionEngine = loaded
            if (old !== loaded) {
                (old as? AutoCloseable)?.close()
            }
            val updated = actionHandler.attachEngine(loaded)
            renderUiState(updated, gestureStateMachine.uiState)
        }
    }

    private fun dispatchAction(action: KeyAction) {
        val updatedPrediction = actionHandler.handleAction(action, currentInputConnection)
        renderUiState(updatedPrediction, gestureStateMachine.uiState)
    }

    private fun startXrHandTracking() {
        stopXrHandTracking()
        updateTrackingStatus(
            isLive = false,
            message = "Connecting to Android XR hand tracking…",
        )

        val lifecycleOwner = try {
            ImeSessionLifecycleOwner().also {
                it.moveToResumed()
                xrLifecycleOwner = it
            }
        } catch (t: Throwable) {
            updateTrackingStatus(
                isLive = false,
                message = "2D Tap Fallback — XR lifecycle unavailable (${t.readableReason()})",
            )
            return
        }

        xrTrackingJob = serviceScope.launch {
            try {
                val createResult = Session.create(
                    context = this@PredictiveFingerInputMethodService,
                    lifecycleOwner = lifecycleOwner,
                )
                if (createResult !is SessionCreateSuccess) {
                    val reason = createResult::class.simpleName ?: "SessionCreateFailed"
                    updateTrackingStatus(
                        isLive = false,
                        message = "2D Tap Fallback — XR session blocked or unsupported ($reason)",
                    )
                    return@launch
                }

                val session = createResult.session
                val configResult = session.configure(
                    session.config.copy(
                        handTracking = HandTrackingMode.BOTH,
                        deviceTracking = DeviceTrackingMode.SPATIAL_LAST_KNOWN,
                    ),
                )
                if (configResult !is SessionConfigureSuccess) {
                    val reason = configResult::class.simpleName ?: "ConfigureFailed"
                    updateTrackingStatus(
                        isLive = false,
                        message = "2D Tap Fallback — Hand tracking restricted by XR compositor ($reason)",
                    )
                    return@launch
                }

                val leftHand = runCatching { Hand.left(session) }.getOrNull()
                val rightHand = runCatching { Hand.right(session) }.getOrNull()
                if (leftHand == null && rightHand == null) {
                    updateTrackingStatus(
                        isLive = false,
                        message = "2D Tap Fallback — Hand-joint streams unavailable in IME",
                    )
                    return@launch
                }

                val arDevice = runCatching { ArDevice.getInstance(session) }.getOrNull()
                updateTrackingStatus(
                    isLive = true,
                    message = "Live XR Hand Tracking — Pinch fingers or touch thumbs to complete",
                )

                val leftFlow: Flow<Hand.State?> = leftHand?.state ?: flowOf(null)
                val rightFlow: Flow<Hand.State?> = rightHand?.state ?: flowOf(null)
                val deviceFlow: Flow<ArDevice.State?> = arDevice?.state ?: flowOf(null)

                combine(leftFlow, rightFlow, deviceFlow) { leftState, rightState, deviceState ->
                    buildBothHandsFrame(leftState, rightState, deviceState)
                }.collect { frame ->
                    val currentLetters = actionHandler.predictionState.fingerLetters
                    val action = gestureStateMachine.processFrame(frame, currentLetters)
                    if (action != null) {
                        dispatchAction(action)
                    } else {
                        renderUiState(actionHandler.predictionState, gestureStateMachine.uiState)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateTrackingStatus(
                    isLive = false,
                    message = "2D Tap Fallback — XR hand tracking unavailable (${t.readableReason()})",
                )
            }
        }
    }

    private fun stopXrHandTracking() {
        xrTrackingJob?.cancel()
        xrTrackingJob = null
        val owner = xrLifecycleOwner
        xrLifecycleOwner = null
        if (owner != null) {
            runCatching { owner.moveToDestroyed() }
        }
    }

    private fun buildBothHandsFrame(
        leftState: Hand.State?,
        rightState: Hand.State?,
        deviceState: ArDevice.State?,
    ): BothHandsFrame {
        val leftPose = leftState?.toHandPose(HandSide.LEFT)
        val rightPose = rightState?.toHandPose(HandSide.RIGHT)
        val devicePose = deviceState?.takeIf { it.trackingState == TrackingState.TRACKING }?.devicePose
        val headForward = devicePose?.forward?.toVec3() ?: DEFAULT_HEAD_FORWARD
        val headUp = devicePose?.up?.toVec3() ?: DEFAULT_HEAD_UP
        return BothHandsFrame(
            timestampMs = SystemClock.uptimeMillis(),
            left = leftPose,
            right = rightPose,
            headForward = headForward,
            headUp = headUp,
        )
    }

    private fun Hand.State.toHandPose(side: HandSide): HandPose? {
        if (trackingState != TrackingState.TRACKING) return null
        val joints = handJoints
        val thumbTip = joints[HandJointType.THUMB_TIP]?.translation?.toVec3() ?: return null
        val fingerTips = buildMap {
            joints[HandJointType.INDEX_TIP]?.translation?.toVec3()?.let { put(Finger.INDEX, it) }
            joints[HandJointType.MIDDLE_TIP]?.translation?.toVec3()?.let { put(Finger.MIDDLE, it) }
            joints[HandJointType.RING_TIP]?.translation?.toVec3()?.let { put(Finger.RING, it) }
            joints[HandJointType.LITTLE_TIP]?.translation?.toVec3()?.let { put(Finger.PINKY, it) }
        }
        if (fingerTips.isEmpty()) return null
        return HandPose(
            side = side,
            thumbTip = thumbTip,
            fingerTips = fingerTips,
        )
    }

    private fun Vector3.toVec3(): Vec3 = Vec3(x, y, z)

    private fun Throwable.readableReason(): String {
        val msg = message?.trim()
        return when {
            !msg.isNullOrEmpty() -> msg.take(72)
            else -> this::class.simpleName ?: "Error"
        }
    }

    private fun updateTrackingStatus(isLive: Boolean, message: String) {
        isLiveHandTracking = isLive
        trackingStatusMessage = message
        applyTrackingBanner()
    }

    private fun applyTrackingBanner() {
        val dotColor = if (isLiveHandTracking) COLOR_LIVE_GREEN else COLOR_FALLBACK_AMBER
        statusDotView?.background = roundedDrawable(
            fillColor = dotColor,
            cornerRadiusPx = dp(6).toFloat(),
        )
        statusTextView?.text = trackingStatusMessage
        statusTextView?.setTextColor(if (isLiveHandTracking) COLOR_LIVE_TEXT else COLOR_FALLBACK_TEXT)
    }

    private fun setQwertyVisible(visible: Boolean) {
        qwertyVisible = visible
        fingerKeysRow?.visibility = if (visible) View.GONE else View.VISIBLE
        qwertyPanel?.visibility = if (visible) View.VISIBLE else View.GONE
        abcToggleButton?.let { button ->
            button.text = if (visible) "8F" else "ABC"
            button.background = roundedDrawable(
                fillColor = if (visible) COLOR_ACCENT_CYAN else COLOR_CONTROL_BG,
                strokeColor = if (visible) COLOR_ACCENT_CYAN else COLOR_KEY_STROKE,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(10).toFloat(),
            )
            button.setTextColor(if (visible) COLOR_DARK_TEXT else COLOR_TEXT_PRIMARY)
        }
    }

    private fun renderUiState(prediction: PredictionState, gesture: GestureUiState) {
        val topWord = prediction.topWord
        topWordPillView?.let { pill ->
            val hasWord = !topWord.isNullOrEmpty()
            val prefixTag = actionHandler.activePrefix.takeIf { it.isNotEmpty() }?.let { "[$it]  " } ?: ""
            pill.text = if (hasWord) "$prefixTag$topWord" else "${prefixTag}No suggestion"
            pill.isEnabled = hasWord
            val isThumbHighlight = gesture.thumbsTouching && hasWord
            pill.background = roundedDrawable(
                fillColor = when {
                    isThumbHighlight -> COLOR_AMBER_LIGHT
                    hasWord -> COLOR_AMBER_PILL
                    else -> COLOR_PILL_DISABLED_BG
                },
                strokeColor = if (hasWord) COLOR_AMBER_LIGHT else COLOR_KEY_STROKE,
                strokeWidthPx = dp(if (isThumbHighlight) 2 else 1),
                cornerRadiusPx = dp(20).toFloat(),
            )
            pill.setTextColor(
                when {
                    hasWord -> COLOR_AMBER_TEXT
                    else -> COLOR_TEXT_MUTED
                },
            )
        }

        for ((slot, holder) in fingerKeyHolders) {
            val ch = prediction.fingerLetters[slot]
            holder.boundChar = ch
            holder.letterView.text = ch?.uppercaseChar()?.toString() ?: "·"
            val isPinched = gesture.activePinch == slot
            val isIndex = slot.finger == Finger.INDEX
            holder.container.background = roundedDrawable(
                fillColor = when {
                    isPinched -> COLOR_ACCENT_CYAN
                    isIndex -> COLOR_INDEX_KEY_BG
                    else -> COLOR_KEY_BG
                },
                strokeColor = when {
                    isPinched -> COLOR_ACCENT_GLOW
                    isIndex -> COLOR_ACCENT_GLOW
                    else -> COLOR_KEY_STROKE
                },
                strokeWidthPx = dp(if (isPinched || isIndex) 2 else 1),
                cornerRadiusPx = dp(16).toFloat(),
            )
            holder.letterView.setTextColor(if (isPinched) COLOR_DARK_TEXT else COLOR_TEXT_PRIMARY)
            holder.labelView.setTextColor(
                when {
                    isPinched -> COLOR_DARK_TEXT
                    isIndex -> COLOR_ACCENT_GLOW
                    else -> COLOR_TEXT_MUTED
                },
            )
        }
    }

    private fun buildKeyboardView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(COLOR_SURFACE_BG)
            setPadding(dp(12), dp(8), dp(12), dp(10))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        // 1. Hand-tracking status banner
        val statusBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(
                fillColor = COLOR_BANNER_BG,
                strokeColor = COLOR_KEY_STROKE,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(8).toFloat(),
            )
            setPadding(dp(10), dp(5), dp(10), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(8)
            }
        }
        statusDotView = dot

        val statusLabel = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusTextView = statusLabel

        statusBanner.addView(dot)
        statusBanner.addView(statusLabel)
        root.addView(statusBanner)

        // 2. Top action bar: #1 word-completion pill + Space + Backspace + ABC toggle
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val topWordPill = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 2.4f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { dispatchAction(KeyAction.CompleteWord) }
        }
        topWordPillView = topWordPill

        val spaceButton = createControlButton("SPACE", weight = 1.1f) {
            dispatchAction(KeyAction.Space)
        }
        val backspaceButton = createControlButton("⌫", weight = 0.85f) {
            dispatchAction(KeyAction.Backspace)
        }
        val abcButton = createControlButton("ABC", weight = 0.85f, endMarginDp = 0) {
            setQwertyVisible(!qwertyVisible)
        }
        abcToggleButton = abcButton

        actionBar.addView(topWordPill)
        actionBar.addView(spaceButton)
        actionBar.addView(backspaceButton)
        actionBar.addView(abcButton)
        root.addView(actionBar)

        // 3. 8-finger dynamic predicted letter keys (Left Pinky..Index | Right Index..Pinky)
        val keysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        fingerKeysRow = keysRow

        LEFT_HAND_SLOTS.forEachIndexed { index, (slot, shortLabel) ->
            keysRow.addView(
                createFingerKeyView(
                    slot = slot,
                    shortLabel = shortLabel,
                    endMarginDp = if (index < LEFT_HAND_SLOTS.lastIndex) 4 else 0,
                ),
            )
        }

        val divider = View(this).apply {
            setBackgroundColor(COLOR_DIVIDER)
            layoutParams = LinearLayout.LayoutParams(dp(2), dp(52)).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        keysRow.addView(divider)

        RIGHT_HAND_SLOTS.forEachIndexed { index, (slot, shortLabel) ->
            keysRow.addView(
                createFingerKeyView(
                    slot = slot,
                    shortLabel = shortLabel,
                    endMarginDp = if (index < RIGHT_HAND_SLOTS.lastIndex) 4 else 0,
                ),
            )
        }
        root.addView(keysRow)

        // 4. Compact 2D QWERTY fallback panel (toggled by "ABC", auto-closes after tap)
        val qwerty = buildQwertyPanel()
        qwertyPanel = qwerty
        root.addView(qwerty)

        return root
    }

    private fun createControlButton(
        label: String,
        weight: Float,
        endMarginDp: Int = 6,
        onClick: () -> Unit,
    ): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
            background = roundedDrawable(
                fillColor = COLOR_CONTROL_BG,
                strokeColor = COLOR_KEY_STROKE,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(10).toFloat(),
            )
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(42), weight).apply {
                if (endMarginDp > 0) {
                    marginEnd = dp(endMarginDp)
                }
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createFingerKeyView(
        slot: FingerSlot,
        shortLabel: String,
        endMarginDp: Int,
    ): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                if (endMarginDp > 0) {
                    marginEnd = dp(endMarginDp)
                }
            }
        }

        val labelView = TextView(this).apply {
            text = shortLabel
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_MUTED)
        }

        val letterView = TextView(this).apply {
            text = "·"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
        }

        container.addView(labelView)
        container.addView(letterView)

        val holder = FingerKeyViewHolder(
            container = container,
            labelView = labelView,
            letterView = letterView,
        )
        fingerKeyHolders[slot] = holder

        container.setOnClickListener {
            val ch = holder.boundChar ?: return@setOnClickListener
            dispatchAction(KeyAction.CharInput(ch))
        }

        return container
    }

    private fun buildQwertyPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        QWERTY_ROWS.forEachIndexed { rowIndex, letters ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (rowIndex < QWERTY_ROWS.lastIndex) {
                        bottomMargin = dp(4)
                    }
                    if (rowIndex == 1) {
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    } else if (rowIndex == 2) {
                        marginStart = dp(28)
                        marginEnd = dp(28)
                    }
                }
            }

            letters.forEachIndexed { charIndex, ch ->
                val key = TextView(this).apply {
                    text = ch.uppercaseChar().toString()
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(COLOR_TEXT_PRIMARY)
                    background = roundedDrawable(
                        fillColor = COLOR_KEY_BG,
                        strokeColor = COLOR_KEY_STROKE,
                        strokeWidthPx = dp(1),
                        cornerRadiusPx = dp(8).toFloat(),
                    )
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                        if (charIndex < letters.lastIndex) {
                            marginEnd = dp(3)
                        }
                    }
                    setOnClickListener {
                        dispatchAction(KeyAction.CharInput(ch))
                        setQwertyVisible(false)
                    }
                }
                row.addView(key)
            }
            panel.addView(row)
        }

        return panel
    }

    private fun roundedDrawable(
        fillColor: Int,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0,
        cornerRadiusPx: Float = 0f,
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            cornerRadius = cornerRadiusPx
            if (strokeColor != null && strokeWidthPx > 0) {
                setStroke(strokeWidthPx, strokeColor)
            }
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()
    }

    private class FingerKeyViewHolder(
        val container: LinearLayout,
        val labelView: TextView,
        val letterView: TextView,
        var boundChar: Char? = null,
    )

    private class ImeSessionLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle
            get() = registry

        fun moveToResumed() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun moveToDestroyed() {
            if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    private companion object {
        const val DEFAULT_FALLBACK_STATUS =
            "2D Tap Fallback — Waiting for Android XR hand tracking"

        val DEFAULT_HEAD_FORWARD = Vec3(0f, 0f, -1f)
        val DEFAULT_HEAD_UP = Vec3(0f, 1f, 0f)

        val LEFT_HAND_SLOTS = listOf(
            FingerSlot(HandSide.LEFT, Finger.PINKY) to "LP",
            FingerSlot(HandSide.LEFT, Finger.RING) to "LR",
            FingerSlot(HandSide.LEFT, Finger.MIDDLE) to "LM",
            FingerSlot(HandSide.LEFT, Finger.INDEX) to "LI",
        )

        val RIGHT_HAND_SLOTS = listOf(
            FingerSlot(HandSide.RIGHT, Finger.INDEX) to "RI",
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to "RM",
            FingerSlot(HandSide.RIGHT, Finger.RING) to "RR",
            FingerSlot(HandSide.RIGHT, Finger.PINKY) to "RP",
        )

        val QWERTY_ROWS = listOf(
            "qwertyuiop".toList(),
            "asdfghjkl".toList(),
            "zxcvbnm".toList(),
        )

        val COLOR_SURFACE_BG = Color.parseColor("#0F131C")
        val COLOR_BANNER_BG = Color.parseColor("#181C24")
        val COLOR_KEY_BG = Color.parseColor("#262A33")
        val COLOR_INDEX_KEY_BG = Color.parseColor("#31353E")
        val COLOR_CONTROL_BG = Color.parseColor("#262A33")
        val COLOR_AMBER_PILL = Color.parseColor("#FFB147")
        val COLOR_AMBER_LIGHT = Color.parseColor("#FFD6A7")
        val COLOR_AMBER_TEXT = Color.parseColor("#704500")
        val COLOR_PILL_DISABLED_BG = Color.parseColor("#181C24")
        val COLOR_KEY_STROKE = Color.parseColor("#3C494C")
        val COLOR_DIVIDER = Color.parseColor("#3C494C")
        val COLOR_ACCENT_CYAN = Color.parseColor("#22D3EE")
        val COLOR_ACCENT_GLOW = Color.parseColor("#8AEBFF")
        val COLOR_LIVE_GREEN = Color.parseColor("#22D3EE")
        val COLOR_LIVE_TEXT = Color.parseColor("#8AEBFF")
        val COLOR_FALLBACK_AMBER = Color.parseColor("#FFB147")
        val COLOR_FALLBACK_TEXT = Color.parseColor("#FFD6A7")
        val COLOR_TEXT_PRIMARY = Color.parseColor("#DFE2EE")
        val COLOR_TEXT_MUTED = Color.parseColor("#BBC9CD")
        val COLOR_DARK_TEXT = Color.parseColor("#005763")
    }
}
