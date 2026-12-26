package com.xrkeyboard.domain.gesture

import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.Vec3
import com.xrkeyboard.ui.TapTypePreferences
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PinchGestureStateMachineTest {

    private val defaultLetters: Map<FingerSlot, Char> = mapOf(
        FingerSlot(HandSide.RIGHT, Finger.INDEX) to 'e',
        FingerSlot(HandSide.LEFT, Finger.INDEX) to 't',
        FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to 'a',
        FingerSlot(HandSide.LEFT, Finger.MIDDLE) to 'o',
        FingerSlot(HandSide.RIGHT, Finger.RING) to 'i',
        FingerSlot(HandSide.LEFT, Finger.RING) to 'n',
        FingerSlot(HandSide.RIGHT, Finger.PINKY) to 's',
        FingerSlot(HandSide.LEFT, Finger.PINKY) to 'h',
    )

    @Test
    fun `pinch hysteresis prevents double triggers between 2_6cm and 3_8cm`() {
        val sm = PinchGestureStateMachine()
        val rightMiddle = FingerSlot(HandSide.RIGHT, Finger.MIDDLE)

        // Start far apart (5.0cm): no pinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.050f, timestampMs = 0L), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Move into hysteresis band from outside (3.0cm, 3.5cm): still not pinched
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.030f, timestampMs = 16L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.035f, timestampMs = 32L), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Pinch below 2.6cm (2.2cm) across debounce window: lock activePinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.022f, timestampMs = 48L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.022f, timestampMs = 80L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Drift inside hysteresis band (3.0cm, 3.7cm, back to 2.0cm, back to 3.6cm): holds state, no emissions
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.030f, timestampMs = 96L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.037f, timestampMs = 112L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.020f, timestampMs = 128L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.036f, timestampMs = 144L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Release above 3.8cm (4.0cm): emits CharInput('a') once and clears activePinch
        val action = sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.040f, timestampMs = 160L), defaultLetters)
        assertEquals(KeyAction.CharInput('a'), action)
        assertNull(sm.uiState.activePinch)

        // Re-entering hysteresis band (3.0cm) does NOT re-trigger pinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.030f, timestampMs = 176L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.030f, timestampMs = 210L), defaultLetters))
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `entry debounce filters 1-frame jitter and supports instant mode when set to 0ms`() {
        val sm = PinchGestureStateMachine(pinchDebounceMs = 25L)
        val rightIndex = FingerSlot(HandSide.RIGHT, Finger.INDEX)

        // 1-frame noisy spike below threshold followed by open hand must NOT latch or emit
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 0L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.060f, timestampMs = 16L), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Persistent contact < 25ms does not latch yet, then latches once >= 25ms elapses
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 100L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 115L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 125L), defaultLetters))
        assertEquals(rightIndex, sm.uiState.activePinch)

        // Identical timestamps require 2 consecutive frames (rejects 1-frame jitter, latches on 2nd)
        sm.reset()
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 1L), defaultLetters))
        assertNull(sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 1L), defaultLetters))
        assertEquals(rightIndex, sm.uiState.activePinch)

        // pinchDebounceMs = 0L latches immediately on the first contact frame
        val instantSm = PinchGestureStateMachine(pinchDebounceMs = 0L)
        assertNull(instantSm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.018f, timestampMs = 0L), defaultLetters))
        assertEquals(rightIndex, instantSm.uiState.activePinch)
    }

    @Test
    fun `locked character on pinch start ignores mid-pinch prediction updates`() {
        val sm = PinchGestureStateMachine()
        val rightMiddle = FingerSlot(HandSide.RIGHT, Finger.MIDDLE)

        // Latch pinch while RIGHT/MIDDLE displays 'a'
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.018f, timestampMs = 0L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.018f, timestampMs = 30L), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Async prediction update swaps RIGHT/MIDDLE to 'z' mid-pinch
        val updatedLetters = defaultLetters + (rightMiddle to 'z')
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.025f, timestampMs = 46L), updatedLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Release must emit the locked 'a', NOT 'z'
        val action = sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.045f, timestampMs = 62L), updatedLetters)
        assertEquals(KeyAction.CharInput('a'), action)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `occlusion grace recovers keypress after 2 dropped null frames mid-pinch`() {
        val sm = PinchGestureStateMachine(occlusionGraceMs = 140L)
        val rightRing = FingerSlot(HandSide.RIGHT, Finger.RING)

        // Latch pinch on RIGHT/RING ('i')
        assertNull(sm.processFrame(frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 100L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 130L), defaultLetters))
        assertEquals(rightRing, sm.uiState.activePinch)

        // 2 consecutive optical self-occlusion frames where right hand drops to null (within 140ms)
        val nullFrame1 = frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 146L).copy(right = null)
        val nullFrame2 = frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 162L).copy(right = null)
        assertNull(sm.processFrame(nullFrame1, defaultLetters))
        assertEquals(rightRing, sm.uiState.activePinch)
        assertNull(sm.processFrame(nullFrame2, defaultLetters))
        assertEquals(rightRing, sm.uiState.activePinch)

        // Hand reappears released (> 3.8cm): still completes and emits 'i'
        val releasedAction = sm.processFrame(
            frameWithRightPinch(Finger.RING, distM = 0.045f, timestampMs = 178L),
            defaultLetters,
        )
        assertEquals(KeyAction.CharInput('i'), releasedAction)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `extended occlusion beyond grace period cancels active pinch without misfiring`() {
        val sm = PinchGestureStateMachine(occlusionGraceMs = 140L)
        val rightRing = FingerSlot(HandSide.RIGHT, Finger.RING)

        assertNull(sm.processFrame(frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 100L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 130L), defaultLetters))
        assertEquals(rightRing, sm.uiState.activePinch)

        // Dropout lasting 160ms (> 140ms grace): cleanly cancels active pinch
        val expiredNullFrame = frameWithRightPinch(Finger.RING, distM = 0.020f, timestampMs = 290L).copy(right = null)
        assertNull(sm.processFrame(expiredNullFrame, defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Reappearing open hand does NOT misfire
        assertNull(sm.processFrame(frameWithRightPinch(Finger.RING, distM = 0.060f, timestampMs = 310L), defaultLetters))
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `closed fist or curled resting hand with 3 or more close fingertips is rejected`() {
        val sm = PinchGestureStateMachine()
        val thumb = Vec3(0.20f, 0f, 0f)

        // 3 fingertips within 2.6cm of thumb -> treated as closed fist, must NOT latch
        val threeFingerFist = BothHandsFrame(
            timestampMs = 0L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = thumb,
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(thumb.x, thumb.y + 0.015f, thumb.z),
                    Finger.MIDDLE to Vec3(thumb.x, thumb.y + 0.018f, thumb.z),
                    Finger.RING to Vec3(thumb.x, thumb.y + 0.020f, thumb.z),
                    Finger.PINKY to Vec3(thumb.x, thumb.y + 0.060f, thumb.z),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )

        assertNull(sm.processFrame(threeFingerFist, defaultLetters))
        assertNull(sm.processFrame(threeFingerFist.copy(timestampMs = 30L), defaultLetters))
        assertNull(sm.processFrame(threeFingerFist.copy(timestampMs = 60L), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Opening the fist emits nothing
        val openFrame = threeFingerFist.copy(
            timestampMs = 90L,
            right = openHand(HandSide.RIGHT, thumbTip = thumb),
        )
        assertNull(sm.processFrame(openFrame, defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Only 2 close fingers (e.g., pinching pinky while adjacent ring is slightly close) STILL works
        val pinkyWithCloseRing = BothHandsFrame(
            timestampMs = 120L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = thumb,
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(thumb.x, thumb.y + 0.060f, thumb.z),
                    Finger.MIDDLE to Vec3(thumb.x, thumb.y + 0.060f, thumb.z),
                    Finger.RING to Vec3(thumb.x, thumb.y + 0.023f, thumb.z),
                    Finger.PINKY to Vec3(thumb.x, thumb.y + 0.012f, thumb.z),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(pinkyWithCloseRing, defaultLetters))
        assertNull(sm.processFrame(pinkyWithCloseRing.copy(timestampMs = 150L), defaultLetters))
        assertEquals(FingerSlot(HandSide.RIGHT, Finger.PINKY), sm.uiState.activePinch)
        assertEquals(
            KeyAction.CharInput('s'),
            sm.processFrame(openFrame.copy(timestampMs = 180L), defaultLetters),
        )
    }

    @Test
    fun `thumb-to-thumb tap triggers CompleteWord with priority over active fingertip pinches`() {
        val sm = PinchGestureStateMachine()

        // First latch an active fingertip pinch on RIGHT/INDEX
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.015f, timestampMs = 0L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.015f, timestampMs = 30L), defaultLetters))
        assertEquals(FingerSlot(HandSide.RIGHT, Finger.INDEX), sm.uiState.activePinch)

        // Thumbs touch (< 3.0cm -> 2.4cm) even while fingertips happen to be close (< 2.6cm)
        val thumbsCloseWithCloseFingers = BothHandsFrame(
            timestampMs = 100L,
            left = HandPose(
                side = HandSide.LEFT,
                thumbTip = Vec3(-0.012f, 0f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(-0.012f, 0.014f, 0f),
                    Finger.MIDDLE to Vec3(-0.012f, 0.060f, 0f),
                    Finger.RING to Vec3(-0.012f, 0.060f, 0f),
                    Finger.PINKY to Vec3(-0.012f, 0.060f, 0f),
                ),
            ),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.012f, 0f, 0f), // 2.4cm between thumbs
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.012f, 0.014f, 0f),
                    Finger.MIDDLE to Vec3(0.012f, 0.060f, 0f),
                    Finger.RING to Vec3(0.012f, 0.060f, 0f),
                    Finger.PINKY to Vec3(0.012f, 0.060f, 0f),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )

        // Debounce thumb touch across 2 frames (>= 25ms): must clear activePinch without emitting CharInput
        assertNull(sm.processFrame(thumbsCloseWithCloseFingers, defaultLetters))
        assertNull(sm.processFrame(thumbsCloseWithCloseFingers.copy(timestampMs = 130L), defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)

        // Thumbs remain in hysteresis band (3.8cm) while fingertips pull far apart (6cm): still ignored
        val thumbsHysteresisFingersOpen = BothHandsFrame(
            timestampMs = 150L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.019f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.019f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(thumbsHysteresisFingersOpen, defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)

        // Thumbs separate (> 4.5cm -> 5.0cm): emits CompleteWord and clears thumbsTouching
        val thumbsReleased = BothHandsFrame(
            timestampMs = 170L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.025f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.025f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        val action = sm.processFrame(thumbsReleased, defaultLetters)
        assertEquals(KeyAction.CompleteWord, action)
        assertFalse(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `thumb tap survives brief occlusion and resets cleanly after prolonged dropout`() {
        val sm = PinchGestureStateMachine(occlusionGraceMs = 140L)

        val thumbsTouchingFrame = BothHandsFrame(
            timestampMs = 10L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.010f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.010f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(thumbsTouchingFrame, defaultLetters))
        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 40L), defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)

        // 2 brief occluded frames (56ms, 72ms -> 32ms elapsed <= 140ms): hold thumbsTouching
        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 56L, left = null), defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)
        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 72L, left = null), defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)

        // Recover with separated thumbs (> 4.5cm): emits CompleteWord
        val releasedFrame = BothHandsFrame(
            timestampMs = 88L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.030f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.030f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertEquals(KeyAction.CompleteWord, sm.processFrame(releasedFrame, defaultLetters))
        assertFalse(sm.uiState.thumbsTouching)

        // Now start a second thumb tap and lose tracking beyond 140ms: resets cleanly without misfiring
        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 200L), defaultLetters))
        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 230L), defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)

        assertNull(sm.processFrame(thumbsTouchingFrame.copy(timestampMs = 400L, left = null), defaultLetters))
        assertFalse(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `right index pinch flick-down triggers Space without emitting CharInput on release`() {
        val sm = PinchGestureStateMachine()
        val rightIndex = FingerSlot(HandSide.RIGHT, Finger.INDEX)

        // Start pinch at y = 0.0 across debounce
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.015f, timestampMs = 0L),
                defaultLetters,
            ),
        )
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.015f, timestampMs = 30L),
                defaultLetters,
            ),
        )
        assertEquals(rightIndex, sm.uiState.activePinch)

        // Modest downward drift (3.0cm < 4.5cm threshold): no Space yet
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.030f, pinchDistM = 0.016f, timestampMs = 50L),
                defaultLetters,
            ),
        )

        // Deliberate downward flick past 4.5cm (-5.0cm, slight lateral 1.5cm -> 5.0 > 1.2 * 1.5): emits Space
        val flickAction = sm.processFrame(
            frameWithIndexPinch(
                HandSide.RIGHT,
                baseY = -0.050f,
                baseX = 0.215f,
                pinchDistM = 0.016f,
                timestampMs = 70L,
            ),
            defaultLetters,
        )
        assertEquals(KeyAction.Space, flickAction)

        // Continuing downward while pinched does NOT emit a second Space
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.070f, pinchDistM = 0.020f, timestampMs = 90L),
                defaultLetters,
            ),
        )

        // Releasing (> 3.8cm) does NOT emit CharInput because pinch was consumed
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.070f, pinchDistM = 0.045f, timestampMs = 110L),
                defaultLetters,
            ),
        )
        assertNull(sm.uiState.activePinch)

        // Subsequent fresh pinch-and-release emits CharInput('e') normally
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.015f, timestampMs = 140L),
                defaultLetters,
            ),
        )
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.015f, timestampMs = 170L),
                defaultLetters,
            ),
        )
        val charAction = sm.processFrame(
            frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.045f, timestampMs = 200L),
            defaultLetters,
        )
        assertEquals(KeyAction.CharInput('e'), charAction)
    }

    @Test
    fun `normal firm index pinch while looking down does not false-trigger flick-down`() {
        val sm = PinchGestureStateMachine()
        // User looking down at hands (~45 deg): tilted headUp would falsely project +Z pull as downward
        val tiltedHeadUp = Vec3(0f, 0.707f, -0.707f)

        // Latch right-index pinch
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.RIGHT,
                    baseY = 0.0f,
                    baseZ = 0.0f,
                    pinchDistM = 0.015f,
                    headUp = tiltedHeadUp,
                    timestampMs = 0L,
                ),
                defaultLetters,
            ),
        )
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.RIGHT,
                    baseY = 0.0f,
                    baseZ = 0.0f,
                    pinchDistM = 0.015f,
                    headUp = tiltedHeadUp,
                    timestampMs = 30L,
                ),
                defaultLetters,
            ),
        )

        // Firm pinch pulls 6cm toward body (+Z) and drops 2.5cm (-Y): must NOT emit Space
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.RIGHT,
                    baseY = -0.025f,
                    baseZ = 0.060f,
                    pinchDistM = 0.018f,
                    headUp = tiltedHeadUp,
                    timestampMs = 60L,
                ),
                defaultLetters,
            ),
        )

        // Even a 5cm drop paired with 5cm lateral pull fails dominance ratio (5.0 <= 1.2 * 5.0): must NOT emit Space
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.RIGHT,
                    baseY = -0.050f,
                    baseZ = 0.050f,
                    pinchDistM = 0.018f,
                    headUp = tiltedHeadUp,
                    timestampMs = 80L,
                ),
                defaultLetters,
            ),
        )

        // Releasing emits the letter 'e' reliably
        val action = sm.processFrame(
            frameWithIndexPinch(
                side = HandSide.RIGHT,
                baseY = -0.050f,
                baseZ = 0.050f,
                pinchDistM = 0.045f,
                headUp = tiltedHeadUp,
                timestampMs = 100L,
            ),
            defaultLetters,
        )
        assertEquals(KeyAction.CharInput('e'), action)
    }

    @Test
    fun `left index pinch flick-down triggers Backspace using world gravity-up even when head is tilted`() {
        val sm = PinchGestureStateMachine()
        val leftIndex = FingerSlot(HandSide.LEFT, Finger.INDEX)
        val tiltedHeadUp = Vec3(0f, 0.707f, -0.707f)

        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.LEFT,
                    baseY = 0.0f,
                    pinchDistM = 0.015f,
                    headUp = tiltedHeadUp,
                    timestampMs = 0L,
                ),
                defaultLetters,
            ),
        )
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.LEFT,
                    baseY = 0.0f,
                    pinchDistM = 0.015f,
                    headUp = tiltedHeadUp,
                    timestampMs = 30L,
                ),
                defaultLetters,
            ),
        )
        assertEquals(leftIndex, sm.uiState.activePinch)

        // Deliberate downward flick by 5.0cm along world -Y: emits Backspace immediately
        val flickAction = sm.processFrame(
            frameWithIndexPinch(
                side = HandSide.LEFT,
                baseY = -0.050f,
                pinchDistM = 0.018f,
                headUp = tiltedHeadUp,
                timestampMs = 60L,
            ),
            defaultLetters,
        )
        assertEquals(KeyAction.Backspace, flickAction)

        // Release pinch (> 3.8cm): must NOT emit CharInput('t')
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.LEFT,
                    baseY = -0.050f,
                    pinchDistM = 0.048f,
                    headUp = tiltedHeadUp,
                    timestampMs = 90L,
                ),
                defaultLetters,
            ),
        )
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `non-index downward movement does not trigger Space or Backspace`() {
        val sm = PinchGestureStateMachine()

        val startFrame = BothHandsFrame(
            timestampMs = 0L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.20f, 0f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.20f, 0.06f, 0f),
                    Finger.MIDDLE to Vec3(0.20f, 0.06f, 0f),
                    Finger.RING to Vec3(0.20f, 0.015f, 0f),
                    Finger.PINKY to Vec3(0.20f, 0.06f, 0f),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(startFrame, defaultLetters))
        assertNull(sm.processFrame(startFrame.copy(timestampMs = 30L), defaultLetters))

        // Move down 6cm while pinched: should NOT emit Space
        val movedDownFrame = startFrame.copy(
            timestampMs = 60L,
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.20f, -0.06f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.20f, 0.00f, 0f),
                    Finger.MIDDLE to Vec3(0.20f, 0.00f, 0f),
                    Finger.RING to Vec3(0.20f, -0.045f, 0f),
                    Finger.PINKY to Vec3(0.20f, 0.00f, 0f),
                ),
            ),
        )
        assertNull(sm.processFrame(movedDownFrame, defaultLetters))

        // Release: emits CharInput('i')
        val releasedFrame = movedDownFrame.copy(
            timestampMs = 90L,
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.20f, -0.06f, 0f)),
        )
        assertEquals(KeyAction.CharInput('i'), sm.processFrame(releasedFrame, defaultLetters))
    }

    @Test
    fun `two-handed rollover smoothly tracks overlapping pinches across both hands`() {
        val sm = PinchGestureStateMachine()
        val leftIndex = FingerSlot(HandSide.LEFT, Finger.INDEX)
        val rightMiddle = FingerSlot(HandSide.RIGHT, Finger.MIDDLE)

        // 1. Left hand pinches 't'
        val leftPinched = frameWithBothHands(
            leftFinger = Finger.INDEX,
            leftDistM = 0.016f,
            rightFinger = null,
            rightDistM = 0.060f,
            timestampMs = 0L,
        )
        assertNull(sm.processFrame(leftPinched, defaultLetters))
        assertNull(sm.processFrame(leftPinched.copy(timestampMs = 30L), defaultLetters))
        assertEquals(leftIndex, sm.uiState.activePinch)

        // 2. While left is still pinched, right hand begins pinching 'a'
        val bothPinched = frameWithBothHands(
            leftFinger = Finger.INDEX,
            leftDistM = 0.020f,
            rightFinger = Finger.MIDDLE,
            rightDistM = 0.016f,
            timestampMs = 46L,
        )
        assertNull(sm.processFrame(bothPinched, defaultLetters))
        assertNull(sm.processFrame(bothPinched.copy(timestampMs = 76L), defaultLetters))
        // UI highlights the most recently latched pinch
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // 3. Left hand releases while right remains pinched -> emits 't', right stays active
        val leftReleasedRightHeld = frameWithBothHands(
            leftFinger = null,
            leftDistM = 0.060f,
            rightFinger = Finger.MIDDLE,
            rightDistM = 0.020f,
            timestampMs = 92L,
        )
        assertEquals(KeyAction.CharInput('t'), sm.processFrame(leftReleasedRightHeld, defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // 4. Right hand releases -> emits 'a' and clears activePinch
        val bothOpen = frameWithBothHands(
            leftFinger = null,
            leftDistM = 0.060f,
            rightFinger = null,
            rightDistM = 0.060f,
            timestampMs = 110L,
        )
        assertEquals(KeyAction.CharInput('a'), sm.processFrame(bothOpen, defaultLetters))
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `simultaneous two-hand release preserves both characters in latch order`() {
        val sm = PinchGestureStateMachine(pinchDebounceMs = 0L)

        // Latch left first ('t'), then right ('a')
        val leftOnly = frameWithBothHands(Finger.INDEX, 0.015f, null, 0.060f, timestampMs = 0L)
        assertNull(sm.processFrame(leftOnly, defaultLetters))
        val bothPinched = frameWithBothHands(Finger.INDEX, 0.015f, Finger.MIDDLE, 0.015f, timestampMs = 16L)
        assertNull(sm.processFrame(bothPinched, defaultLetters))

        // Both hands release on the exact same frame
        val bothOpen = frameWithBothHands(null, 0.060f, null, 0.060f, timestampMs = 32L)
        assertEquals(KeyAction.CharInput('t'), sm.processFrame(bothOpen, defaultLetters))
        assertEquals(KeyAction.CharInput('a'), sm.processFrame(bothOpen.copy(timestampMs = 48L), defaultLetters))
        assertNull(sm.processFrame(bothOpen.copy(timestampMs = 64L), defaultLetters))
    }

    @Test
    fun `reset clears active pinch and thumb touch state`() {
        val sm = PinchGestureStateMachine()
        assertNull(sm.processFrame(frameWithRightPinch(Finger.PINKY, distM = 0.015f, timestampMs = 0L), defaultLetters))
        assertNull(sm.processFrame(frameWithRightPinch(Finger.PINKY, distM = 0.015f, timestampMs = 30L), defaultLetters))
        assertEquals(FingerSlot(HandSide.RIGHT, Finger.PINKY), sm.uiState.activePinch)

        sm.reset()
        assertNull(sm.uiState.activePinch)
        assertFalse(sm.uiState.thumbsTouching)
    }

    @Test
    fun `TapTypePreferences thresholds match calibrated real-world XR distances`() {
        assertEquals(0.036f to 0.048f, TapTypePreferences.pinchThresholdsForLevel(1))
        assertEquals(0.031f to 0.043f, TapTypePreferences.pinchThresholdsForLevel(2))
        assertEquals(0.026f to 0.038f, TapTypePreferences.pinchThresholdsForLevel(3))
        assertEquals(0.022f to 0.034f, TapTypePreferences.pinchThresholdsForLevel(4))
        assertEquals(0.018f to 0.030f, TapTypePreferences.pinchThresholdsForLevel(5))
        // Clamping out-of-range levels
        assertEquals(0.036f to 0.048f, TapTypePreferences.pinchThresholdsForLevel(0))
        assertEquals(0.018f to 0.030f, TapTypePreferences.pinchThresholdsForLevel(99))

        assertEquals(0.038f to 0.053f, TapTypePreferences.thumbTapThresholdsForLevel(1))
        assertEquals(0.034f to 0.049f, TapTypePreferences.thumbTapThresholdsForLevel(2))
        assertEquals(0.030f to 0.045f, TapTypePreferences.thumbTapThresholdsForLevel(3))
        assertEquals(0.026f to 0.041f, TapTypePreferences.thumbTapThresholdsForLevel(4))
        assertEquals(0.022f to 0.037f, TapTypePreferences.thumbTapThresholdsForLevel(5))
        assertEquals(0.038f to 0.053f, TapTypePreferences.thumbTapThresholdsForLevel(-5))
        assertEquals(0.022f to 0.037f, TapTypePreferences.thumbTapThresholdsForLevel(10))
    }

    private fun openHand(side: HandSide, thumbTip: Vec3): HandPose = HandPose(
        side = side,
        thumbTip = thumbTip,
        fingerTips = mapOf(
            Finger.INDEX to Vec3(thumbTip.x, thumbTip.y + 0.06f, thumbTip.z),
            Finger.MIDDLE to Vec3(thumbTip.x, thumbTip.y + 0.06f, thumbTip.z),
            Finger.RING to Vec3(thumbTip.x, thumbTip.y + 0.06f, thumbTip.z),
            Finger.PINKY to Vec3(thumbTip.x, thumbTip.y + 0.06f, thumbTip.z),
        ),
    )

    private fun frameWithRightPinch(
        finger: Finger,
        distM: Float,
        timestampMs: Long = 1L,
    ): BothHandsFrame {
        val thumb = Vec3(0.20f, 0f, 0f)
        val tips = Finger.entries.associateWith { f ->
            val offset = if (f == finger) distM else 0.06f
            Vec3(thumb.x, thumb.y + offset, thumb.z)
        }
        return BothHandsFrame(
            timestampMs = timestampMs,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(side = HandSide.RIGHT, thumbTip = thumb, fingerTips = tips),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
    }

    private fun frameWithBothHands(
        leftFinger: Finger?,
        leftDistM: Float,
        rightFinger: Finger?,
        rightDistM: Float,
        timestampMs: Long,
    ): BothHandsFrame {
        val leftThumb = Vec3(-0.20f, 0f, 0f)
        val rightThumb = Vec3(0.20f, 0f, 0f)
        val leftTips = Finger.entries.associateWith { f ->
            val offset = if (f == leftFinger) leftDistM else 0.06f
            Vec3(leftThumb.x, leftThumb.y + offset, leftThumb.z)
        }
        val rightTips = Finger.entries.associateWith { f ->
            val offset = if (f == rightFinger) rightDistM else 0.06f
            Vec3(rightThumb.x, rightThumb.y + offset, rightThumb.z)
        }
        return BothHandsFrame(
            timestampMs = timestampMs,
            left = HandPose(side = HandSide.LEFT, thumbTip = leftThumb, fingerTips = leftTips),
            right = HandPose(side = HandSide.RIGHT, thumbTip = rightThumb, fingerTips = rightTips),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
    }

    private fun frameWithIndexPinch(
        side: HandSide,
        baseY: Float,
        pinchDistM: Float,
        baseX: Float = if (side == HandSide.RIGHT) 0.20f else -0.20f,
        baseZ: Float = 0f,
        headUp: Vec3 = Vec3(0f, 1f, 0f),
        timestampMs: Long = 1L,
    ): BothHandsFrame {
        val otherX = if (side == HandSide.RIGHT) -0.20f else 0.20f
        val thumb = Vec3(baseX, baseY, baseZ)
        val activeHand = HandPose(
            side = side,
            thumbTip = thumb,
            fingerTips = mapOf(
                Finger.INDEX to Vec3(baseX, baseY + pinchDistM, baseZ),
                Finger.MIDDLE to Vec3(baseX, baseY + 0.06f, baseZ),
                Finger.RING to Vec3(baseX, baseY + 0.06f, baseZ),
                Finger.PINKY to Vec3(baseX, baseY + 0.06f, baseZ),
            ),
        )
        val otherHand = openHand(
            side = if (side == HandSide.RIGHT) HandSide.LEFT else HandSide.RIGHT,
            thumbTip = Vec3(otherX, 0f, 0f),
        )
        return BothHandsFrame(
            timestampMs = timestampMs,
            left = if (side == HandSide.LEFT) activeHand else otherHand,
            right = if (side == HandSide.RIGHT) activeHand else otherHand,
            headForward = Vec3(0f, 0f, -1f),
            headUp = headUp,
        )
    }
}
