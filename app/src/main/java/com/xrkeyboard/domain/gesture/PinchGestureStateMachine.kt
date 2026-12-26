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
 * 2. Index Pinch + Flick Down: while either index pinch is held, downward motion along world
 *    gravity-up `Vec3(0, 1, 0)` reaching [flickDownThresholdM] and dominating lateral movement
 *    (`downward > 1.2f * lateral`) immediately emits [KeyAction.Space] (right index) or
 *    [KeyAction.Backspace] (left index) and consumes the pinch so releasing it does not also emit
 *    [KeyAction.CharInput].
 * 3. Fingertip Pinch-and-Release: tracks each hand independently for smooth two-handed rollover,
 *    rejects closed fists (3+ fingertips within [pinchStartDistanceM]), debounces entry over
 *    [pinchDebounceMs] (or 2 consecutive frames when timestamps are identical/close), tolerates
 *    brief self-occlusion dropouts up to [occlusionGraceMs], locks the mapped character on pinch
 *    latch, and emits [KeyAction.CharInput] when released above [pinchReleaseDistanceM].
 */
class PinchGestureStateMachine(
    private val pinchStartDistanceM: Float = PINCH_START_DISTANCE_M,
    private val pinchReleaseDistanceM: Float = PINCH_RELEASE_DISTANCE_M,
    private val thumbTapStartDistanceM: Float = THUMB_TAP_START_DISTANCE_M,
    private val thumbTapReleaseDistanceM: Float = THUMB_TAP_RELEASE_DISTANCE_M,
    private val flickDownThresholdM: Float = FLICK_DOWN_THRESHOLD_M,
    private val pinchDebounceMs: Long = DEFAULT_PINCH_DEBOUNCE_MS,
    private val occlusionGraceMs: Long = DEFAULT_OCCLUSION_GRACE_MS,
) {

    var uiState: GestureUiState = GestureUiState(activePinch = null, thumbsTouching = false)
        private set

    private var thumbsTouching: Boolean = false
    private var thumbLastValidTimestampMs: Long = 0L
    private var thumbOcclusionMissingFrames: Int = 0

    private var pendingThumbTap: Boolean = false
    private var pendingThumbStartMs: Long = 0L
    private var pendingThumbLastTimestampMs: Long = 0L
    private var pendingThumbFrames: Int = 0

    private val leftState = HandPinchState()
    private val rightState = HandPinchState()
    private var nextLatchOrder: Long = 1L

    private val pendingActions = ArrayDeque<KeyAction>()

    private class HandPinchState {
        var activeSlot: FingerSlot? = null
        var lockedChar: Char? = null
        var startPos: Vec3? = null
        var consumedByFlick: Boolean = false
        var latchedOrder: Long = 0L
        var lastValidTimestampMs: Long = 0L
        var occlusionMissingFrames: Int = 0

        var pendingSlot: FingerSlot? = null
        var pendingStartMs: Long = 0L
        var pendingLastTimestampMs: Long = 0L
        var pendingLastPos: Vec3? = null
        var pendingFrames: Int = 0

        fun clearActive() {
            activeSlot = null
            lockedChar = null
            startPos = null
            consumedByFlick = false
            latchedOrder = 0L
            lastValidTimestampMs = 0L
            occlusionMissingFrames = 0
        }

        fun clearPending() {
            pendingSlot = null
            pendingStartMs = 0L
            pendingLastTimestampMs = 0L
            pendingLastPos = null
            pendingFrames = 0
        }

        fun clearAll() {
            clearActive()
            clearPending()
        }
    }

    fun processFrame(
        frame: BothHandsFrame,
        fingerLetters: Map<FingerSlot, Char>,
    ): KeyAction? {
        // Priority 1: Active Thumb-to-Thumb Tap
        if (thumbsTouching) {
            val left = frame.left
            val right = frame.right
            if (left == null || right == null) {
                if (occlusionGraceMs <= 0L) {
                    reset()
                    return null
                }
                thumbOcclusionMissingFrames++
                if (isOcclusionExpired(frame.timestampMs, thumbLastValidTimestampMs, thumbOcclusionMissingFrames)) {
                    reset()
                    return null
                }
                updateUiState()
                return pendingActions.removeFirstOrNull()
            }

            thumbLastValidTimestampMs = frame.timestampMs
            thumbOcclusionMissingFrames = 0
            val thumbDist = distance(left.thumbTip, right.thumbTip)
            if (thumbDist > thumbTapReleaseDistanceM) {
                thumbsTouching = false
                clearThumbPending()
                clearAllPinches()
                updateUiState()
                return emitOrQueue(KeyAction.CompleteWord)
            }
            // Still touching (or within hysteresis band): suppress all fingertip pinches.
            updateUiState()
            return pendingActions.removeFirstOrNull()
        }

        // Priority 1b: Detect Start of Thumb-to-Thumb Tap (with entry debounce)
        val leftHand = frame.left
        val rightHand = frame.right
        if (leftHand != null && rightHand != null) {
            val thumbDist = distance(leftHand.thumbTip, rightHand.thumbTip)
            if (thumbDist < thumbTapStartDistanceM) {
                if (pinchDebounceMs <= 0L) {
                    latchThumbTap(frame.timestampMs)
                    updateUiState()
                    return pendingActions.removeFirstOrNull()
                }
                if (!pendingThumbTap) {
                    pendingThumbTap = true
                    pendingThumbStartMs = frame.timestampMs
                    pendingThumbLastTimestampMs = frame.timestampMs
                    pendingThumbFrames = 1
                } else {
                    val frameDt = frame.timestampMs - pendingThumbLastTimestampMs
                    val elapsedMs = frame.timestampMs - pendingThumbStartMs
                    pendingThumbFrames++
                    if (isDebounceSatisfied(elapsedMs, frameDt, pendingThumbFrames)) {
                        latchThumbTap(frame.timestampMs)
                        updateUiState()
                        return pendingActions.removeFirstOrNull()
                    }
                    pendingThumbLastTimestampMs = frame.timestampMs
                }
                // Hold fingertip transitions while thumbs are actively converging on contact.
                updateUiState()
                return pendingActions.removeFirstOrNull()
            } else {
                clearThumbPending()
            }
        } else {
            clearThumbPending()
        }

        // Priority 2 & 3: Independent per-hand pinch lifecycle for smooth two-handed rollover.
        // When both hands hold active pinches, process the earlier-latched hand first so
        // simultaneous releases preserve natural chronological typing order.
        val processLeftFirst = leftState.activeSlot != null &&
            rightState.activeSlot != null &&
            leftState.latchedOrder < rightState.latchedOrder

        if (processLeftFirst) {
            processHand(HandSide.LEFT, leftState, leftHand, frame.timestampMs, fingerLetters)
                ?.let { pendingActions.addLast(it) }
            processHand(HandSide.RIGHT, rightState, rightHand, frame.timestampMs, fingerLetters)
                ?.let { pendingActions.addLast(it) }
        } else {
            processHand(HandSide.RIGHT, rightState, rightHand, frame.timestampMs, fingerLetters)
                ?.let { pendingActions.addLast(it) }
            processHand(HandSide.LEFT, leftState, leftHand, frame.timestampMs, fingerLetters)
                ?.let { pendingActions.addLast(it) }
        }

        updateUiState()
        return pendingActions.removeFirstOrNull()
    }

    fun reset() {
        thumbsTouching = false
        thumbLastValidTimestampMs = 0L
        thumbOcclusionMissingFrames = 0
        clearThumbPending()
        clearAllPinches()
        pendingActions.clear()
        updateUiState()
    }

    private fun processHand(
        side: HandSide,
        state: HandPinchState,
        hand: HandPose?,
        timestampMs: Long,
        fingerLetters: Map<FingerSlot, Char>,
    ): KeyAction? {
        val currentSlot = state.activeSlot
        if (currentSlot != null) {
            val fingerTip = hand?.fingerTips?.get(currentSlot.finger)
            if (hand == null || fingerTip == null) {
                if (occlusionGraceMs <= 0L) {
                    state.clearAll()
                    return null
                }
                state.occlusionMissingFrames++
                if (isOcclusionExpired(timestampMs, state.lastValidTimestampMs, state.occlusionMissingFrames)) {
                    state.clearAll()
                }
                return null
            }

            state.lastValidTimestampMs = timestampMs
            state.occlusionMissingFrames = 0

            val pinchDist = distance(hand.thumbTip, fingerTip)
            if (pinchDist > pinchReleaseDistanceM) {
                val wasConsumed = state.consumedByFlick
                val lockedChar = state.lockedChar ?: fingerLetters[currentSlot]
                state.clearAll()
                return if (!wasConsumed && lockedChar != null) {
                    KeyAction.CharInput(lockedChar)
                } else {
                    null
                }
            }

            // Pinch is still held: check index flick-down against world gravity-up.
            if (!state.consumedByFlick && currentSlot.finger == Finger.INDEX) {
                val currentPos = midpoint(hand.thumbTip, fingerTip)
                val startPos = state.startPos ?: currentPos
                val delta = Vec3(
                    x = currentPos.x - startPos.x,
                    y = currentPos.y - startPos.y,
                    z = currentPos.z - startPos.z,
                )
                val downwardDelta = -dot(delta, WORLD_UP)
                val lateralDisplacement = sqrt(delta.x * delta.x + delta.z * delta.z)
                if (
                    downwardDelta >= flickDownThresholdM &&
                    downwardDelta > FLICK_DOWN_DOMINANCE_RATIO * lateralDisplacement
                ) {
                    state.consumedByFlick = true
                    return if (side == HandSide.RIGHT) {
                        KeyAction.Space
                    } else {
                        KeyAction.Backspace
                    }
                }
            }

            return null
        }

        // No active pinch on this hand: check for new pinch candidate.
        if (hand == null || isClosedFist(hand)) {
            state.clearPending()
            return null
        }

        var bestFinger: Finger? = null
        var bestDist = Float.POSITIVE_INFINITY
        var bestMidpoint: Vec3? = null

        for (finger in FINGER_SEARCH_ORDER) {
            val fingerTip = hand.fingerTips[finger] ?: continue
            val dist = distance(hand.thumbTip, fingerTip)
            if (dist < bestDist) {
                bestDist = dist
                bestFinger = finger
                bestMidpoint = midpoint(hand.thumbTip, fingerTip)
            }
        }

        if (bestFinger == null || bestDist >= pinchStartDistanceM || bestMidpoint == null) {
            state.clearPending()
            return null
        }

        val candidateSlot = FingerSlot(side, bestFinger)
        if (pinchDebounceMs <= 0L) {
            latchPinch(state, candidateSlot, bestMidpoint, timestampMs, fingerLetters)
            return null
        }

        if (state.pendingSlot != candidateSlot) {
            state.pendingSlot = candidateSlot
            state.pendingStartMs = timestampMs
            state.pendingLastTimestampMs = timestampMs
            state.pendingLastPos = bestMidpoint
            state.pendingFrames = 1
            return null
        }

        val frameDt = timestampMs - state.pendingLastTimestampMs
        val elapsedMs = timestampMs - state.pendingStartMs
        state.pendingFrames++

        if (isDebounceSatisfied(elapsedMs, frameDt, state.pendingFrames)) {
            val anchorPos = selectPinchStartPos(state.pendingLastPos, bestMidpoint)
            latchPinch(state, candidateSlot, anchorPos, timestampMs, fingerLetters)
        } else {
            state.pendingLastTimestampMs = timestampMs
            state.pendingLastPos = bestMidpoint
        }
        return null
    }

    private fun latchPinch(
        state: HandPinchState,
        slot: FingerSlot,
        startPos: Vec3,
        timestampMs: Long,
        fingerLetters: Map<FingerSlot, Char>,
    ) {
        state.clearPending()
        state.activeSlot = slot
        state.lockedChar = fingerLetters[slot]
        state.startPos = startPos
        state.consumedByFlick = false
        state.latchedOrder = nextLatchOrder++
        state.lastValidTimestampMs = timestampMs
        state.occlusionMissingFrames = 0
    }

    private fun latchThumbTap(timestampMs: Long) {
        thumbsTouching = true
        thumbLastValidTimestampMs = timestampMs
        thumbOcclusionMissingFrames = 0
        clearThumbPending()
        clearAllPinches()
    }

    private fun isDebounceSatisfied(elapsedMs: Long, frameDt: Long, consecutiveFrames: Int): Boolean {
        if (pinchDebounceMs <= 0L) return true
        if (consecutiveFrames < 2) return false
        return elapsedMs >= pinchDebounceMs || frameDt <= CLOSE_TIMESTAMP_DELTA_MS
    }

    private fun isOcclusionExpired(
        currentTimestampMs: Long,
        lastValidTimestampMs: Long,
        missingFrames: Int,
    ): Boolean {
        val elapsedSinceValid = currentTimestampMs - lastValidTimestampMs
        return if (elapsedSinceValid > 0L) {
            elapsedSinceValid > occlusionGraceMs
        } else {
            missingFrames * SYNTHETIC_FRAME_MS > occlusionGraceMs
        }
    }

    private fun isClosedFist(hand: HandPose): Boolean {
        var closeCount = 0
        for (tip in hand.fingerTips.values) {
            if (distance(hand.thumbTip, tip) < pinchStartDistanceM) {
                closeCount++
                if (closeCount >= CLOSED_FIST_FINGER_COUNT) return true
            }
        }
        return false
    }

    private fun selectPinchStartPos(prevPos: Vec3?, currentPos: Vec3): Vec3 {
        if (prevPos != null && (prevPos.y - currentPos.y) > FAST_FLICK_SETTLE_GUARD_M) {
            return prevPos
        }
        return currentPos
    }

    private fun emitOrQueue(action: KeyAction): KeyAction {
        pendingActions.addLast(action)
        return pendingActions.removeFirst()
    }

    private fun clearThumbPending() {
        pendingThumbTap = false
        pendingThumbStartMs = 0L
        pendingThumbLastTimestampMs = 0L
        pendingThumbFrames = 0
    }

    private fun clearAllPinches() {
        leftState.clearAll()
        rightState.clearAll()
    }

    private fun updateUiState() {
        val active = when {
            thumbsTouching -> null
            leftState.activeSlot != null && rightState.activeSlot != null ->
                if (rightState.latchedOrder >= leftState.latchedOrder) {
                    rightState.activeSlot
                } else {
                    leftState.activeSlot
                }
            rightState.activeSlot != null -> rightState.activeSlot
            leftState.activeSlot != null -> leftState.activeSlot
            else -> null
        }
        uiState = GestureUiState(
            activePinch = active,
            thumbsTouching = thumbsTouching,
        )
    }

    companion object {
        const val PINCH_START_DISTANCE_M = 0.026f
        const val PINCH_RELEASE_DISTANCE_M = 0.038f
        const val THUMB_TAP_START_DISTANCE_M = 0.030f
        const val THUMB_TAP_RELEASE_DISTANCE_M = 0.045f
        const val FLICK_DOWN_THRESHOLD_M = 0.045f
        const val DEFAULT_PINCH_DEBOUNCE_MS = 25L
        const val DEFAULT_OCCLUSION_GRACE_MS = 140L

        private const val FLICK_DOWN_DOMINANCE_RATIO = 1.2f
        private const val CLOSED_FIST_FINGER_COUNT = 3
        private const val CLOSE_TIMESTAMP_DELTA_MS = 2L
        private const val SYNTHETIC_FRAME_MS = 16L
        private const val FAST_FLICK_SETTLE_GUARD_M = 0.010f

        private val WORLD_UP = Vec3(0f, 1f, 0f)

        private val FINGER_SEARCH_ORDER: List<Finger> = listOf(
            Finger.INDEX,
            Finger.MIDDLE,
            Finger.RING,
            Finger.PINKY,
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

        private fun dot(a: Vec3, b: Vec3): Float =
            a.x * b.x + a.y * b.y + a.z * b.z
    }
}
