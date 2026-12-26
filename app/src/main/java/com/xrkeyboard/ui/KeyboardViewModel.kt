package com.xrkeyboard.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.xr.runtime.Session
import com.xrkeyboard.R
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.GestureUiState
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.prediction.NeuralHybridPredictionEngine
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import com.xrkeyboard.xr.HandTrackingRepository
import com.xrkeyboard.xr.HandTrackingStatus
import com.xrkeyboard.xr.MockHandInputController
import com.xrkeyboard.xr.SpatialOverlayFrame
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Immutable UI state rendered by [SpatialKeyboardScreen] in both Android XR Full Space and
 * standard 2D Android preview/emulator layouts.
 */
data class KeyboardUiState(
    val draftText: String = "",
    val activePrefix: String = "",
    val previousWord: String? = null,
    val previousWord2: String? = null,
    val predictionState: PredictionState = PredictionState(
        fingerLetters = emptyMap(),
        topWord = null,
        wordSuggestions = emptyList(),
    ),
    val gestureUiState: GestureUiState = GestureUiState(
        activePinch = null,
        thumbsTouching = false,
    ),
    val latestHandsFrame: BothHandsFrame? = null,
    val isFallbackQwertyOpen: Boolean = false,
    val isSymbolsOpen: Boolean = false,
    val pinchSensitivity: Int = 3,
    val dominantHand: HandSide = HandSide.RIGHT,
    val useMockHands: Boolean = true,
    val trackingStatus: HandTrackingStatus = HandTrackingStatus.Idle,
    val leftHandTracked: Boolean = false,
    val rightHandTracked: Boolean = false,
    val hasHeadTracking: Boolean = false,
    val hasHandPermission: Boolean = false,
)

/**
 * Connects either live ARCore for Jetpack XR hand tracking ([HandTrackingRepository]) or the
 * debug/emulator simulator ([MockHandInputController]) through [PinchGestureStateMachine] and
 * [PredictionEngine] to drive the 8-finger dynamic predictive spatial keyboard UI.
 */
class KeyboardViewModel(application: Application) : AndroidViewModel(application) {

    private val initialSensitivity = TapTypePreferences.getPinchSensitivity(application)
    private val initialDominantHand = TapTypePreferences.getDominantHand(application)

    private val handTrackingRepository = HandTrackingRepository()

    @Volatile
    private var gestureStateMachine = buildGestureStateMachine(initialSensitivity)
    private val predictionGeneration = AtomicLong(0L)

    @Volatile
    private var predictionEngine: PredictionEngine = TrieBigramEngine.defaultFallback()

    private var activeXrSession: Session? = null
    private var frameCollectionJob: Job? = null

    val mockController: MockHandInputController = MockHandInputController(
        scope = viewModelScope,
        onToggleFallbackQwerty = { toggleFallbackQwerty() },
    )

    private val _spatialFrames = MutableStateFlow<SpatialOverlayFrame?>(null)
    val spatialFrames: StateFlow<SpatialOverlayFrame?> = _spatialFrames.asStateFlow()

    private val _uiState = MutableStateFlow(
        KeyboardUiState(
            predictionState = predictionEngine.predict(
                prefix = "",
                previousWord = null,
                previousWord2 = null,
                isSentenceStart = true,
            ).let { if (initialDominantHand == HandSide.LEFT) mirrorFingerSlots(it) else it },
            latestHandsFrame = mockController.frames.value,
            pinchSensitivity = initialSensitivity,
            dominantHand = initialDominantHand,
            useMockHands = true,
            trackingStatus = HandTrackingStatus.Idle,
        ),
    )
    val uiState: StateFlow<KeyboardUiState> = _uiState.asStateFlow()

    init {
        loadLanguageModelAsync()
        collectFramesFrom(mockController.frames)
    }

    override fun onCleared() {
        frameCollectionJob?.cancel()
        (predictionEngine as? AutoCloseable)?.close()
        super.onCleared()
    }

