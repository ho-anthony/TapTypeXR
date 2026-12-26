package com.xrkeyboard.ime

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.xr.arcore.Hand
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import com.xrkeyboard.MainActivity
import com.xrkeyboard.R
import com.xrkeyboard.SettingsActivity
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.GestureUiState
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import com.xrkeyboard.ui.TapTypePreferences
import com.xrkeyboard.xr.HandTrackingRepository
import com.xrkeyboard.xr.HandTrackingStatus
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * System-wide Android InputMethodService for TapTypeXR (8-Finger Dynamic Predictive Spatial Keyboard).
 *
 * Uses a perception-only Jetpack XR [Session] via [HandTrackingRepository] (configured with
 * `HandTrackingMode.BOTH` and `DeviceTrackingMode.DISABLED` so missing `HEAD_TRACKING` never
 * rolls back hand tracking) to support hands-free physical finger-pinch typing directly into
 * [currentInputConnection] without pointing at the keyboard window.
 *
 * Renders a translucent dark-glass Spatial HUD matching the Stitch aesthetic:
 * - When live XR hands are tracked: sleek hands-free pinch legend with real-time cyan pinch glow,
 *   prominent warm amber thumb-completion pill, and quick chips for `ABC`, `⚙ Settings`, and
 *   `XR Full Space`.
 * - When `HAND_TRACKING` permission is missing: clear banner + 1-tap "Grant Permission" CTA
 *   launching [SettingsActivity].
 * - When the XR compositor pauses background OpenXR tracking or on non-XR devices: honest status
 *   with 1-tap "Open Full Space XR" CTA ([MainActivity]) alongside instant fallback typing.
 */
