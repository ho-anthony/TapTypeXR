package com.xrkeyboard.ui

import android.content.Context
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.HandSide

/**
 * Lightweight on-device preferences shared between [com.xrkeyboard.SettingsActivity],
 * [KeyboardViewModel], and [com.xrkeyboard.ime.PredictiveFingerInputMethodService].
 */
object TapTypePreferences {
    private const val PREFS_NAME = "taptypexr_prefs"
    private const val KEY_PINCH_SENSITIVITY = "pinch_sensitivity"
    private const val KEY_DOMINANT_HAND = "dominant_hand"

    const val DEFAULT_PINCH_SENSITIVITY = 3

    fun getPinchSensitivity(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PINCH_SENSITIVITY, DEFAULT_PINCH_SENSITIVITY)
            .coerceIn(1, 5)

    fun setPinchSensitivity(context: Context, level: Int) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PINCH_SENSITIVITY, level.coerceIn(1, 5))
            .apply()
    }

    fun getDominantHand(context: Context): HandSide {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DOMINANT_HAND, HandSide.RIGHT.name)
        return if (stored == HandSide.LEFT.name) HandSide.LEFT else HandSide.RIGHT
    }

    fun setDominantHand(context: Context, side: HandSide) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DOMINANT_HAND, side.name)
            .apply()
    }

    fun pinchThresholdsForLevel(level: Int): Pair<Float, Float> = when (level.coerceIn(1, 5)) {
        1 -> 0.036f to 0.048f
        2 -> 0.031f to 0.043f
        3 -> PinchGestureStateMachine.PINCH_START_DISTANCE_M to PinchGestureStateMachine.PINCH_RELEASE_DISTANCE_M
        4 -> 0.022f to 0.034f
        else -> 0.018f to 0.030f
    }

    fun thumbTapThresholdsForLevel(level: Int): Pair<Float, Float> = when (level.coerceIn(1, 5)) {
        1 -> 0.038f to 0.053f
        2 -> 0.034f to 0.049f
        3 -> PinchGestureStateMachine.THUMB_TAP_START_DISTANCE_M to PinchGestureStateMachine.THUMB_TAP_RELEASE_DISTANCE_M
        4 -> 0.026f to 0.041f
        else -> 0.022f to 0.037f
    }

    fun sensitivityLabel(level: Int): String = when (level.coerceIn(1, 5)) {
        1 -> "Light"
        2 -> "Sensitive"
        3 -> "Balanced"
        4 -> "Firm"
        else -> "Strict"
    }
}
