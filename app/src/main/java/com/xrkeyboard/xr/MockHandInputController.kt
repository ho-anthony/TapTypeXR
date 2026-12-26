package com.xrkeyboard.xr

import android.view.KeyEvent
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Debug and emulator controller that synthesizes physically realistic 3D [BothHandsFrame]
 * sequences to drive [com.xrkeyboard.domain.gesture.PinchGestureStateMachine] without an
 * Android XR headset.
 *
 * Commands are serialized through an unbounded [Channel] so rapid taps or hardware keyboard
 * shortcuts complete each pinch/flick/release trajectory cleanly without overlapping.
 */
class MockHandInputController(
    private val scope: CoroutineScope,
    var onToggleFallbackQwerty: (() -> Unit)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    private sealed interface GestureCommand {
        data class FingertipPinch(val slot: FingerSlot) : GestureCommand
        data object ThumbTap : GestureCommand
        data class IndexFlickDown(val hand: HandSide) : GestureCommand
        data object ResetPose : GestureCommand
    }

    private val commandQueue = Channel<GestureCommand>(Channel.UNLIMITED)

    private val _frames = MutableStateFlow(createNeutralFrame())
    val frames: StateFlow<BothHandsFrame> = _frames.asStateFlow()

    init {
        scope.launch {
            for (command in commandQueue) {
                when (command) {
                    is GestureCommand.FingertipPinch -> executeFingertipPinch(command.slot)
                    is GestureCommand.ThumbTap -> executeThumbTap()
                    is GestureCommand.IndexFlickDown -> executeIndexFlickDown(command.hand)
                    is GestureCommand.ResetPose -> emitFrame(createNeutralFrame())
                }
            }
        }
    }

    /**
     * Simulates pinching [slot] (`0.012m` from same-hand thumb tip), holding >= 50 ms so entry
     * debounce passes cleanly, then releasing (`>= 0.065m`) back to neutral.
     */
    fun simulateFingertipPinch(slot: FingerSlot) {
        commandQueue.trySend(GestureCommand.FingertipPinch(slot))
    }

    /**
     * Simulates bringing both thumb tips together (`0.012m`), holding >= 50 ms, then separating
     * (`0.150m >= 0.065m`) back to neutral.
     */
    fun simulateThumbTap() {
        commandQueue.trySend(GestureCommand.ThumbTap)
    }

    /**
     * Simulates pinching the index finger on [hand], holding >= 50 ms so debounce latches,
     * flicking downward (`0.060m` strictly along world gravity-up `(0, 1, 0)`), then releasing
     * (`>= 0.065m`) back to neutral (Right = Space, Left = Backspace).
     */
    fun simulateIndexFlickDown(hand: HandSide) {
        commandQueue.trySend(GestureCommand.IndexFlickDown(hand))
    }

    /**
     * Immediately queues a return of both hands to comfortable neutral typing poses.
     */
    fun resetPose() {
        commandQueue.trySend(GestureCommand.ResetPose)
    }

    /**
     * Handles hardware keyboard shortcuts for quick emulator testing:
     * - `1`..`8`: pinch visual left-to-right finger slots (L-Pinky .. R-Pinky)
     * - `Space`: Right-index downward flick (Space)
     * - `Backspace` (`KEYCODE_DEL`): Left-index downward flick (Backspace)
     * - `Enter`: Thumb-to-thumb tap (CompleteWord)
     * - `Tab`: Toggle compact QWERTY fallback panel
     */
    fun handleHardwareKeyDown(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_1 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[0]); true
            }
            KeyEvent.KEYCODE_2 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[1]); true
            }
            KeyEvent.KEYCODE_3 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[2]); true
            }
            KeyEvent.KEYCODE_4 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[3]); true
            }
            KeyEvent.KEYCODE_5 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[4]); true
            }
            KeyEvent.KEYCODE_6 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[5]); true
            }
            KeyEvent.KEYCODE_7 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[6]); true
            }
            KeyEvent.KEYCODE_8 -> {
                simulateFingertipPinch(VISUAL_FINGER_ORDER[7]); true
            }
            KeyEvent.KEYCODE_SPACE -> {
                simulateIndexFlickDown(HandSide.RIGHT); true
            }
            KeyEvent.KEYCODE_DEL -> {
                simulateIndexFlickDown(HandSide.LEFT); true
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                simulateThumbTap(); true
            }
            KeyEvent.KEYCODE_TAB -> {
                onToggleFallbackQwerty?.invoke(); true
            }
            else -> false
        }
    }

    private suspend fun executeFingertipPinch(slot: FingerSlot) {
        val neutral = createNeutralFrame()
        emitFrame(neutral)
        delay(FRAME_INTERVAL_MS)

        // Move the target fingertip to 1.2 cm from its same-hand thumb tip (well below Strict 1.8 cm).
        val pinchedFrame = neutral.withModifiedHand(slot.hand) { hand ->
            val targetPos = Vec3(
                x = hand.thumbTip.x,
                y = hand.thumbTip.y + PINCH_CONTACT_OFFSET_M,
                z = hand.thumbTip.z,
            )
            hand.copy(
                fingerTips = hand.fingerTips + (slot.finger to targetPos),
            )
        }

        // Hold >= 60 ms across multiple frames so gesture entry debounce and UI glow both register.
        repeat(PINCH_HOLD_FRAMES) {
            emitFrame(pinchedFrame)
            delay(HOLD_STEP_MS)
        }

        // Release (> 6.5 cm separation) back to neutral.
        emitFrame(createNeutralFrame())
        delay(POST_RELEASE_COOLDOWN_MS)
    }

    private suspend fun executeThumbTap() {
        val neutral = createNeutralFrame()
        emitFrame(neutral)
        delay(FRAME_INTERVAL_MS)

        // Bring both thumb tips within 1.2 cm (well below all sensitivity levels) while fingers stay spread.
        val leftThumbMeet = Vec3(-THUMB_MEET_HALF_GAP_M, NEUTRAL_THUMB_Y, NEUTRAL_THUMB_Z)
        val rightThumbMeet = Vec3(THUMB_MEET_HALF_GAP_M, NEUTRAL_THUMB_Y, NEUTRAL_THUMB_Z)

        val touchingFrame = neutral.copy(
            left = neutral.left?.copy(thumbTip = leftThumbMeet),
            right = neutral.right?.copy(thumbTip = rightThumbMeet),
        )

        repeat(THUMB_HOLD_FRAMES) {
            emitFrame(touchingFrame)
            delay(HOLD_STEP_MS)
        }

        // Separate thumbs to 15 cm (> 6.5 cm release threshold).
        emitFrame(createNeutralFrame())
        delay(POST_RELEASE_COOLDOWN_MS)
    }

    private suspend fun executeIndexFlickDown(hand: HandSide) {
        val neutral = createNeutralFrame()
        emitFrame(neutral)
        delay(FRAME_INTERVAL_MS)

        val baseHand = if (hand == HandSide.LEFT) neutral.left!! else neutral.right!!
        val startThumb = baseHand.thumbTip

        // Step 1: Pinch index finger at starting height (distance = 1.2 cm) and hold >= 56 ms
        // so entry debounce latches before downward travel begins.
        val initialPinch = neutral.withModifiedHand(hand) { h ->
            val pinchedIndex = Vec3(startThumb.x, startThumb.y + PINCH_CONTACT_OFFSET_M, startThumb.z)
            h.copy(fingerTips = h.fingerTips + (Finger.INDEX to pinchedIndex))
        }
        repeat(FLICK_INITIAL_HOLD_FRAMES) {
            emitFrame(initialPinch)
            delay(FLICK_STEP_MS)
        }

        // Step 2: Flick pinched thumb + index strictly downward along world gravity-up (0, 1, 0)
        // by 6.0 cm (cleanly exceeds 4.5 cm threshold with zero lateral drift).
        val flickOffsets = floatArrayOf(0.020f, 0.042f, FLICK_DROP_DISTANCE_M)
        for (dropMeters in flickOffsets) {
            val flicked = neutral.withModifiedHand(hand) { h ->
                val movedThumb = Vec3(startThumb.x, startThumb.y - dropMeters, startThumb.z)
                val movedIndex = Vec3(
                    startThumb.x,
                    startThumb.y - dropMeters + PINCH_CONTACT_OFFSET_M,
                    startThumb.z,
                )
                h.copy(
                    thumbTip = movedThumb,
                    fingerTips = h.fingerTips + (Finger.INDEX to movedIndex),
                )
            }
            emitFrame(flicked)
            delay(FLICK_STEP_MS)
        }

        // Step 3: Release index pinch at the bottom of the flick (>= 6.5 cm separation) before resetting.
        val releasedAtBottom = neutral.withModifiedHand(hand) { h ->
            val bottomThumb = Vec3(startThumb.x, startThumb.y - FLICK_DROP_DISTANCE_M, startThumb.z)
            val releasedIndex = Vec3(
                startThumb.x,
                bottomThumb.y + RELEASE_SEPARATION_M,
                startThumb.z,
            )
            h.copy(
                thumbTip = bottomThumb,
                fingerTips = h.fingerTips + (Finger.INDEX to releasedIndex),
            )
        }
        emitFrame(releasedAtBottom)
        delay(FLICK_STEP_MS)

        // Step 4: Return smoothly to neutral typing pose.
        emitFrame(createNeutralFrame())
        delay(POST_RELEASE_COOLDOWN_MS)
    }

    private fun emitFrame(frame: BothHandsFrame) {
        _frames.value = frame.copy(timestampMs = clockMs())
    }

    private fun BothHandsFrame.withModifiedHand(
        side: HandSide,
        transform: (HandPose) -> HandPose,
    ): BothHandsFrame {
        return when (side) {
            HandSide.LEFT -> copy(left = left?.let(transform))
            HandSide.RIGHT -> copy(right = right?.let(transform))
        }
    }

    private fun createNeutralFrame(): BothHandsFrame {
        return BothHandsFrame(
            timestampMs = clockMs(),
            left = HandPose(
                side = HandSide.LEFT,
                thumbTip = Vec3(-NEUTRAL_THUMB_X, NEUTRAL_THUMB_Y, NEUTRAL_THUMB_Z),
                fingerTips = mapOf(
                    Finger.PINKY to Vec3(-0.220f, -0.140f, -0.420f),
                    Finger.RING to Vec3(-0.180f, -0.110f, -0.430f),
                    Finger.MIDDLE to Vec3(-0.140f, -0.098f, -0.440f),
                    Finger.INDEX to Vec3(-0.100f, -0.118f, -0.430f),
                ),
            ),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(NEUTRAL_THUMB_X, NEUTRAL_THUMB_Y, NEUTRAL_THUMB_Z),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.100f, -0.118f, -0.430f),
                    Finger.MIDDLE to Vec3(0.140f, -0.098f, -0.440f),
                    Finger.RING to Vec3(0.180f, -0.110f, -0.430f),
                    Finger.PINKY to Vec3(0.220f, -0.140f, -0.420f),
                ),
            ),
            headForward = HandTrackingRepository.DEFAULT_HEAD_FORWARD,
            headUp = HandTrackingRepository.DEFAULT_HEAD_UP,
        )
    }

    companion object {
        private const val NEUTRAL_THUMB_X = 0.075f
        private const val NEUTRAL_THUMB_Y = -0.190f
        private const val NEUTRAL_THUMB_Z = -0.400f
        internal const val PINCH_CONTACT_OFFSET_M = 0.012f
        internal const val RELEASE_SEPARATION_M = 0.065f
        internal const val FLICK_DROP_DISTANCE_M = 0.060f
        private const val THUMB_MEET_HALF_GAP_M = 0.006f

        private const val FRAME_INTERVAL_MS = 16L
        private const val HOLD_STEP_MS = 30L
        private const val FLICK_STEP_MS = 28L
        private const val POST_RELEASE_COOLDOWN_MS = 28L
        private const val PINCH_HOLD_FRAMES = 3
        private const val THUMB_HOLD_FRAMES = 3
        private const val FLICK_INITIAL_HOLD_FRAMES = 3

        /**
         * Left-to-right visual ordering of the 8 fingertips matching the spatial HUD and keys 1-8.
         */
        val VISUAL_FINGER_ORDER: List<FingerSlot> = listOf(
            FingerSlot(HandSide.LEFT, Finger.PINKY),
            FingerSlot(HandSide.LEFT, Finger.RING),
            FingerSlot(HandSide.LEFT, Finger.MIDDLE),
            FingerSlot(HandSide.LEFT, Finger.INDEX),
            FingerSlot(HandSide.RIGHT, Finger.INDEX),
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE),
            FingerSlot(HandSide.RIGHT, Finger.RING),
            FingerSlot(HandSide.RIGHT, Finger.PINKY),
        )
    }
}
