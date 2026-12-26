package com.xrkeyboard.domain.gesture

import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.GestureUiState
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.Vec3
import kotlin.math.sqrt

/**
 * Pure Kotlin state machine for 8-finger spatial pinch, thumb-to-thumb tap, and index flick-down gestures.
 *
 * Gesture priority and hysteresis rules:
 * 1. Thumb-to-Thumb Tap (highest priority): suppresses/clears any active fingertip pinch and emits
 *    [KeyAction.CompleteWord] upon release above [thumbTapReleaseDistanceM].
 * 2. Index Pinch + Flick Down: while either index pinch is held, downward motion along `headUp`
 *    exceeding [flickDownThresholdM] immediately emits [KeyAction.Space] (right index) or
 *    [KeyAction.Backspace] (left index) and consumes the pinch so releasing it does not also emit
 *    [KeyAction.CharInput].
 * 3. Fingertip Pinch-and-Release: locks onto the closest fingertip below [pinchStartDistanceM]
 *    and emits [KeyAction.CharInput] for the current mapped letter when released above
 *    [pinchReleaseDistanceM].
 */
class PinchGestureStateMachine(
    private val pinchStartDistanceM: Float = PINCH_START_DISTANCE_M,
    private val pinchReleaseDistanceM: Float = PINCH_RELEASE_DISTANCE_M,
    private val thumbTapStartDistanceM: Float = THUMB_TAP_START_DISTANCE_M,
    private val thumbTapReleaseDistanceM: Float = THUMB_TAP_RELEASE_DISTANCE_M,
    private val flickDownThresholdM: Float = FLICK_DOWN_THRESHOLD_M,
) {

    var uiState: GestureUiState = GestureUiState(activePinch = null, thumbsTouching = false)
        private set

    private var thumbsTouching: Boolean = false
    private var activePinch: FingerSlot? = null
    private var pinchStartPos: Vec3? = null
    private var pinchStartHeadUp: Vec3? = null
    private var pinchConsumedByFlick: Boolean = false

    fun processFrame(
        frame: BothHandsFrame,
        fingerLetters: Map<FingerSlot, Char>,
    ): KeyAction? {
        // Priority 1: Thumb-to-Thumb Tap
        if (thumbsTouching) {
            val left = frame.left
            val right = frame.right
            if (left == null || right == null) {
                // Hand tracking lost mid-tap: reset cleanly without misfiring.
                reset()
                return null
            }
            val thumbDist = distance(left.thumbTip, right.thumbTip)
            if (thumbDist > thumbTapReleaseDistanceM) {
                thumbsTouching = false
                clearPinchState()
                updateUiState()
                return KeyAction.CompleteWord
            }
            // Still touching (or within hysteresis band): suppress all fingertip pinches.
            updateUiState()
            return null
        }

        if (frame.left != null && frame.right != null) {
            val thumbDist = distance(frame.left.thumbTip, frame.right.thumbTip)
            if (thumbDist < thumbTapStartDistanceM) {
                thumbsTouching = true
                clearPinchState()
                updateUiState()
                return null
            }
        }

        // Priority 2: Active Fingertip Pinch (Index Flick-Down & Release)
        val currentSlot = activePinch
        if (currentSlot != null) {
            val hand = handFor(frame, currentSlot.hand)
            val fingerTip = hand?.fingerTips?.get(currentSlot.finger)
            if (hand == null || fingerTip == null) {
                // Tracking lost for the pinched hand/finger: reset cleanly without misfiring.
                clearPinchState()
                updateUiState()
                return null
            }

            val pinchDist = distance(hand.thumbTip, fingerTip)
            if (pinchDist > pinchReleaseDistanceM) {
                val wasConsumed = pinchConsumedByFlick
                clearPinchState()
                updateUiState()
                return if (!wasConsumed) {
                    fingerLetters[currentSlot]?.let { KeyAction.CharInput(it) }
                } else {
                    null
                }
            }

            // Pinch is still held (below or within release threshold).
            if (!pinchConsumedByFlick && currentSlot.finger == Finger.INDEX) {
                val currentPos = midpoint(hand.thumbTip, fingerTip)
                val startPos = pinchStartPos ?: currentPos
                val up = pinchStartHeadUp ?: normalize(frame.headUp)
                val delta = Vec3(
                    x = currentPos.x - startPos.x,
                    y = currentPos.y - startPos.y,
                    z = currentPos.z - startPos.z,
                )
                val downwardDelta = -dot(delta, up)
                if (downwardDelta > flickDownThresholdM) {
                    pinchConsumedByFlick = true
                    updateUiState()
                    return if (currentSlot.hand == HandSide.RIGHT) {
                        KeyAction.Space
                    } else {
                        KeyAction.Backspace
                    }
                }
            }

            updateUiState()
            return null
        }

        // Priority 3: Detect Start of a New Fingertip Pinch (closest fingertip across both hands)
        var bestSlot: FingerSlot? = null
        var bestDist = Float.POSITIVE_INFINITY
        var bestMidpoint: Vec3? = null

        for (slot in SEARCH_ORDER) {
            val hand = handFor(frame, slot.hand) ?: continue
            val fingerTip = hand.fingerTips[slot.finger] ?: continue
            val dist = distance(hand.thumbTip, fingerTip)
            if (dist < bestDist) {
                bestDist = dist
                bestSlot = slot
                bestMidpoint = midpoint(hand.thumbTip, fingerTip)
            }
        }

        if (bestSlot != null && bestDist < pinchStartDistanceM) {
            activePinch = bestSlot
            pinchStartPos = bestMidpoint
            pinchStartHeadUp = normalize(frame.headUp)
            pinchConsumedByFlick = false
        }

        updateUiState()
        return null
    }

    fun reset() {
        thumbsTouching = false
        clearPinchState()
        updateUiState()
    }

    private fun clearPinchState() {
        activePinch = null
        pinchStartPos = null
        pinchStartHeadUp = null
        pinchConsumedByFlick = false
    }

    private fun updateUiState() {
        uiState = GestureUiState(
            activePinch = activePinch,
            thumbsTouching = thumbsTouching,
        )
    }

    private fun handFor(frame: BothHandsFrame, side: HandSide): HandPose? =
        if (side == HandSide.LEFT) frame.left else frame.right

    companion object {
        const val PINCH_START_DISTANCE_M = 0.020f
        const val PINCH_RELEASE_DISTANCE_M = 0.030f
        const val THUMB_TAP_START_DISTANCE_M = 0.022f
        const val THUMB_TAP_RELEASE_DISTANCE_M = 0.035f
        const val FLICK_DOWN_THRESHOLD_M = 0.025f

        private val SEARCH_ORDER: List<FingerSlot> = listOf(
            FingerSlot(HandSide.RIGHT, Finger.INDEX),
            FingerSlot(HandSide.LEFT, Finger.INDEX),
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE),
            FingerSlot(HandSide.LEFT, Finger.MIDDLE),
            FingerSlot(HandSide.RIGHT, Finger.RING),
            FingerSlot(HandSide.LEFT, Finger.RING),
            FingerSlot(HandSide.RIGHT, Finger.PINKY),
            FingerSlot(HandSide.LEFT, Finger.PINKY),
        )

        private fun distance(a: Vec3, b: Vec3): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dz = a.z - b.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        private fun midpoint(a: Vec3, b: Vec3): Vec3 = Vec3(
            x = (a.x + b.x) * 0.5f,
            y = (a.y + b.y) * 0.5f,
            z = (a.z + b.z) * 0.5f,
        )

        private fun normalize(v: Vec3): Vec3 {
            val len = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)
            return if (len > 1e-6f) {
                Vec3(v.x / len, v.y / len, v.z / len)
            } else {
                Vec3(0f, 1f, 0f)
            }
        }

        private fun dot(a: Vec3, b: Vec3): Float =
            a.x * b.x + a.y * b.y + a.z * b.z
    }
}
