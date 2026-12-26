package com.xrkeyboard.domain.model

enum class HandSide { LEFT, RIGHT }

enum class Finger { INDEX, MIDDLE, RING, PINKY }

data class FingerSlot(val hand: HandSide, val finger: Finger)

data class Vec3(val x: Float, val y: Float, val z: Float)

data class HandPose(
    val side: HandSide,
    val thumbTip: Vec3,
    val fingerTips: Map<Finger, Vec3>,
)

data class BothHandsFrame(
    val timestampMs: Long,
    val left: HandPose?,
    val right: HandPose?,
    val headForward: Vec3,
    val headUp: Vec3,
)

sealed class KeyAction {
    data class CharInput(val char: Char) : KeyAction()
    data object CompleteWord : KeyAction()
    data object Space : KeyAction()
    data object Backspace : KeyAction()
}

data class PredictionState(
    val fingerLetters: Map<FingerSlot, Char>,
    val topWord: String?,
    val wordSuggestions: List<String>,
)

data class GestureUiState(
    val activePinch: FingerSlot?,
    val thumbsTouching: Boolean,
)