    /**
     * Updates the cached `HAND_TRACKING` runtime permission state reported by the host Activity.
     * If permission is revoked while live tracking is active, degrades cleanly back to mock mode.
     */
    fun updatePermissionState(hasHandPermission: Boolean) {
        val current = _uiState.value
        if (current.hasHandPermission == hasHandPermission && (hasHandPermission || current.useMockHands)) {
            return
        }
        if (!hasHandPermission) {
            _spatialFrames.value = null
            gestureStateMachine.reset()
            _uiState.update {
                it.copy(
                    hasHandPermission = false,
                    useMockHands = true,
                    hasHeadTracking = false,
                    leftHandTracked = false,
                    rightHandTracked = false,
                    trackingStatus = HandTrackingStatus.Unavailable(
                        "HAND_TRACKING permission required for live XR hand tracking",
                    ),
                    gestureUiState = gestureStateMachine.uiState,
                )
            }
            if (frameCollectionJob?.isActive != true || !current.useMockHands) {
                collectFramesFrom(mockController.frames)
            }
        } else {
            _uiState.update { it.copy(hasHandPermission = true) }
        }
    }

    /**
     * Attempts to configure and start live hand tracking on [session].
     * If configuration succeeds, switches out of mock mode automatically; otherwise degrades
     * cleanly to mock mode while recording the unavailability reason in [KeyboardUiState.trackingStatus].
     */
    fun startXrTracking(session: Session, forceRestart: Boolean = false) {
        val current = _uiState.value
        if (
            !forceRestart &&
            activeXrSession === session &&
            !current.useMockHands &&
            current.trackingStatus is HandTrackingStatus.Active &&
            frameCollectionJob?.isActive == true
        ) {
            return
        }

        activeXrSession = session
        _spatialFrames.value = null

        val connection = handTrackingRepository.startTracking(
            session = session,
            context = getApplication(),
            enableActivitySpaceTransforms = true,
            onStreamError = { reason ->
                onXrStreamError(reason)
            },
        )
        if (connection.status is HandTrackingStatus.Active) {
            gestureStateMachine.reset()
            _uiState.update {
                it.copy(
                    useMockHands = false,
                    trackingStatus = connection.status,
                    hasHeadTracking = connection.hasHeadTracking,
                    hasHandPermission = true,
                    leftHandTracked = false,
                    rightHandTracked = false,
                    gestureUiState = gestureStateMachine.uiState,
                )
            }
            collectCombinedFramesFrom(connection.combinedFrames)
        } else {
            _uiState.update {
                it.copy(
                    useMockHands = true,
                    trackingStatus = connection.status,
                    hasHeadTracking = false,
                    leftHandTracked = false,
                    rightHandTracked = false,
                )
            }
            collectFramesFrom(mockController.frames)
        }
    }

    /**
     * Marks XR hand tracking unavailable when the runtime permission is denied or no XR session
     * can be created on the current device, keeping the app usable in Mock Simulator mode.
     */
    fun onXrUnavailable(reason: String) {
        _spatialFrames.value = null
        _uiState.update {
            it.copy(
                useMockHands = true,
                hasHeadTracking = false,
                leftHandTracked = false,
                rightHandTracked = false,
                trackingStatus = HandTrackingStatus.Unavailable(reason),
            )
        }
        if (frameCollectionJob?.isActive != true) {
            collectFramesFrom(mockController.frames)
        }
    }

    private fun onXrStreamError(reason: String) {
        _spatialFrames.value = null
        gestureStateMachine.reset()
        _uiState.update {
            it.copy(
                useMockHands = true,
                hasHeadTracking = false,
                leftHandTracked = false,
                rightHandTracked = false,
                trackingStatus = HandTrackingStatus.Unavailable(reason),
                gestureUiState = gestureStateMachine.uiState,
            )
        }
        collectFramesFrom(mockController.frames)
    }

    /**
     * Toggles between the live XR hand tracking stream (when an XR [Session] is available)
     * and the built-in [MockHandInputController].
     */
    fun setUseMockHands(useMock: Boolean) {
        if (useMock) {
            _spatialFrames.value = null
            gestureStateMachine.reset()
            _uiState.update {
                it.copy(
                    useMockHands = true,
                    leftHandTracked = false,
                    rightHandTracked = false,
                    gestureUiState = gestureStateMachine.uiState,
                    latestHandsFrame = mockController.frames.value,
                )
            }
            collectFramesFrom(mockController.frames)
            return
        }

        val session = activeXrSession
        if (session != null) {
            startXrTracking(session, forceRestart = true)
        } else {
            _uiState.update {
                it.copy(
                    useMockHands = true,
                    trackingStatus = HandTrackingStatus.Unavailable(
                        "No active XR session — staying in Mock Simulator mode",
                    ),
                )
            }
        }
    }

