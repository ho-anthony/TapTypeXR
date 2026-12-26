package com.xrkeyboard.domain.prediction

import com.xrkeyboard.domain.model.PredictionState

/**
 * Pure-Kotlin interface for the 8-finger dynamic predictive spatial keyboard engine.
 *
 * Allows swapping or layering statistical Trie/Kneser-Ney models, character n-gram backoffs,
 * adaptive session caches, or compact quantized neural models while remaining 100% JVM-testable.
 */
interface PredictionEngine {
    fun predict(
        prefix: String,
        previousWord: String? = null,
        previousWord2: String? = null,
        isSentenceStart: Boolean = false,
    ): PredictionState

    fun recordCommittedWord(
        word: String,
        previousWord: String? = null,
        previousWord2: String? = null,
        isSentenceStart: Boolean = false,
    ) {
        // Optional hook for adaptive session caches.
    }

    fun resetSessionCache() {
        // Optional hook for adaptive session caches.
    }

    fun containsWord(word: String): Boolean = false
}