class PredictiveFingerInputMethodService : InputMethodService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handTrackingRepository = HandTrackingRepository(clockMs = { SystemClock.uptimeMillis() })
    private val predictionGeneration = AtomicLong(0L)

    @Volatile
    private var predictionEngine: PredictionEngine = TrieBigramEngine.defaultFallback()
    private lateinit var actionHandler: ImeKeyActionHandler

    @Volatile
    private var gestureStateMachine: PinchGestureStateMachine = PinchGestureStateMachine()
    private var syncedSensitivityLevel: Int = TapTypePreferences.DEFAULT_PINCH_SENSITIVITY

    private var xrTrackingJob: Job? = null
    private var xrWatchdogJob: Job? = null
    private var xrHandLostJob: Job? = null
    private var xrLifecycleOwner: ImeSessionLifecycleOwner? = null
    private var activeXrSession: Session? = null

    private var trackingMode: ImeTrackingMode = ImeTrackingMode.CONNECTING
    private var trackingStatusMessage: String = DEFAULT_CONNECTING_STATUS
    private var isImeWindowVisible: Boolean = false
    private var leftHandTracked: Boolean = false
    private var rightHandTracked: Boolean = false
    private var hasReceivedLiveHandInSession: Boolean = false
    private var lastLiveHandTimestampMs: Long = 0L
    private var qwertyVisible: Boolean = false

    // Last rendered UI snapshot — eliminates redundant view mutations & allocations at 60–90Hz
    private var lastRenderedPrediction: PredictionState? = null
    private var lastRenderedGesture: GestureUiState? = null
    private var lastRenderedPrefix: String? = null
    private var lastRenderedTrackingMode: ImeTrackingMode? = null
    private var lastRenderedStatusMessage: String? = null
    private var lastRenderedHandPair: Int = -1

    // View references
    private var statusDotView: View? = null
    private var statusTextView: TextView? = null
    private var actionCtaButton: TextView? = null
    private var topWordPillView: TextView? = null
    private var backspaceControlButton: TextView? = null
    private var spaceControlButton: TextView? = null
    private var abcToggleButton: TextView? = null
    private var fingerKeysRow: LinearLayout? = null
    private var qwertyPanel: LinearLayout? = null
    private val fingerKeyHolders = LinkedHashMap<FingerSlot, FingerKeyViewHolder>()

    // Pre-allocated reusable drawables (zero per-frame allocations)
    private var dotLiveBg: GradientDrawable? = null
    private var dotWaitingBg: GradientDrawable? = null
    private var dotAlertBg: GradientDrawable? = null
    private var ctaPermissionBg: GradientDrawable? = null
    private var ctaFullSpaceBg: GradientDrawable? = null
    private var ctaSubtleBg: GradientDrawable? = null
    private var pillDisabledBg: GradientDrawable? = null
    private var pillActiveBg: GradientDrawable? = null
    private var pillThumbHighlightBg: GradientDrawable? = null
    private var abcNormalBg: GradientDrawable? = null
    private var abcActiveBg: GradientDrawable? = null

    override fun onCreate() {
        super.onCreate()
        val initialSensitivity = TapTypePreferences.getPinchSensitivity(this)
        val initialDominantHand = TapTypePreferences.getDominantHand(this)
        syncedSensitivityLevel = initialSensitivity
        gestureStateMachine = createGestureStateMachine(initialSensitivity)
        actionHandler = ImeKeyActionHandler(
            engine = predictionEngine,
            dominantHand = initialDominantHand,
        )
        loadPredictionEngineAsync()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        applyTransparentImeWindow()
        fingerKeyHolders.clear()
        invalidateRenderCache()
        val root = buildKeyboardView()
        applyTrackingBannerIfChanged()
        setQwertyVisible(false)
        renderUiStateIfChanged(
            prediction = actionHandler.predictionState,
            gesture = gestureStateMachine.uiState,
            activePrefix = actionHandler.activePrefix,
        )
        return root
    }

    override fun onWindowShown() {
        super.onWindowShown()
        isImeWindowVisible = true
        applyTransparentImeWindow()
        if (xrTrackingJob?.isActive == true && activeXrSession != null) {
            xrLifecycleOwner?.moveToResumed()
        }
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        isImeWindowVisible = false
        xrLifecycleOwner?.moveToPaused()
    }

    override fun onStartInputView(editorInfo: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(editorInfo, restarting)
        isImeWindowVisible = true
        applyTransparentImeWindow()
        syncPreferences()

        if (!restarting) {
            gestureStateMachine.reset()
            setQwertyVisible(false)
            val request = actionHandler.resetWithoutPredicting(currentInputConnection)
            runPredictionAsync(request)
            startXrHandTracking()
        } else {
            // Preserve the running XR perception session across restarts without tearing it down.
            val request = actionHandler.syncContextWithoutPredicting(currentInputConnection)
            runPredictionAsync(request)
            if (xrTrackingJob?.isActive == true && hasHandTrackingPermission()) {
                if (activeXrSession != null) {
                    xrLifecycleOwner?.moveToResumed()
                }
            } else {
                startXrHandTracking()
            }
        }

        renderUiStateIfChanged(
            prediction = actionHandler.predictionState,
            gesture = gestureStateMachine.uiState,
            activePrefix = actionHandler.activePrefix,
        )
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        isImeWindowVisible = false
        stopXrHandTracking()
        gestureStateMachine.reset()
        val request = actionHandler.resetWithoutPredicting(null)
        runPredictionAsync(request)
    }

    override fun onDestroy() {
        isImeWindowVisible = false
        stopXrHandTracking()
        (predictionEngine as? AutoCloseable)?.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun applyTransparentImeWindow() {
        runCatching {
            window?.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
    }

    private fun syncPreferences() {
        val sensitivity = TapTypePreferences.getPinchSensitivity(this)
        if (sensitivity != syncedSensitivityLevel) {
            syncedSensitivityLevel = sensitivity
            gestureStateMachine = createGestureStateMachine(sensitivity)
        }
        val dominantHand = TapTypePreferences.getDominantHand(this)
        actionHandler.setDominantHand(dominantHand)
    }

    private fun createGestureStateMachine(sensitivityLevel: Int): PinchGestureStateMachine {
        val (pinchStart, pinchRelease) = TapTypePreferences.pinchThresholdsForLevel(sensitivityLevel)
        val (thumbStart, thumbRelease) = TapTypePreferences.thumbTapThresholdsForLevel(sensitivityLevel)
        return PinchGestureStateMachine(
            pinchStartDistanceM = pinchStart,
            pinchReleaseDistanceM = pinchRelease,
            thumbTapStartDistanceM = thumbStart,
            thumbTapReleaseDistanceM = thumbRelease,
        )
    }

    private fun hasHandTrackingPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            HandTrackingRepository.PERMISSION_HAND_TRACKING,
        ) == PackageManager.PERMISSION_GRANTED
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
            val request = actionHandler.setEngineWithoutPredicting(loaded)
            runPredictionAsync(request)
        }
    }

    private fun dispatchAction(action: KeyAction) {
        val request = actionHandler.commitActionWithoutPredicting(action, currentInputConnection) ?: return
        renderUiStateIfChanged(
            prediction = actionHandler.predictionState,
            gesture = gestureStateMachine.uiState,
            activePrefix = actionHandler.activePrefix,
        )
        runPredictionAsync(request)
    }

    private fun runPredictionAsync(request: PredictionRequest) {
        val gen = predictionGeneration.incrementAndGet()
        serviceScope.launch {
            val rawPrediction = withContext(Dispatchers.Default) {
                actionHandler.executePredictionRequest(request)
            }
            if (predictionGeneration.get() == gen) {
                val applied = actionHandler.applyPredictionResult(rawPrediction)
                renderUiStateIfChanged(
                    prediction = applied,
                    gesture = gestureStateMachine.uiState,
                    activePrefix = actionHandler.activePrefix,
                )
            }
        }
    }

    private fun startXrHandTracking() {
        stopXrHandTracking()
        leftHandTracked = false
        rightHandTracked = false
        hasReceivedLiveHandInSession = false
        lastLiveHandTimestampMs = 0L

        if (!hasHandTrackingPermission()) {
            updateTrackingState(
                mode = ImeTrackingMode.PERMISSION_REQUIRED,
                message = "Hand tracking permission needed — tap Grant to pinch-type hands-free",
            )
            return
        }

        updateTrackingState(
            mode = ImeTrackingMode.CONNECTING,
            message = DEFAULT_CONNECTING_STATUS,
        )

        // Create lifecycle owner in CREATED state first; transition to STARTED/RESUMED only
        // after Session.create succeeds and the IME window is ready to stream.
        val lifecycleOwner = try {
            ImeSessionLifecycleOwner().also {
                it.moveToCreated()
                xrLifecycleOwner = it
            }
        } catch (t: Throwable) {
            updateTrackingState(
                mode = ImeTrackingMode.UNAVAILABLE,
                message = "XR lifecycle unavailable (${t.readableReason()}) — tap letters below",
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
                    updateTrackingState(
                        mode = ImeTrackingMode.UNAVAILABLE,
                        message = "XR session unavailable ($reason) — tap letters or open Full Space XR",
                    )
                    cleanupLifecycleOwner(lifecycleOwner)
                    return@launch
                }

                val session = createResult.session
                activeXrSession = session

                // Reuse HandTrackingRepository with enableActivitySpaceTransforms = false so
                // it configures HandTrackingMode.BOTH + DeviceTrackingMode.DISABLED (never
                // triggering a HEAD_TRACKING SecurityException rollback in the IME).
                val connection = handTrackingRepository.startTracking(
                    session = session,
                    context = this@PredictiveFingerInputMethodService,
                    enableActivitySpaceTransforms = false,
                    onStreamError = { errorReason ->
                        serviceScope.launch {
                            leftHandTracked = false
                            rightHandTracked = false
                            updateTrackingState(
                                mode = ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
                                message = "XR hand stream interrupted ($errorReason) — open Full Space XR or tap below",
                            )
                        }
                    },
                )

                val status = connection.status
                if (status !is HandTrackingStatus.Active) {
                    val reason = (status as? HandTrackingStatus.Unavailable)?.reason
                        ?: "Hand tracking configuration failed"
                    val mode = if (reason.contains("permission", ignoreCase = true)) {
                        ImeTrackingMode.PERMISSION_REQUIRED
                    } else {
                        ImeTrackingMode.OS_PAUSED_OR_RESTRICTED
                    }
                    updateTrackingState(
                        mode = mode,
                        message = "$reason — open Full Space XR or tap letters below",
                    )
                    cleanupLifecycleOwner(lifecycleOwner)
                    return@launch
                }

                // Only transition CREATED -> STARTED -> RESUMED if this lifecycle owner is still
                // active and the IME window wasn't hidden while Session.create() was suspending.
                if (xrLifecycleOwner !== lifecycleOwner) {
                    cleanupLifecycleOwner(lifecycleOwner)
                    return@launch
                }
                if (isImeWindowVisible) {
                    lifecycleOwner.moveToResumed()
                }

                updateTrackingState(
                    mode = ImeTrackingMode.SESSION_WAITING_FOR_HANDS,
                    message = "Session Active — Raise hands in view to pinch-type",
                )

                startOsPauseWatchdog(session)

                connection.frames.collect { frame ->
                    val hasLeft = frame.left != null
                    val hasRight = frame.right != null
                    val handsNowVisible = hasLeft || hasRight
                    val now = SystemClock.uptimeMillis()

                    leftHandTracked = hasLeft
                    rightHandTracked = hasRight

                    if (handsNowVisible) {
                        xrHandLostJob?.cancel()
                        xrHandLostJob = null
                        hasReceivedLiveHandInSession = true
                        lastLiveHandTimestampMs = now
                        val handTag = when {
                            hasLeft && hasRight -> "L + R"
                            hasLeft -> "Left"
                            else -> "Right"
                        }
                        updateTrackingState(
                            mode = ImeTrackingMode.LIVE_HANDS_TRACKED,
                            message = "Live Pinch Active ($handTag) — Just pinch your fingers",
                        )
                    } else if (trackingMode == ImeTrackingMode.LIVE_HANDS_TRACKED) {
                        scheduleHandLostTransition(session)
                    }

                    val currentLetters = actionHandler.predictionState.fingerLetters
                    val action = gestureStateMachine.processFrame(frame, currentLetters)
                    if (action != null) {
                        dispatchAction(action)
                    } else {
                        renderUiStateIfChanged(
                            prediction = actionHandler.predictionState,
                            gesture = gestureStateMachine.uiState,
                            activePrefix = actionHandler.activePrefix,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateTrackingState(
                    mode = ImeTrackingMode.UNAVAILABLE,
                    message = "XR hand tracking unavailable (${t.readableReason()}) — tap letters or open Full Space XR",
                )
                cleanupLifecycleOwner(lifecycleOwner)
            }
        }
    }

    private fun scheduleHandLostTransition(session: Session) {
        if (xrHandLostJob?.isActive == true) return
        xrHandLostJob = serviceScope.launch {
            delay(HAND_LOST_GRACE_MS)
            if (activeXrSession !== session || leftHandTracked || rightHandTracked) return@launch
            if (isSessionPausedByCompositor(session)) {
                updateTrackingState(
                    mode = ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
                    message = "XR compositor paused background hand tracking — tap Open Full Space XR or tap below",
                )
            } else {
                updateTrackingState(
                    mode = ImeTrackingMode.SESSION_WAITING_FOR_HANDS,
                    message = "Session Active — Raise hands in view to pinch-type",
                )
            }
        }
    }

    private fun startOsPauseWatchdog(session: Session) {
        xrWatchdogJob?.cancel()
        xrWatchdogJob = serviceScope.launch {
            delay(OS_PAUSE_DETECT_DELAY_MS)
            if (activeXrSession !== session || hasReceivedLiveHandInSession) return@launch
            if (isSessionPausedByCompositor(session)) {
                updateTrackingState(
                    mode = ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
                    message = "XR compositor paused background hand tracking — open Full Space XR for 3D floating letters, or tap below",
                )
            }
        }
    }

    private fun isSessionPausedByCompositor(session: Session): Boolean {
        val leftState = runCatching { Hand.left(session)?.state?.value?.trackingState }.getOrNull()
        val rightState = runCatching { Hand.right(session)?.state?.value?.trackingState }.getOrNull()
        val states = listOfNotNull(leftState, rightState)
        if (states.isEmpty()) return false
        return states.all { it == TrackingState.PAUSED || it == TrackingState.STOPPED }
    }

    private fun stopXrHandTracking() {
        xrWatchdogJob?.cancel()
        xrWatchdogJob = null
        xrHandLostJob?.cancel()
        xrHandLostJob = null
        xrTrackingJob?.cancel()
        xrTrackingJob = null
        activeXrSession = null
        leftHandTracked = false
        rightHandTracked = false
        hasReceivedLiveHandInSession = false
        val owner = xrLifecycleOwner
        xrLifecycleOwner = null
        if (owner != null) {
            runCatching { owner.moveToDestroyed() }
        }
    }

    private fun cleanupLifecycleOwner(owner: ImeSessionLifecycleOwner) {
        if (xrLifecycleOwner === owner) {
            xrLifecycleOwner = null
        }
        activeXrSession = null
        runCatching { owner.moveToDestroyed() }
    }

    private fun openSettingsActivity() {
        runCatching {
            val intent = Intent(this, SettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    private fun openFullSpaceXrActivity() {
        runCatching {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    private fun isLiveHandTracking(): Boolean = trackingMode == ImeTrackingMode.LIVE_HANDS_TRACKED

    private fun updateTrackingState(mode: ImeTrackingMode, message: String) {
        val handPair = (if (leftHandTracked) 1 else 0) or (if (rightHandTracked) 2 else 0)
        if (mode == trackingMode && message == trackingStatusMessage && handPair == lastRenderedHandPair) {
            return
        }
        trackingMode = mode
        trackingStatusMessage = message
        lastRenderedHandPair = handPair
        applyTrackingBannerIfChanged()
        renderUiStateIfChanged(
            prediction = actionHandler.predictionState,
            gesture = gestureStateMachine.uiState,
            activePrefix = actionHandler.activePrefix,
        )
    }

    private fun invalidateRenderCache() {
        lastRenderedPrediction = null
        lastRenderedGesture = null
        lastRenderedPrefix = null
        lastRenderedTrackingMode = null
        lastRenderedStatusMessage = null
        lastRenderedHandPair = -1
    }

    private fun applyTrackingBannerIfChanged() {
        if (trackingMode == lastRenderedTrackingMode && trackingStatusMessage == lastRenderedStatusMessage) {
            return
        }
        lastRenderedStatusMessage = trackingStatusMessage

        statusDotView?.background = when (trackingMode) {
            ImeTrackingMode.LIVE_HANDS_TRACKED -> dotLiveBg
            ImeTrackingMode.SESSION_WAITING_FOR_HANDS,
            ImeTrackingMode.CONNECTING -> dotWaitingBg
            ImeTrackingMode.PERMISSION_REQUIRED,
            ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
            ImeTrackingMode.UNAVAILABLE -> dotAlertBg
        }

        statusTextView?.let { label ->
            label.text = trackingStatusMessage
            label.setTextColor(
                when (trackingMode) {
                    ImeTrackingMode.LIVE_HANDS_TRACKED -> COLOR_ACCENT_GLOW
                    ImeTrackingMode.SESSION_WAITING_FOR_HANDS,
                    ImeTrackingMode.CONNECTING -> COLOR_TEXT_PRIMARY
                    ImeTrackingMode.PERMISSION_REQUIRED,
                    ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
                    ImeTrackingMode.UNAVAILABLE -> COLOR_FALLBACK_TEXT
                },
            )
        }

        actionCtaButton?.let { cta ->
            when (trackingMode) {
                ImeTrackingMode.PERMISSION_REQUIRED -> {
                    cta.text = "Grant Permission"
                    cta.background = ctaPermissionBg
                    cta.setTextColor(COLOR_DARK_TEXT)
                    cta.setOnClickListener { openSettingsActivity() }
                }

                ImeTrackingMode.OS_PAUSED_OR_RESTRICTED,
                ImeTrackingMode.UNAVAILABLE -> {
                    cta.text = "Open Full Space XR"
                    cta.background = ctaFullSpaceBg
                    cta.setTextColor(COLOR_ACCENT_GLOW)
                    cta.setOnClickListener { openFullSpaceXrActivity() }
                }

                ImeTrackingMode.LIVE_HANDS_TRACKED,
                ImeTrackingMode.SESSION_WAITING_FOR_HANDS,
                ImeTrackingMode.CONNECTING -> {
                    cta.text = "XR Full Space"
                    cta.background = ctaSubtleBg
                    cta.setTextColor(COLOR_ACCENT_GLOW)
                    cta.setOnClickListener { openFullSpaceXrActivity() }
                }
            }
        }

        val live = isLiveHandTracking()
        backspaceControlButton?.text = if (live) "⌫  ⌄LI" else "⌫"
        spaceControlButton?.text = if (live) "SPACE  ⌄RI" else "SPACE"
    }

    private fun setQwertyVisible(visible: Boolean) {
        qwertyVisible = visible
        fingerKeysRow?.visibility = if (visible) View.GONE else View.VISIBLE
        qwertyPanel?.visibility = if (visible) View.VISIBLE else View.GONE
        abcToggleButton?.let { button ->
            button.text = if (visible) "8F" else "ABC"
            button.background = if (visible) abcActiveBg else abcNormalBg
            button.setTextColor(if (visible) COLOR_DARK_TEXT else COLOR_TEXT_PRIMARY)
        }
    }

    private fun renderUiStateIfChanged(
        prediction: PredictionState,
        gesture: GestureUiState,
        activePrefix: String,
    ) {
        val currentMode = trackingMode
        if (
            prediction == lastRenderedPrediction &&
            gesture == lastRenderedGesture &&
            activePrefix == lastRenderedPrefix &&
            currentMode == lastRenderedTrackingMode
        ) {
            return
        }
        lastRenderedPrediction = prediction
        lastRenderedGesture = gesture
        lastRenderedPrefix = activePrefix
        lastRenderedTrackingMode = currentMode

        val live = currentMode == ImeTrackingMode.LIVE_HANDS_TRACKED
        val topWord = prediction.topWord
        topWordPillView?.let { pill ->
            val hasWord = !topWord.isNullOrEmpty()
            val prefixTag = activePrefix.takeIf { it.isNotEmpty() }?.let { "[$it]  " } ?: ""
            val thumbHint = if (hasWord && live) "  •  Tap Thumbs" else ""
            pill.text = if (hasWord) "$prefixTag$topWord$thumbHint" else "${prefixTag}No suggestion"
            pill.isEnabled = hasWord
            val isThumbHighlight = gesture.thumbsTouching && hasWord
            pill.background = when {
                isThumbHighlight -> pillThumbHighlightBg
                hasWord -> pillActiveBg
                else -> pillDisabledBg
            }
            pill.setTextColor(if (hasWord) COLOR_AMBER_TEXT else COLOR_TEXT_MUTED)
        }

        for ((slot, holder) in fingerKeyHolders) {
            val ch = prediction.fingerLetters[slot]
            val isPinched = gesture.activePinch == slot
            if (holder.boundChar == ch && holder.lastPinched == isPinched && holder.lastLiveMode == live) {
                continue
            }
            holder.boundChar = ch
            holder.lastPinched = isPinched
            holder.lastLiveMode = live

            holder.letterView.text = ch?.uppercaseChar()?.toString() ?: "·"
            val isIndex = slot.finger == Finger.INDEX
            holder.container.background = when {
                isPinched -> holder.pinchedBg
                live -> holder.liveIdleBg
                else -> holder.fallbackIdleBg
            }
            val scale = if (isPinched) 1.07f else 1.0f
            holder.container.scaleX = scale
            holder.container.scaleY = scale

            holder.letterView.setTextColor(if (isPinched) COLOR_DARK_TEXT else COLOR_TEXT_PRIMARY)
            holder.labelView.setTextColor(
                when {
                    isPinched -> COLOR_DARK_TEXT
                    isIndex -> COLOR_ACCENT_GLOW
                    else -> COLOR_TEXT_MUTED
                },
            )
            holder.subCueView?.setTextColor(
                if (isPinched) COLOR_DARK_TEXT else COLOR_ACCENT_GLOW,
            )
        }
    }

    private fun buildKeyboardView(): View {
        // Pre-allocate all reusable drawables once per view creation
        dotLiveBg = roundedDrawable(fillColor = COLOR_ACCENT_CYAN, cornerRadiusPx = dp(6).toFloat())
        dotWaitingBg = roundedDrawable(fillColor = COLOR_ACCENT_GLOW, cornerRadiusPx = dp(6).toFloat())
        dotAlertBg = roundedDrawable(fillColor = COLOR_AMBER_PILL, cornerRadiusPx = dp(6).toFloat())

        ctaPermissionBg = roundedDrawable(
            fillColor = COLOR_ACCENT_CYAN,
            strokeColor = COLOR_ACCENT_GLOW,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(12).toFloat(),
        )
        ctaFullSpaceBg = roundedDrawable(
            fillColor = COLOR_HUD_CHIP_EMPHASIS_BG,
            strokeColor = COLOR_ACCENT_GLOW,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(12).toFloat(),
        )
        ctaSubtleBg = roundedDrawable(
            fillColor = COLOR_CONTROL_GLASS_BG,
            strokeColor = COLOR_GLASS_BORDER,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(12).toFloat(),
        )

        pillDisabledBg = roundedDrawable(
            fillColor = COLOR_PILL_DISABLED_BG,
            strokeColor = COLOR_KEY_STROKE,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(22).toFloat(),
        )
        pillActiveBg = roundedDrawable(
            fillColor = COLOR_AMBER_PILL,
            strokeColor = COLOR_AMBER_LIGHT,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(22).toFloat(),
        )
        pillThumbHighlightBg = roundedDrawable(
            fillColor = COLOR_AMBER_LIGHT,
            strokeColor = COLOR_ACCENT_CYAN,
            strokeWidthPx = dp(2),
            cornerRadiusPx = dp(22).toFloat(),
        )

        abcNormalBg = roundedDrawable(
            fillColor = COLOR_CONTROL_GLASS_BG,
            strokeColor = COLOR_GLASS_BORDER,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(12).toFloat(),
        )
        abcActiveBg = roundedDrawable(
            fillColor = COLOR_ACCENT_CYAN,
            strokeColor = COLOR_ACCENT_GLOW,
            strokeWidthPx = dp(1),
            cornerRadiusPx = dp(12).toFloat(),
        )

        val outerWrapper = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(10), dp(4), dp(10), dp(8))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        val glassRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(
                fillColor = COLOR_GLASS_SURFACE_BG,
                strokeColor = COLOR_GLASS_BORDER,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(24).toFloat(),
            )
            setPadding(dp(14), dp(10), dp(14), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        // 1. Spatial HUD Header: Live status indicator + actionable CTA + Settings + ABC
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedDrawable(
                fillColor = COLOR_BANNER_GLASS_BG,
                strokeColor = COLOR_KEY_STROKE,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(14).toFloat(),
            )
            setPadding(dp(10), dp(6), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(8)
            }
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
        }
        statusDotView = dot

        val statusLabel = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        statusTextView = statusLabel

        val ctaChip = TextView(this).apply {
            text = "XR Full Space"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { openFullSpaceXrActivity() }
        }
        actionCtaButton = ctaChip

        val settingsChip = TextView(this).apply {
            text = "⚙"
            contentDescription = "TapTypeXR Settings"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
            background = roundedDrawable(
                fillColor = COLOR_CONTROL_GLASS_BG,
                strokeColor = COLOR_GLASS_BORDER,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(12).toFloat(),
            )
            setPadding(dp(10), dp(5), dp(10), dp(5))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { openSettingsActivity() }
        }

        val abcButton = TextView(this).apply {
            text = "ABC"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
            background = abcNormalBg
            setPadding(dp(10), dp(6), dp(10), dp(6))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { setQwertyVisible(!qwertyVisible) }
        }
        abcToggleButton = abcButton

        headerRow.addView(dot)
        headerRow.addView(statusLabel)
        headerRow.addView(ctaChip)
        headerRow.addView(settingsChip)
        headerRow.addView(abcButton)
        glassRoot.addView(headerRow)

        // 2. Center Amber #1 Word Completion Pill flanked by compact Backspace / Space chips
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

        val backspaceButton = createControlButton("⌫", weight = 0.95f) {
            dispatchAction(KeyAction.Backspace)
        }
        backspaceControlButton = backspaceButton

        val topWordPill = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), dp(8), dp(16), dp(8))
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 2.7f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { dispatchAction(KeyAction.CompleteWord) }
        }
        topWordPillView = topWordPill

        val spaceButton = createControlButton("SPACE", weight = 1.15f, endMarginDp = 0) {
            dispatchAction(KeyAction.Space)
        }
        spaceControlButton = spaceButton

        actionBar.addView(backspaceButton)
        actionBar.addView(topWordPill)
        actionBar.addView(spaceButton)
        glassRoot.addView(actionBar)

        // 3. Curved Stitch-style 8-finger visual arc legend (live pinch highlight + graceful tap backup)
        val keysRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, dp(2), 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        fingerKeysRow = keysRow

        LEFT_HAND_SLOTS.forEachIndexed { index, spec ->
            keysRow.addView(
                createFingerKeyView(
                    spec = spec,
                    endMarginDp = if (index < LEFT_HAND_SLOTS.lastIndex) 5 else 0,
                ),
            )
        }

        val thumbGapDivider = View(this).apply {
            background = roundedDrawable(
                fillColor = COLOR_DIVIDER,
                cornerRadiusPx = dp(2).toFloat(),
            )
            layoutParams = LinearLayout.LayoutParams(dp(2), dp(46)).apply {
                marginStart = dp(10)
                marginEnd = dp(10)
                topMargin = dp(10)
            }
        }
        keysRow.addView(thumbGapDivider)

        RIGHT_HAND_SLOTS.forEachIndexed { index, spec ->
            keysRow.addView(
                createFingerKeyView(
                    spec = spec,
                    endMarginDp = if (index < RIGHT_HAND_SLOTS.lastIndex) 5 else 0,
                ),
            )
        }
        glassRoot.addView(keysRow)

        // 4. Compact 2D QWERTY fallback panel (toggled by "ABC", auto-closes after tap)
        val qwerty = buildQwertyPanel()
        qwertyPanel = qwerty
        glassRoot.addView(qwerty)

        outerWrapper.addView(glassRoot)
        return outerWrapper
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
            background = roundedDrawable(
                fillColor = COLOR_CONTROL_GLASS_BG,
                strokeColor = COLOR_GLASS_BORDER,
                strokeWidthPx = dp(1),
                cornerRadiusPx = dp(14).toFloat(),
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
        spec: FingerArcSpec,
        endMarginDp: Int,
    ): LinearLayout {
        val isIndex = spec.slot.finger == Finger.INDEX
        val cornerPx = dp(18).toFloat()

        val liveIdleBg = roundedDrawable(
            fillColor = if (isIndex) COLOR_HUD_INDEX_BG else COLOR_HUD_KEY_BG,
            strokeColor = if (isIndex) COLOR_ACCENT_GLOW else COLOR_GLASS_BORDER,
            strokeWidthPx = dp(if (isIndex) 2 else 1),
            cornerRadiusPx = cornerPx,
        )
        val fallbackIdleBg = roundedDrawable(
            fillColor = if (isIndex) COLOR_INDEX_KEY_BG else COLOR_KEY_BG,
            strokeColor = if (isIndex) COLOR_ACCENT_GLOW else COLOR_KEY_STROKE,
            strokeWidthPx = dp(if (isIndex) 2 else 1),
            cornerRadiusPx = cornerPx,
        )
        val pinchedBg = roundedDrawable(
            fillColor = COLOR_ACCENT_CYAN,
            strokeColor = COLOR_ACCENT_GLOW,
            strokeWidthPx = dp(2),
            cornerRadiusPx = cornerPx,
        )

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            isClickable = true
            isFocusable = true
            background = fallbackIdleBg
            layoutParams = LinearLayout.LayoutParams(0, dp(spec.heightDp), spec.weight).apply {
                topMargin = dp(spec.topOffsetDp)
                if (endMarginDp > 0) {
                    marginEnd = dp(endMarginDp)
                }
            }
        }

        val labelView = TextView(this).apply {
            text = spec.shortLabel
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (isIndex) COLOR_ACCENT_GLOW else COLOR_TEXT_MUTED)
        }

        val letterView = TextView(this).apply {
            text = "·"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, spec.letterSp)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(COLOR_TEXT_PRIMARY)
        }

        val subCueView = spec.subCue?.let { cue ->
            TextView(this).apply {
                text = cue
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(COLOR_ACCENT_GLOW)
            }
        }

        container.addView(labelView)
        container.addView(letterView)
        if (subCueView != null) {
            container.addView(subCueView)
        }

        val holder = FingerKeyViewHolder(
            container = container,
            labelView = labelView,
            letterView = letterView,
            subCueView = subCueView,
            liveIdleBg = liveIdleBg,
            fallbackIdleBg = fallbackIdleBg,
            pinchedBg = pinchedBg,
        )
        fingerKeyHolders[spec.slot] = holder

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
                        cornerRadiusPx = dp(10).toFloat(),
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

    private fun Throwable.readableReason(): String {
        val msg = message?.trim()
        return when {
            !msg.isNullOrEmpty() -> msg.take(72)
            else -> this::class.simpleName ?: "Error"
        }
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

    private enum class ImeTrackingMode {
        CONNECTING,
        PERMISSION_REQUIRED,
        SESSION_WAITING_FOR_HANDS,
        LIVE_HANDS_TRACKED,
        OS_PAUSED_OR_RESTRICTED,
        UNAVAILABLE,
    }

    private data class FingerArcSpec(
        val slot: FingerSlot,
        val shortLabel: String,
        val heightDp: Int,
        val topOffsetDp: Int,
        val letterSp: Float,
        val weight: Float,
        val subCue: String? = null,
    )

    private class FingerKeyViewHolder(
        val container: LinearLayout,
        val labelView: TextView,
        val letterView: TextView,
        val subCueView: TextView?,
        val liveIdleBg: GradientDrawable,
        val fallbackIdleBg: GradientDrawable,
        val pinchedBg: GradientDrawable,
        var boundChar: Char? = null,
        var lastPinched: Boolean? = null,
        var lastLiveMode: Boolean? = null,
    )

    private class ImeSessionLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle
            get() = registry

        fun moveToCreated() {
            if (registry.currentState == Lifecycle.State.INITIALIZED) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            }
        }

        fun moveToResumed() {
            if (registry.currentState == Lifecycle.State.DESTROYED) return
            moveToCreated()
            if (!registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
            if (!registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun moveToPaused() {
            if (registry.currentState == Lifecycle.State.DESTROYED) return
            if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }

        fun moveToDestroyed() {
            if (registry.currentState == Lifecycle.State.DESTROYED) return
            moveToPaused()
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    private companion object {
        const val DEFAULT_CONNECTING_STATUS = "Connecting to Android XR hand tracking…"
        const val OS_PAUSE_DETECT_DELAY_MS = 4500L
        const val HAND_LOST_GRACE_MS = 1400L

        val LEFT_HAND_SLOTS = listOf(
            FingerArcSpec(
                slot = FingerSlot(HandSide.LEFT, Finger.PINKY),
                shortLabel = "LP",
                heightDp = 52,
                topOffsetDp = 16,
                letterSp = 18f,
                weight = 0.92f,
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.LEFT, Finger.RING),
                shortLabel = "LR",
                heightDp = 56,
                topOffsetDp = 10,
                letterSp = 19f,
                weight = 0.98f,
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.LEFT, Finger.MIDDLE),
                shortLabel = "LM",
                heightDp = 62,
                topOffsetDp = 4,
                letterSp = 21f,
                weight = 1.04f,
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.LEFT, Finger.INDEX),
                shortLabel = "LI",
                heightDp = 68,
                topOffsetDp = 0,
                letterSp = 22f,
                weight = 1.14f,
                subCue = "⌄ DEL",
            ),
        )

        val RIGHT_HAND_SLOTS = listOf(
            FingerArcSpec(
                slot = FingerSlot(HandSide.RIGHT, Finger.INDEX),
                shortLabel = "RI",
                heightDp = 68,
                topOffsetDp = 0,
                letterSp = 22f,
                weight = 1.14f,
                subCue = "⌄ SPC",
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.RIGHT, Finger.MIDDLE),
                shortLabel = "RM",
                heightDp = 62,
                topOffsetDp = 4,
                letterSp = 21f,
                weight = 1.04f,
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.RIGHT, Finger.RING),
                shortLabel = "RR",
                heightDp = 56,
                topOffsetDp = 10,
                letterSp = 19f,
                weight = 0.98f,
            ),
            FingerArcSpec(
                slot = FingerSlot(HandSide.RIGHT, Finger.PINKY),
                shortLabel = "RP",
                heightDp = 52,
                topOffsetDp = 16,
                letterSp = 18f,
                weight = 0.92f,
            ),
        )

        val QWERTY_ROWS = listOf(
            "qwertyuiop".toList(),
            "asdfghjkl".toList(),
            "zxcvbnm".toList(),
        )

        // Stitch Spatial Dark-Glass Palette
        val COLOR_GLASS_SURFACE_BG = Color.parseColor("#D80F131C")
        val COLOR_BANNER_GLASS_BG = Color.parseColor("#B8181C24")
        val COLOR_HUD_KEY_BG = Color.parseColor("#B8181C24")
        val COLOR_HUD_INDEX_BG = Color.parseColor("#CC262A33")
        val COLOR_HUD_CHIP_EMPHASIS_BG = Color.parseColor("#CC162B36")
        val COLOR_CONTROL_GLASS_BG = Color.parseColor("#CC202530")
        val COLOR_GLASS_BORDER = Color.parseColor("#448AEBFF")
        val COLOR_KEY_BG = Color.parseColor("#D9262A33")
        val COLOR_INDEX_KEY_BG = Color.parseColor("#E631353E")
        val COLOR_AMBER_PILL = Color.parseColor("#EBFFB147")
        val COLOR_AMBER_LIGHT = Color.parseColor("#FFD6A7")
        val COLOR_AMBER_TEXT = Color.parseColor("#4A2B00")
        val COLOR_PILL_DISABLED_BG = Color.parseColor("#B8181C24")
        val COLOR_KEY_STROKE = Color.parseColor("#4D3C494C")
        val COLOR_DIVIDER = Color.parseColor("#558AEBFF")
        val COLOR_ACCENT_CYAN = Color.parseColor("#22D3EE")
        val COLOR_ACCENT_GLOW = Color.parseColor("#8AEBFF")
        val COLOR_FALLBACK_TEXT = Color.parseColor("#FFD6A7")
        val COLOR_TEXT_PRIMARY = Color.parseColor("#DFE2EE")
        val COLOR_TEXT_MUTED = Color.parseColor("#BBC9CD")
        val COLOR_DARK_TEXT = Color.parseColor("#00363E")
    }
}