    /**
     * Commits a character chosen from the compact QWERTY fallback panel and immediately
     * auto-closes the fallback panel to return the user to 8-finger predictive mode.
     */
    fun onFallbackQwertyChar(char: Char) {
        applyKeyAction(
            action = KeyAction.CharInput(char),
            closeFallbackQwerty = true,
        )
    }

    /**
     * Directly dispatches a [KeyAction] (used by direct 2D fallback taps or QWERTY controls).
     */
    fun dispatchAction(action: KeyAction) {
        applyKeyAction(action = action)
    }

    /**
     * Completes a specific word tapped from the secondary suggestion chips.
     */
    fun selectWordSuggestion(word: String) {
        val cleaned = word.trim()
        if (cleaned.isEmpty()) return
        var prev1: String? = null
        var prev2: String? = null
        _uiState.update { current ->
            val baseDraft = if (
                current.activePrefix.isNotEmpty() &&
                current.draftText.endsWith(current.activePrefix)
            ) {
                current.draftText.dropLast(current.activePrefix.length)
            } else {
                current.draftText
            }
            val newDraft = "$baseDraft$cleaned "
            val newPreviousWord = cleaned.lowercase()
            val newPreviousWord2 = current.previousWord
            prev1 = newPreviousWord
            prev2 = newPreviousWord2
            current.copy(
                draftText = newDraft,
                activePrefix = "",
                previousWord = newPreviousWord,
                previousWord2 = newPreviousWord2,
            )
        }
        val committed = prev1
        if (committed != null) {
            recordWordAndRefreshAsync(
                committedWord = committed,
                committedPrev1 = prev2,
                committedPrev2 = null,
                nextPrefix = "",
                nextPrev1 = committed,
                nextPrev2 = prev2,
                isSentenceStart = false,
            )
        }
    }

    fun toggleFallbackQwerty() {
        _uiState.update {
            val open = !it.isFallbackQwertyOpen
            it.copy(
                isFallbackQwertyOpen = open,
                isSymbolsOpen = if (open) false else it.isSymbolsOpen,
            )
        }
    }

    fun toggleSymbols() {
        _uiState.update {
            val open = !it.isSymbolsOpen
            it.copy(
                isSymbolsOpen = open,
                isFallbackQwertyOpen = if (open) false else it.isFallbackQwertyOpen,
            )
        }
    }

    fun onSymbolChar(char: Char) {
        applyKeyAction(action = KeyAction.CharInput(char))
    }

    /**
     * Re-reads pinch sensitivity and dominant hand from [TapTypePreferences] so changes made
     * in [com.xrkeyboard.SettingsActivity] take effect immediately on resume.
     */
    fun syncPreferences() {
        val app = getApplication<Application>()
        val storedSensitivity = TapTypePreferences.getPinchSensitivity(app)
        val storedDominantHand = TapTypePreferences.getDominantHand(app)
        val current = _uiState.value

        val sensitivityChanged = storedSensitivity != current.pinchSensitivity
        val dominanceChanged = storedDominantHand != current.dominantHand
        if (!sensitivityChanged && !dominanceChanged) return

        if (sensitivityChanged) {
            gestureStateMachine = buildGestureStateMachine(storedSensitivity)
        }
        _uiState.update { state ->
            val nextPrediction = if (dominanceChanged) {
                mirrorFingerSlots(state.predictionState)
            } else {
                state.predictionState
            }
            state.copy(
                pinchSensitivity = storedSensitivity,
                dominantHand = storedDominantHand,
                predictionState = nextPrediction,
                gestureUiState = if (sensitivityChanged) gestureStateMachine.uiState else state.gestureUiState,
            )
        }
    }

    fun setPinchSensitivity(level: Int) {
        val clamped = level.coerceIn(1, 5)
        TapTypePreferences.setPinchSensitivity(getApplication(), clamped)
        gestureStateMachine = buildGestureStateMachine(clamped)
        _uiState.update {
            it.copy(
                pinchSensitivity = clamped,
                gestureUiState = gestureStateMachine.uiState,
            )
        }
    }

