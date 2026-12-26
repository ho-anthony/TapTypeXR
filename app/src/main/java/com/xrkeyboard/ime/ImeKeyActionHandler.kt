package com.xrkeyboard.ime

import android.view.inputmethod.InputConnection
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine

/**
 * Immutable description of a prediction (and optional committed-word learning) operation
 * that can be executed safely off the main thread via [ImeKeyActionHandler.executePredictionRequest].
 */
data class PredictionRequest(
    val prefix: String,
    val previousWord: String?,
    val previousWord2: String?,
    val isSentenceStart: Boolean,
    val committedWord: String? = null,
    val committedPreviousWord: String? = null,
    val committedPreviousWord2: String? = null,
    val committedIsSentenceStart: Boolean = false,
    val resetSessionCache: Boolean = false,
)

/**
 * Pure controller bridging [KeyAction] events from gesture/tap input to Android's
 * [InputConnection] while tracking the active word prefix, previous word context,
 * dominant-hand slot mirroring, and dynamic [PredictionState].
 */
class ImeKeyActionHandler(
    dominantHand: HandSide = HandSide.RIGHT,
    private val predictor: (prefix: String, previousWord: String?) -> PredictionState,
) {
    @Volatile
    private var engineRef: PredictionEngine? = null
    private val sessionTextBuffer = StringBuilder()

    constructor(
        engine: PredictionEngine,
        dominantHand: HandSide = HandSide.RIGHT,
    ) : this(
        dominantHand = dominantHand,
        predictor = { prefix, previousWord -> engine.predict(prefix, previousWord) },
    ) {
        engineRef = engine
    }

    constructor(
        engine: TrieBigramEngine,
        dominantHand: HandSide = HandSide.RIGHT,
    ) : this(engine as PredictionEngine, dominantHand)

    var dominantHand: HandSide = dominantHand
        private set

    var activePrefix: String = ""
        private set

    var previousWord: String? = null
        private set

    var previousWord2: String? = null
        private set

    private var rawPredictionState: PredictionState = computeRawPrediction(
        prefix = "",
        previousWord = null,
        previousWord2 = null,
        isSentenceStart = true,
    )

    var predictionState: PredictionState = applyDominantHand(rawPredictionState)
        private set

    /**
     * Updates the active dominant hand and immediately re-projects [predictionState]
     * (mirroring left/right finger slots when [HandSide.LEFT] is active).
     */
    fun setDominantHand(side: HandSide): PredictionState {
        if (dominantHand == side) {
            return predictionState
        }
        dominantHand = side
        predictionState = applyDominantHand(rawPredictionState)
        return predictionState
    }

    /**
     * Replaces the underlying [PredictionEngine] once asynchronous model loading & warm-up finishes
     * and synchronously recomputes predictions.
     */
    fun attachEngine(engine: PredictionEngine): PredictionState {
        val request = setEngineWithoutPredicting(engine)
        return applyPredictionResult(executePredictionRequest(request))
    }

    /**
     * Replaces the underlying [PredictionEngine] without running inference on the calling thread.
     * Callers should pass the returned [PredictionRequest] to [executePredictionRequest] on a
     * background dispatcher and apply the result on the main thread via [applyPredictionResult].
     */
    fun setEngineWithoutPredicting(engine: PredictionEngine): PredictionRequest {
        engineRef = engine
        return currentPredictionRequest()
    }

    /**
     * Applies [action] to [inputConnection], updates prefix/context buffers, and synchronously
     * refreshes predictions. Safely no-ops if [inputConnection] is null.
     */
    fun handleAction(
        action: KeyAction,
        inputConnection: InputConnection?,
    ): PredictionState {
        val request = commitActionWithoutPredicting(action, inputConnection) ?: return predictionState
        return applyPredictionResult(executePredictionRequest(request))
    }

    /**
     * Immediately commits [action] to [inputConnection] and updates prefix/context buffers
     * without running [PredictionEngine.predict] or [PredictionEngine.recordCommittedWord].
     * Returns `null` when [action] is a no-op (e.g., null [inputConnection] or missing top word).
     */
    fun commitActionWithoutPredicting(
        action: KeyAction,
        inputConnection: InputConnection?,
    ): PredictionRequest? {
        if (inputConnection == null) {
            return null
        }

        return when (action) {
            is KeyAction.CharInput -> {
                inputConnection.commitText(action.char.toString(), 1)
                activePrefix += action.char
                appendSessionText(action.char.toString())
                currentPredictionRequest()
            }

            KeyAction.Space -> {
                inputConnection.commitText(" ", 1)
                appendSessionText(" ")
                var committedWord: String? = null
                var committedPrev1: String? = null
                var committedPrev2: String? = null
                var committedSentenceStart = false
                if (activePrefix.isNotBlank()) {
                    val committed = activePrefix.trim()
                    committedWord = committed
                    committedPrev1 = previousWord
                    committedPrev2 = previousWord2
                    committedSentenceStart = previousWord == null
                    previousWord2 = previousWord
                    previousWord = committed
                }
                activePrefix = ""
                PredictionRequest(
                    prefix = activePrefix,
                    previousWord = previousWord,
                    previousWord2 = previousWord2,
                    isSentenceStart = previousWord == null,
                    committedWord = committedWord,
                    committedPreviousWord = committedPrev1,
                    committedPreviousWord2 = committedPrev2,
                    committedIsSentenceStart = committedSentenceStart,
                )
            }

            KeyAction.Backspace -> {
                inputConnection.deleteSurroundingText(1, 0)
                if (sessionTextBuffer.isNotEmpty()) {
                    sessionTextBuffer.deleteCharAt(sessionTextBuffer.length - 1)
                }
                if (activePrefix.isNotEmpty()) {
                    activePrefix = activePrefix.dropLast(1)
                } else {
                    recoverContextAfterBackspacePastPrefix(inputConnection)
                }
                currentPredictionRequest()
            }

            KeyAction.CompleteWord -> {
                val topWord = predictionState.topWord ?: return null
                inputConnection.beginBatchEdit()
                try {
                    if (activePrefix.isNotEmpty()) {
                        inputConnection.deleteSurroundingText(activePrefix.length, 0)
                    }
                    inputConnection.commitText("$topWord ", 1)
                } finally {
                    inputConnection.endBatchEdit()
                }
                if (activePrefix.isNotEmpty() && sessionTextBuffer.endsWith(activePrefix)) {
                    sessionTextBuffer.delete(
                        sessionTextBuffer.length - activePrefix.length,
                        sessionTextBuffer.length,
                    )
                }
                appendSessionText("$topWord ")

                val committedPrev1 = previousWord
                val committedPrev2 = previousWord2
                val committedSentenceStart = previousWord == null
                previousWord2 = previousWord
                previousWord = topWord
                activePrefix = ""

                PredictionRequest(
                    prefix = activePrefix,
                    previousWord = previousWord,
                    previousWord2 = previousWord2,
                    isSentenceStart = previousWord == null,
                    committedWord = topWord,
                    committedPreviousWord = committedPrev1,
                    committedPreviousWord2 = committedPrev2,
                    committedIsSentenceStart = committedSentenceStart,
                )
            }
        }
    }

    /**
     * Executes [request] (session cache reset, committed-word recording, and next-letter/word
     * inference) and returns the raw (unmirrored) [PredictionState]. Safe to run on
     * `Dispatchers.Default`.
     */
    fun executePredictionRequest(request: PredictionRequest): PredictionState {
        val eng = engineRef
        if (request.resetSessionCache) {
            eng?.resetSessionCache()
        }
        val committed = request.committedWord
        if (committed != null) {
            eng?.recordCommittedWord(
                word = committed,
                previousWord = request.committedPreviousWord,
                previousWord2 = request.committedPreviousWord2,
                isSentenceStart = request.committedIsSentenceStart,
            )
        }
        return computeRawPrediction(
            prefix = request.prefix,
            previousWord = request.previousWord,
            previousWord2 = request.previousWord2,
            isSentenceStart = request.isSentenceStart,
        )
    }

    /**
     * Stores [rawState] and applies [dominantHand] slot mirroring to produce the new
     * [predictionState]. Invoke on the main thread when an async prediction finishes.
     */
    fun applyPredictionResult(rawState: PredictionState): PredictionState {
        rawPredictionState = rawState
        predictionState = applyDominantHand(rawState)
        return predictionState
    }

    /**
     * Resets active input buffers and synchronously recomputes initial predictions.
     * Invoked when an input session starts or finishes.
     */
    fun reset(): PredictionState {
        val request = resetWithoutPredicting()
        return applyPredictionResult(executePredictionRequest(request))
    }

    /**
     * Resets active input buffers (optionally seeding context from [inputConnection]'s text
     * before cursor) without blocking on inference.
     */
    fun resetWithoutPredicting(inputConnection: InputConnection? = null): PredictionRequest {
        sessionTextBuffer.setLength(0)
        activePrefix = ""
        previousWord = null
        previousWord2 = null

        val existingText = readTextBeforeCursor(inputConnection)
        if (!existingText.isNullOrEmpty()) {
            applyBuffersFromText(existingText)
        }

        return PredictionRequest(
            prefix = activePrefix,
            previousWord = previousWord,
            previousWord2 = previousWord2,
            isSentenceStart = previousWord == null,
            resetSessionCache = true,
        )
    }

    /**
     * Synchronizes prefix and prior-word context from [inputConnection] when restarting an
     * existing input session without wiping state if the editor reports empty/null text.
     */
    fun syncContextWithoutPredicting(inputConnection: InputConnection?): PredictionRequest {
        val existingText = readTextBeforeCursor(inputConnection)
        if (!existingText.isNullOrEmpty()) {
            applyBuffersFromText(existingText)
        }
        return currentPredictionRequest()
    }

    private fun recoverContextAfterBackspacePastPrefix(inputConnection: InputConnection) {
        val editorText = readTextBeforeCursor(inputConnection)
        when {
            !editorText.isNullOrEmpty() -> applyBuffersFromText(editorText)
            sessionTextBuffer.isNotEmpty() -> applyBuffersFromText(sessionTextBuffer.toString())
            else -> {
                activePrefix = ""
                previousWord = null
                previousWord2 = null
            }
        }
    }

    private fun applyBuffersFromText(text: String) {
        sessionTextBuffer.setLength(0)
        val trimmedTail = if (text.length > MAX_SESSION_BUFFER_CHARS) {
            text.substring(text.length - MAX_SESSION_BUFFER_CHARS)
        } else {
            text
        }
        sessionTextBuffer.append(trimmedTail)
        val (prefix, prev1, prev2) = recomputeBuffersFromText(trimmedTail)
        activePrefix = prefix
        previousWord = prev1
        previousWord2 = prev2
    }

    private fun appendSessionText(chunk: String) {
        sessionTextBuffer.append(chunk)
        if (sessionTextBuffer.length > MAX_SESSION_BUFFER_CHARS) {
            sessionTextBuffer.delete(0, sessionTextBuffer.length - MAX_SESSION_BUFFER_CHARS)
        }
    }

    private fun readTextBeforeCursor(inputConnection: InputConnection?): String? {
        if (inputConnection == null) return null
        return runCatching {
            val cs = inputConnection.getTextBeforeCursor(CURSOR_CONTEXT_LOOKBACK_CHARS, 0) ?: return null
            if (cs.isEmpty()) "" else cs.toString()
        }.getOrNull()
    }

    private fun currentPredictionRequest(): PredictionRequest = PredictionRequest(
        prefix = activePrefix,
        previousWord = previousWord,
        previousWord2 = previousWord2,
        isSentenceStart = previousWord == null,
    )

    private fun computeRawPrediction(
        prefix: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ): PredictionState {
        val eng = engineRef
        return if (eng != null) {
            eng.predict(
                prefix = prefix,
                previousWord = previousWord,
                previousWord2 = previousWord2,
                isSentenceStart = isSentenceStart,
            )
        } else {
            predictor(prefix, previousWord)
        }
    }

    private fun applyDominantHand(state: PredictionState): PredictionState {
        if (dominantHand != HandSide.LEFT) return state
        val mirrored = LinkedHashMap<FingerSlot, Char>(state.fingerLetters.size)
        for ((slot, ch) in state.fingerLetters) {
            val opposite = if (slot.hand == HandSide.RIGHT) HandSide.LEFT else HandSide.RIGHT
            mirrored[FingerSlot(opposite, slot.finger)] = ch
        }
        return state.copy(fingerLetters = mirrored)
    }

    private companion object {
        const val CURSOR_CONTEXT_LOOKBACK_CHARS = 128
        const val MAX_SESSION_BUFFER_CHARS = 256
        val WHITESPACE_REGEX = Regex("\\s+")

        fun recomputeBuffersFromText(text: String): Triple<String, String?, String?> {
            if (text.isEmpty()) return Triple("", null, null)
            if (text.last().isWhitespace()) {
                val words = text.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                return Triple(
                    "",
                    words.lastOrNull()?.lowercase(),
                    words.dropLast(1).lastOrNull()?.lowercase(),
                )
            }
            val lastSpaceIdx = text.indexOfLast { it.isWhitespace() }
            val prefix = if (lastSpaceIdx == -1) text else text.substring(lastSpaceIdx + 1)
            val beforePrefix = if (lastSpaceIdx <= 0) "" else text.substring(0, lastSpaceIdx)
            val priorWords = beforePrefix.trim().split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
            return Triple(
                prefix,
                priorWords.lastOrNull()?.lowercase(),
                priorWords.dropLast(1).lastOrNull()?.lowercase(),
            )
        }
    }
}

