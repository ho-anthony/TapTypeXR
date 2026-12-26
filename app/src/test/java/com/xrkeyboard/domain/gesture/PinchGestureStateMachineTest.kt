package com.xrkeyboard.domain.gesture

import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.Vec3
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
    fun `pinch hysteresis prevents double triggers between 2cm and 3cm`() {
        val sm = PinchGestureStateMachine()
        val rightMiddle = FingerSlot(HandSide.RIGHT, Finger.MIDDLE)

        // Start far apart (5cm): no pinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.050f), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Move into hysteresis band from outside (2.5cm): still not pinched
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.025f), defaultLetters))
        assertNull(sm.uiState.activePinch)

        // Pinch below 2.0cm (1.5cm): lock activePinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.015f), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Drift inside hysteresis band (2.5cm, 2.9cm, back to 1.8cm, back to 2.6cm): holds state, no emissions
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.025f), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.029f), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.018f), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.026f), defaultLetters))
        assertEquals(rightMiddle, sm.uiState.activePinch)

        // Release above 3.0cm (3.2cm): emits CharInput('a') once and clears activePinch
        val action = sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.032f), defaultLetters)
        assertEquals(KeyAction.CharInput('a'), action)
        assertNull(sm.uiState.activePinch)

        // Re-entering hysteresis band (2.5cm) does NOT re-trigger pinch
        assertNull(sm.processFrame(frameWithRightPinch(Finger.MIDDLE, distM = 0.025f), defaultLetters))
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `thumb-to-thumb tap triggers CompleteWord without misfiring fingertip pinches`() {
        val sm = PinchGestureStateMachine()

        // First start an active fingertip pinch on RIGHT/INDEX
        assertNull(sm.processFrame(frameWithRightPinch(Finger.INDEX, distM = 0.012f), defaultLetters))
        assertEquals(FingerSlot(HandSide.RIGHT, Finger.INDEX), sm.uiState.activePinch)

        // Thumbs touch (< 2.2cm) even while fingertips happen to be close (< 2.0cm)
        val thumbsCloseWithCloseFingers = BothHandsFrame(
            timestampMs = 100L,
            left = HandPose(
                side = HandSide.LEFT,
                thumbTip = Vec3(-0.008f, 0f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(-0.008f, 0.010f, 0f), // 1.0cm from left thumb
                    Finger.MIDDLE to Vec3(-0.008f, 0.060f, 0f),
                    Finger.RING to Vec3(-0.008f, 0.060f, 0f),
                    Finger.PINKY to Vec3(-0.008f, 0.060f, 0f),
                ),
            ),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.008f, 0f, 0f), // 1.6cm between thumbs
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.008f, 0.010f, 0f), // 1.0cm from right thumb
                    Finger.MIDDLE to Vec3(0.008f, 0.060f, 0f),
                    Finger.RING to Vec3(0.008f, 0.060f, 0f),
                    Finger.PINKY to Vec3(0.008f, 0.060f, 0f),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )

        // Must clear activePinch without emitting CharInput, and set thumbsTouching = true
        assertNull(sm.processFrame(thumbsCloseWithCloseFingers, defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)

        // Thumbs remain in hysteresis band (2.8cm) while fingertips pull far apart (6cm): still ignored
        val thumbsHysteresisFingersOpen = BothHandsFrame(
            timestampMs = 120L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.014f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.014f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(thumbsHysteresisFingersOpen, defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)

        // Thumbs separate (> 3.5cm -> 4.0cm): emits CompleteWord and clears thumbsTouching
        val thumbsReleased = BothHandsFrame(
            timestampMs = 140L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.020f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.020f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        val action = sm.processFrame(thumbsReleased, defaultLetters)
        assertEquals(KeyAction.CompleteWord, action)
        assertFalse(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `hand disappearing during thumb tap resets cleanly without misfiring`() {
        val sm = PinchGestureStateMachine()

        val thumbsTouchingFrame = BothHandsFrame(
            timestampMs = 10L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.005f, 0f, 0f)),
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.005f, 0f, 0f)),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(thumbsTouchingFrame, defaultLetters))
        assertTrue(sm.uiState.thumbsTouching)

        val leftLostFrame = thumbsTouchingFrame.copy(timestampMs = 20L, left = null)
        assertNull(sm.processFrame(leftLostFrame, defaultLetters))
        assertFalse(sm.uiState.thumbsTouching)
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `right index pinch flick-down triggers Space without emitting CharInput on release`() {
        val sm = PinchGestureStateMachine()
        val rightIndex = FingerSlot(HandSide.RIGHT, Finger.INDEX)

        // Start pinch at y = 0.0
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.010f),
                defaultLetters,
            ),
        )
        assertEquals(rightIndex, sm.uiState.activePinch)

        // Small downward movement (1.5cm < 2.5cm threshold): no action yet
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.015f, pinchDistM = 0.012f),
                defaultLetters,
            ),
        )

        // Flick down past 2.5cm threshold (-3.0cm) while pinch still held: emits Space immediately
        val flickAction = sm.processFrame(
            frameWithIndexPinch(HandSide.RIGHT, baseY = -0.030f, pinchDistM = 0.012f),
            defaultLetters,
        )
        assertEquals(KeyAction.Space, flickAction)

        // Continuing to move downward while still pinched does NOT emit a second Space
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.050f, pinchDistM = 0.020f),
                defaultLetters,
            ),
        )

        // Releasing the pinch (> 3.0cm) does NOT emit CharInput because pinch was consumed
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = -0.050f, pinchDistM = 0.040f),
                defaultLetters,
            ),
        )
        assertNull(sm.uiState.activePinch)

        // Subsequent fresh pinch-and-release emits CharInput normally
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.010f),
                defaultLetters,
            ),
        )
        val charAction = sm.processFrame(
            frameWithIndexPinch(HandSide.RIGHT, baseY = 0.0f, pinchDistM = 0.040f),
            defaultLetters,
        )
        assertEquals(KeyAction.CharInput('e'), charAction)
    }

    @Test
    fun `left index pinch flick-down triggers Backspace without emitting CharInput on release`() {
        val sm = PinchGestureStateMachine()
        val leftIndex = FingerSlot(HandSide.LEFT, Finger.INDEX)

        // Start pinch at y = 0.0 with non-unit headUp to verify normalization
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.LEFT,
                    baseY = 0.0f,
                    pinchDistM = 0.010f,
                    headUp = Vec3(0f, 5f, 0f),
                ),
                defaultLetters,
            ),
        )
        assertEquals(leftIndex, sm.uiState.activePinch)

        // Flick down by 3.0cm (> 2.5cm threshold): emits Backspace immediately
        val flickAction = sm.processFrame(
            frameWithIndexPinch(
                side = HandSide.LEFT,
                baseY = -0.030f,
                pinchDistM = 0.015f,
                headUp = Vec3(0f, 5f, 0f),
            ),
            defaultLetters,
        )
        assertEquals(KeyAction.Backspace, flickAction)

        // Release pinch (> 3.0cm): must NOT emit CharInput('t')
        assertNull(
            sm.processFrame(
                frameWithIndexPinch(
                    side = HandSide.LEFT,
                    baseY = -0.030f,
                    pinchDistM = 0.045f,
                    headUp = Vec3(0f, 5f, 0f),
                ),
                defaultLetters,
            ),
        )
        assertNull(sm.uiState.activePinch)
    }

    @Test
    fun `non-index downward movement does not trigger Space or Backspace`() {
        val sm = PinchGestureStateMachine()

        // Start pinch on RIGHT/RING at y = 0.0
        val startFrame = BothHandsFrame(
            timestampMs = 1L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.20f, 0f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.20f, 0.06f, 0f),
                    Finger.MIDDLE to Vec3(0.20f, 0.06f, 0f),
                    Finger.RING to Vec3(0.20f, 0.01f, 0f),
                    Finger.PINKY to Vec3(0.20f, 0.06f, 0f),
                ),
            ),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
        assertNull(sm.processFrame(startFrame, defaultLetters))

        // Move down 4cm while pinched: should NOT emit Space
        val movedDownFrame = startFrame.copy(
            timestampMs = 2L,
            right = HandPose(
                side = HandSide.RIGHT,
                thumbTip = Vec3(0.20f, -0.04f, 0f),
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(0.20f, 0.02f, 0f),
                    Finger.MIDDLE to Vec3(0.20f, 0.02f, 0f),
                    Finger.RING to Vec3(0.20f, -0.03f, 0f),
                    Finger.PINKY to Vec3(0.20f, 0.02f, 0f),
                ),
            ),
        )
        assertNull(sm.processFrame(movedDownFrame, defaultLetters))

        // Release: emits CharInput('i')
        val releasedFrame = movedDownFrame.copy(
            timestampMs = 3L,
            right = openHand(HandSide.RIGHT, thumbTip = Vec3(0.20f, -0.04f, 0f)),
        )
        assertEquals(KeyAction.CharInput('i'), sm.processFrame(releasedFrame, defaultLetters))
    }

    @Test
    fun `reset clears active pinch and thumb touch state`() {
        val sm = PinchGestureStateMachine()
        assertNull(sm.processFrame(frameWithRightPinch(Finger.PINKY, distM = 0.010f), defaultLetters))
        assertEquals(FingerSlot(HandSide.RIGHT, Finger.PINKY), sm.uiState.activePinch)

        sm.reset()
        assertNull(sm.uiState.activePinch)
        assertFalse(sm.uiState.thumbsTouching)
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

    private fun frameWithRightPinch(finger: Finger, distM: Float): BothHandsFrame {
        val thumb = Vec3(0.20f, 0f, 0f)
        val tips = Finger.entries.associateWith { f ->
            val offset = if (f == finger) distM else 0.06f
            Vec3(thumb.x, thumb.y + offset, thumb.z)
        }
        return BothHandsFrame(
            timestampMs = 1L,
            left = openHand(HandSide.LEFT, thumbTip = Vec3(-0.20f, 0f, 0f)),
            right = HandPose(side = HandSide.RIGHT, thumbTip = thumb, fingerTips = tips),
            headForward = Vec3(0f, 0f, -1f),
            headUp = Vec3(0f, 1f, 0f),
        )
    }

    private fun frameWithIndexPinch(
        side: HandSide,
        baseY: Float,
        pinchDistM: Float,
        headUp: Vec3 = Vec3(0f, 1f, 0f),
    ): BothHandsFrame {
        val x = if (side == HandSide.RIGHT) 0.20f else -0.20f
        val thumb = Vec3(x, baseY, 0f)
        val activeHand = HandPose(
            side = side,
            thumbTip = thumb,
            fingerTips = mapOf(
                Finger.INDEX to Vec3(x, baseY + pinchDistM, 0f),
                Finger.MIDDLE to Vec3(x, baseY + 0.06f, 0f),
                Finger.RING to Vec3(x, baseY + 0.06f, 0f),
                Finger.PINKY to Vec3(x, baseY + 0.06f, 0f),
            ),
        )
        val otherHand = openHand(
            side = if (side == HandSide.RIGHT) HandSide.LEFT else HandSide.RIGHT,
            thumbTip = Vec3(-x, 0f, 0f),
        )
        return BothHandsFrame(
            timestampMs = 1L,
            left = if (side == HandSide.LEFT) activeHand else otherHand,
            right = if (side == HandSide.RIGHT) activeHand else otherHand,
            headForward = Vec3(0f, 0f, -1f),
            headUp = headUp,
        )
    }
}