    private fun buildGestureStateMachine(sensitivity: Int): PinchGestureStateMachine {
        val (pinchStart, pinchRelease) = TapTypePreferences.pinchThresholdsForLevel(sensitivity)
        val (thumbStart, thumbRelease) = TapTypePreferences.thumbTapThresholdsForLevel(sensitivity)
        return PinchGestureStateMachine(
            pinchStartDistanceM = pinchStart,
            pinchReleaseDistanceM = pinchRelease,
            thumbTapStartDistanceM = thumbStart,
            thumbTapReleaseDistanceM = thumbRelease,
        )
    }

    fun setDominantHand(side: HandSide) {
        val currentSide = _uiState.value.dominantHand
        if (currentSide == side) return
        TapTypePreferences.setDominantHand(getApplication(), side)
        _uiState.update { current ->
            current.copy(
                dominantHand = side,
                predictionState = mirrorFingerSlots(current.predictionState),
            )
        }
    }

    private fun applyDominantHand(state: PredictionState): PredictionState =
        if (_uiState.value.dominantHand == HandSide.LEFT) mirrorFingerSlots(state) else state

    private fun mirrorFingerSlots(state: PredictionState): PredictionState {
        val mirrored = LinkedHashMap<FingerSlot, Char>(state.fingerLetters.size)
        for ((slot, ch) in state.fingerLetters) {
            val opposite = if (slot.hand == HandSide.RIGHT) HandSide.LEFT else HandSide.RIGHT
            mirrored[FingerSlot(opposite, slot.finger)] = ch
        }
        return state.copy(fingerLetters = mirrored)
    }

    fun clearDraft() {
        gestureStateMachine.reset()
        _uiState.update { current ->
            current.copy(
                draftText = "",
                activePrefix = "",
                previousWord = null,
                previousWord2 = null,
                gestureUiState = gestureStateMachine.uiState,
            )
        }
        val gen = predictionGeneration.incrementAndGet()
        viewModelScope.launch(Dispatchers.Default) {
            predictionEngine.resetSessionCache()
            val nextPred = applyDominantHand(
                predictionEngine.predict(
                    prefix = "",
                    previousWord = null,
                    previousWord2 = null,
                    isSentenceStart = true,
                ),
            )
            if (predictionGeneration.get() == gen) {
                _uiState.update { it.copy(predictionState = nextPred) }
            }
        }
    }

