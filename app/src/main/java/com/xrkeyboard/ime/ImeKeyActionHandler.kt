package com.xrkeyboard.ime

import android.view.inputmethod.InputConnection
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine

/**
 * Pure controller bridging [KeyAction] events from gesture/tap input to Android's
 * [InputConnection] while tracking the active word prefix, previous word context,
 * and dynamic [PredictionState].
 */
class ImeKeyActionHandler(
    private val predictor: (prefix: String, previousWord: String?) -> PredictionState,
) {
    private var engineRef: PredictionEngine? = null

    constructor(engine: PredictionEngine) : this(
        predictor = { prefix, previousWord -> engine.predict(prefix, previousWord) },
    ) {
        engineRef = engine
    }

    constructor(engine: TrieBigramEngine) : this(engine as PredictionEngine)

    var activePrefix: String = ""
        private set

    var previousWord: String? = null
        private set

    var previousWord2: String? = null
        private set

    var predictionState: PredictionState = computePrediction()
        private set

    /**
     * Replaces the underlying [PredictionEngine] once asynchronous model loading & warm-up finishes.
     */
    fun attachEngine(engine: PredictionEngine): PredictionState {
        engineRef = engine
        return refreshPredictions()
    }

    /**
     * Applies [action] to [inputConnection], updates prefix/context buffers, and refreshes
     * predictions. Safely no-ops if [inputConnection] is null.
     */
    fun handleAction(
        action: KeyAction,
        inputConnection: InputConnection?,
    ): PredictionState {
        if (inputConnection == null) {
            return predictionState
        }

        when (action) {
            is KeyAction.CharInput -> {
                inputConnection.commitText(action.char.toString(), 1)
                activePrefix += action.char
                refreshPredictions()
            }

            KeyAction.Space -> {
                inputConnection.commitText(" ", 1)
                if (activePrefix.isNotBlank()) {
                    val committed = activePrefix.trim()
                    engineRef?.recordCommittedWord(
                        word = committed,
                        previousWord = previousWord,
                        previousWord2 = previousWord2,
                        isSentenceStart = previousWord == null,
                    )
                    previousWord2 = previousWord
                    previousWord = committed
                }
                activePrefix = ""
                refreshPredictions()
            }

            KeyAction.Backspace -> {
                inputConnection.deleteSurroundingText(1, 0)
                if (activePrefix.isNotEmpty()) {
                    activePrefix = activePrefix.dropLast(1)
                }
                refreshPredictions()
            }

            KeyAction.CompleteWord -> {
                val topWord = predictionState.topWord ?: return predictionState
                inputConnection.beginBatchEdit()
                try {
                    if (activePrefix.isNotEmpty()) {
                        inputConnection.deleteSurroundingText(activePrefix.length, 0)
                    }
                    inputConnection.commitText("$topWord ", 1)
                } finally {
                    inputConnection.endBatchEdit()
                }
                engineRef?.recordCommittedWord(
                    word = topWord,
                    previousWord = previousWord,
                    previousWord2 = previousWord2,
                    isSentenceStart = previousWord == null,
                )
                previousWord2 = previousWord
                previousWord = topWord
                activePrefix = ""
                refreshPredictions()
            }
        }

        return predictionState
    }

    /**
     * Resets active input buffers and recomputes initial predictions.
     * Invoked when an input session starts or finishes.
     */
    fun reset(): PredictionState {
        activePrefix = ""
        previousWord = null
        previousWord2 = null
        engineRef?.resetSessionCache()
        return refreshPredictions()
    }

    private fun computePrediction(): PredictionState {
        val eng = engineRef
        return if (eng != null) {
            eng.predict(
                prefix = activePrefix,
                previousWord = previousWord,
                previousWord2 = previousWord2,
                isSentenceStart = previousWord == null,
            )
        } else {
            predictor(activePrefix, previousWord)
        }
    }

    private fun refreshPredictions(): PredictionState {
        predictionState = computePrediction()
        return predictionState
    }
}
