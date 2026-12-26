package com.xrkeyboard.xr

import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.Vec3
import kotlin.math.sqrt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MockHandInputControllerTest {

    private val testLetters: Map<FingerSlot, Char> = mapOf(
        FingerSlot(HandSide.LEFT, Finger.PINKY) to 's',
        FingerSlot(HandSide.LEFT, Finger.RING) to 'r',
        FingerSlot(HandSide.LEFT, Finger.MIDDLE) to 'n',
        FingerSlot(HandSide.LEFT, Finger.INDEX) to 't',
        FingerSlot(HandSide.RIGHT, Finger.INDEX) to 'e',
        FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to 'a',
        FingerSlot(HandSide.RIGHT, Finger.RING) to 'i',
        FingerSlot(HandSide.RIGHT, Finger.PINKY) to 'o',
    )

    @Test
    fun `simulateFingertipPinch hits contact distance holds at least 50ms and emits CharInput`() = runTest {
        val controller = MockHandInputController(
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime },
        )
        val machine = PinchGestureStateMachine()
        val emittedFrames = mutableListOf<BothHandsFrame>()
        val actions = mutableListOf<KeyAction>()

        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.frames.collect { frame ->
                emittedFrames += frame
                machine.processFrame(frame, testLetters)?.let { actions += it }
            }
        }

        val slot = FingerSlot(HandSide.RIGHT, Finger.MIDDLE)
        controller.simulateFingertipPinch(slot)
        advanceTimeBy(500L)
        runCurrent()
        collector.cancel()

        assertEquals(listOf(KeyAction.CharInput('a')), actions)

        // Verify physical pinch contact distance (~0.012m) and hold duration >= 50 ms
        val contactFrames = emittedFrames.filter { frame ->
            val hand = frame.right ?: return@filter false
            val tip = hand.fingerTips[Finger.MIDDLE] ?: return@filter false
            distance(hand.thumbTip, tip) <= 0.015f
        }
        assertTrue(contactFrames.size >= 2, "Expected multiple contact frames, got ${contactFrames.size}")
        val holdDurationMs = contactFrames.last().timestampMs - contactFrames.first().timestampMs
        assertTrue(holdDurationMs >= 50L, "Expected pinch hold >= 50ms, got ${holdDurationMs}ms")

        // Verify release returns beyond 0.065m
        val finalHand = emittedFrames.last().right!!
        assertTrue(distance(finalHand.thumbTip, finalHand.fingerTips[Finger.MIDDLE]!!) >= 0.065f)
    }

    @Test
    fun `simulateThumbTap brings thumbs within 1_5cm holds and emits CompleteWord`() = runTest {
        val controller = MockHandInputController(
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime },
        )
        val machine = PinchGestureStateMachine()
        val emittedFrames = mutableListOf<BothHandsFrame>()
        val actions = mutableListOf<KeyAction>()

        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.frames.collect { frame ->
                emittedFrames += frame
                machine.processFrame(frame, testLetters)?.let { actions += it }
            }
        }

        controller.simulateThumbTap()
        advanceTimeBy(500L)
        runCurrent()
        collector.cancel()

        assertEquals(listOf(KeyAction.CompleteWord), actions)

        val touchFrames = emittedFrames.filter { frame ->
            val left = frame.left ?: return@filter false
            val right = frame.right ?: return@filter false
            distance(left.thumbTip, right.thumbTip) <= 0.015f
        }
        assertTrue(touchFrames.size >= 2)
        val holdMs = touchFrames.last().timestampMs - touchFrames.first().timestampMs
        assertTrue(holdMs >= 50L, "Expected thumb tap hold >= 50ms, got ${holdMs}ms")
    }

    @Test
    fun `simulateIndexFlickDown right emits Space and left emits Backspace without CharInput`() = runTest {
        val controller = MockHandInputController(
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime },
        )
        val machine = PinchGestureStateMachine()
        val emittedFrames = mutableListOf<BothHandsFrame>()
        val actions = mutableListOf<KeyAction>()

        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.frames.collect { frame ->
                emittedFrames += frame
                machine.processFrame(frame, testLetters)?.let { actions += it }
            }
        }

        controller.simulateIndexFlickDown(HandSide.RIGHT)
        controller.simulateIndexFlickDown(HandSide.LEFT)
        advanceTimeBy(1_000L)
        runCurrent()
        collector.cancel()

        assertEquals(listOf(KeyAction.Space, KeyAction.Backspace), actions)

        // Verify downward drop along world Y reaches >= 0.060m
        val rightThumbYs = emittedFrames.mapNotNull { it.right?.thumbTip?.y }
        val maxDrop = rightThumbYs.max() - rightThumbYs.min()
        assertTrue(maxDrop >= 0.059f, "Expected >= 0.060m flick drop along world Y, got $maxDrop")
    }

    @Test
    fun `queued gestures execute sequentially without dropping events`() = runTest {
        val controller = MockHandInputController(
            scope = backgroundScope,
            clockMs = { testScheduler.currentTime },
        )
        val machine = PinchGestureStateMachine()
        val actions = mutableListOf<KeyAction>()

        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.frames.collect { frame ->
                machine.processFrame(frame, testLetters)?.let { actions += it }
            }
        }

        controller.simulateFingertipPinch(FingerSlot(HandSide.LEFT, Finger.INDEX)) // 't'
        controller.simulateFingertipPinch(FingerSlot(HandSide.RIGHT, Finger.INDEX)) // 'e'
        controller.simulateThumbTap() // CompleteWord
        controller.simulateIndexFlickDown(HandSide.RIGHT) // Space
        advanceTimeBy(2_000L)
        runCurrent()
        collector.cancel()

        assertEquals(
            listOf(
                KeyAction.CharInput('t'),
                KeyAction.CharInput('e'),
                KeyAction.CompleteWord,
                KeyAction.Space,
            ),
            actions,
        )
    }

    private fun distance(a: Vec3, b: Vec3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