    private fun loadLanguageModelAsync() {
        viewModelScope.launch {
            val loadedEngine: PredictionEngine = withContext(Dispatchers.Default) {
                runCatching {
                    val res = getApplication<Application>().resources
                    val base = res.openRawResource(R.raw.words_en).use { wordsStream ->
                        val bi = runCatching { res.openRawResource(R.raw.bigrams_en) }.getOrNull()
                        val tri = runCatching { res.openRawResource(R.raw.trigrams_en) }.getOrNull()
                        val priors = runCatching { res.openRawResource(R.raw.first_char_priors_en) }.getOrNull()
                        val chars = runCatching { res.openRawResource(R.raw.char_ngrams_en) }.getOrNull()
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

                    // Prefer Pythia KV-cached INT8 ONNX (< 2ms P99) with background warm-up.
                    runCatching {
                        res.openRawResource(R.raw.xr_pythia14m_int8).use { onnxStream ->
                            res.openRawResource(R.raw.pythia14m_vocab).use { vocabStream ->
                                res.openRawResource(R.raw.pythia14m_head_words).use { headStream ->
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
                            res.openRawResource(R.raw.xr_gru_context_int8).use { onnxStream ->
                                res.openRawResource(R.raw.gru_input_vocab).use { vocabStream ->
                                    res.openRawResource(R.raw.gru_suffix_vocab).use { sufStream ->
                                        res.openRawResource(R.raw.gru_head_words).use { headStream ->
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
                }.getOrElse {
                    TrieBigramEngine.defaultFallback()
                }
            }
            val old = predictionEngine
            predictionEngine = loadedEngine
            if (old !== loadedEngine) {
                (old as? AutoCloseable)?.close()
            }
            val snap = _uiState.value
            refreshPredictionAsync(
                prefix = snap.activePrefix,
                previousWord = snap.previousWord,
                previousWord2 = snap.previousWord2,
                isSentenceStart = snap.previousWord == null,
            )
        }
    }

    private fun refreshPredictionAsync(
        prefix: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ) {
        val gen = predictionGeneration.incrementAndGet()
        viewModelScope.launch(Dispatchers.Default) {
            val pred = applyDominantHand(
                predictionEngine.predict(
                    prefix = prefix,
                    previousWord = previousWord,
                    previousWord2 = previousWord2,
                    isSentenceStart = isSentenceStart,
                ),
            )
            if (predictionGeneration.get() == gen) {
                _uiState.update { it.copy(predictionState = pred) }
            }
        }
    }

    private fun recordWordAndRefreshAsync(
        committedWord: String,
        committedPrev1: String?,
        committedPrev2: String?,
        nextPrefix: String,
        nextPrev1: String?,
        nextPrev2: String?,
        isSentenceStart: Boolean,
    ) {
        val gen = predictionGeneration.incrementAndGet()
        viewModelScope.launch(Dispatchers.Default) {
            predictionEngine.recordCommittedWord(
                word = committedWord,
                previousWord = committedPrev1,
                previousWord2 = committedPrev2,
                isSentenceStart = committedPrev1 == null,
            )
            val pred = applyDominantHand(
                predictionEngine.predict(
                    prefix = nextPrefix,
                    previousWord = nextPrev1,
                    previousWord2 = nextPrev2,
                    isSentenceStart = isSentenceStart,
                ),
            )
            if (predictionGeneration.get() == gen) {
                _uiState.update { it.copy(predictionState = pred) }
            }
        }
    }

    private fun collectFramesFrom(flow: Flow<BothHandsFrame>) {
        frameCollectionJob?.cancel()
        frameCollectionJob = viewModelScope.launch {
            flow.collect { frame ->
                onHandsFrame(frame)
            }
        }
    }

    private fun collectCombinedFramesFrom(flow: Flow<Pair<BothHandsFrame, SpatialOverlayFrame>>) {
        frameCollectionJob?.cancel()
        frameCollectionJob = viewModelScope.launch {
            flow.collect { (handsFrame, spatialFrame) ->
                _spatialFrames.value = spatialFrame
                onHandsFrame(handsFrame)
            }
        }
    }

    private fun onHandsFrame(frame: BothHandsFrame) {
        val current = _uiState.value
        val leftTracked = frame.left != null
        val rightTracked = frame.right != null
        val action = gestureStateMachine.processFrame(
            frame = frame,
            fingerLetters = current.predictionState.fingerLetters,
        )
        val gestureUi = gestureStateMachine.uiState
        if (action != null) {
            applyKeyAction(
                action = action,
                latestFrame = frame,
                gestureUi = gestureUi,
                leftHandTracked = leftTracked,
                rightHandTracked = rightTracked,
            )
        } else if (
            current.leftHandTracked != leftTracked ||
            current.rightHandTracked != rightTracked ||
            current.gestureUiState != gestureUi
        ) {
            _uiState.update {
                it.copy(
                    latestHandsFrame = frame,
                    gestureUiState = gestureUi,
                    leftHandTracked = leftTracked,
                    rightHandTracked = rightTracked,
                )
            }
        }
    }

    private fun applyKeyAction(
        action: KeyAction,
        latestFrame: BothHandsFrame? = null,
        gestureUi: GestureUiState? = null,
        leftHandTracked: Boolean? = null,
        rightHandTracked: Boolean? = null,
        closeFallbackQwerty: Boolean = false,
    ) {
        var committedWord: String? = null
        var committedPrev1: String? = null
        var committedPrev2: String? = null
        var nextPrefix = ""
        var nextPrev1: String? = null
        var nextPrev2: String? = null
        var shouldPredict = false

        _uiState.update { current ->
            val updated = when (action) {
                is KeyAction.CharInput -> {
                    val newDraft = current.draftText + action.char
                    val newPrefix = current.activePrefix + action.char
                    nextPrefix = newPrefix
                    nextPrev1 = current.previousWord
                    nextPrev2 = current.previousWord2
                    shouldPredict = true
                    current.copy(
                        draftText = newDraft,
                        activePrefix = newPrefix,
                    )
                }

                KeyAction.Space -> {
                    val typed = current.activePrefix.trim().takeIf { it.isNotEmpty() }?.lowercase()
                    val newPrev1 = typed ?: current.previousWord
                    val newPrev2 = if (typed != null) current.previousWord else current.previousWord2
                    if (typed != null) {
                        committedWord = typed
                        committedPrev1 = current.previousWord
                        committedPrev2 = current.previousWord2
                    }
                    nextPrefix = ""
                    nextPrev1 = newPrev1
                    nextPrev2 = newPrev2
                    shouldPredict = true
                    current.copy(
                        draftText = current.draftText + ' ',
                        activePrefix = "",
                        previousWord = newPrev1,
                        previousWord2 = newPrev2,
                    )
                }

                KeyAction.Backspace -> {
                    if (current.draftText.isEmpty()) {
                        current
                    } else {
                        val newDraft = current.draftText.dropLast(1)
                        val (newPrefix, newPreviousWord, newPreviousWord2) = recomputeBuffersAfterDraftChange(newDraft)
                        nextPrefix = newPrefix
                        nextPrev1 = newPreviousWord
                        nextPrev2 = newPreviousWord2
                        shouldPredict = true
                        current.copy(
                            draftText = newDraft,
                            activePrefix = newPrefix,
                            previousWord = newPreviousWord,
                            previousWord2 = newPreviousWord2,
                        )
                    }
                }

                KeyAction.CompleteWord -> {
                    val topWord = current.predictionState.topWord
                    if (topWord == null) {
                        current
                    } else {
                        val baseDraft = if (
                            current.activePrefix.isNotEmpty() &&
                            current.draftText.endsWith(current.activePrefix)
                        ) {
                            current.draftText.dropLast(current.activePrefix.length)
                        } else {
                            current.draftText
                        }
                        val newDraft = "$baseDraft$topWord "
                        val newPreviousWord = topWord.lowercase()
                        val newPreviousWord2 = current.previousWord
                        committedWord = newPreviousWord
                        committedPrev1 = current.previousWord
                        committedPrev2 = current.previousWord2
                        nextPrefix = ""
                        nextPrev1 = newPreviousWord
                        nextPrev2 = newPreviousWord2
                        shouldPredict = true
                        current.copy(
                            draftText = newDraft,
                            activePrefix = "",
                            previousWord = newPreviousWord,
                            previousWord2 = newPreviousWord2,
                        )
                    }
                }
            }

            updated.copy(
                latestHandsFrame = latestFrame ?: updated.latestHandsFrame,
                gestureUiState = gestureUi ?: updated.gestureUiState,
                leftHandTracked = leftHandTracked ?: updated.leftHandTracked,
                rightHandTracked = rightHandTracked ?: updated.rightHandTracked,
                isFallbackQwertyOpen = if (closeFallbackQwerty) false else updated.isFallbackQwertyOpen,
            )
        }

        if (shouldPredict) {
            val committed = committedWord
            if (committed != null) {
                recordWordAndRefreshAsync(
                    committedWord = committed,
                    committedPrev1 = committedPrev1,
                    committedPrev2 = committedPrev2,
                    nextPrefix = nextPrefix,
                    nextPrev1 = nextPrev1,
                    nextPrev2 = nextPrev2,
                    isSentenceStart = nextPrev1 == null,
                )
            } else {
                refreshPredictionAsync(
                    prefix = nextPrefix,
                    previousWord = nextPrev1,
                    previousWord2 = nextPrev2,
                    isSentenceStart = nextPrev1 == null,
                )
            }
        }
    }

    private fun recomputeBuffersAfterDraftChange(draft: String): Triple<String, String?, String?> {
        if (draft.isEmpty()) return Triple("", null, null)
        if (draft.last().isWhitespace()) {
            val words = draft.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            return Triple(
                "",
                words.lastOrNull()?.lowercase(),
                words.dropLast(1).lastOrNull()?.lowercase(),
            )
        }
        val lastSpaceIdx = draft.indexOfLast { it.isWhitespace() }
        val activePrefix = if (lastSpaceIdx == -1) draft else draft.substring(lastSpaceIdx + 1)
        val beforePrefix = if (lastSpaceIdx <= 0) "" else draft.substring(0, lastSpaceIdx)
        val priorWords = beforePrefix.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return Triple(
            activePrefix,
            priorWords.lastOrNull()?.lowercase(),
            priorWords.dropLast(1).lastOrNull()?.lowercase(),
        )
    }
}
