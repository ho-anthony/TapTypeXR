package com.xrkeyboard.ime

import android.view.inputmethod.InputConnection
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.Vec3
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ImeKeyActionHandlerTest {

    private fun fakePrediction(
        prefix: String,
        previousWord: String?,
        topWord: String?,
    ): PredictionState {
        val letters = mapOf(
            FingerSlot(HandSide.LEFT, Finger.PINKY) to 't',
            FingerSlot(HandSide.LEFT, Finger.RING) to 'h',
            FingerSlot(HandSide.LEFT, Finger.MIDDLE) to 'e',
            FingerSlot(HandSide.LEFT, Finger.INDEX) to 'a',
            FingerSlot(HandSide.RIGHT, Finger.INDEX) to 'i',
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to 'o',
            FingerSlot(HandSide.RIGHT, Finger.RING) to 'n',
            FingerSlot(HandSide.RIGHT, Finger.PINKY) to 's',
        )
        val suggestions = listOfNotNull(topWord)
        return PredictionState(
            fingerLetters = letters,
            topWord = topWord,
            wordSuggestions = suggestions,
        )
    }

    @Test
    fun `CharInput commits character, appends to activePrefix, and refreshes predictions`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val calls = mutableListOf<Pair<String, String?>>()
        val handler = ImeKeyActionHandler { prefix, prev ->
            calls += prefix to prev
            val top = when (prefix) {
                "t" -> "the"
                "th" -> "that"
                else -> null
            }
            fakePrediction(prefix, prev, top)
        }

        val state1 = handler.handleAction(KeyAction.CharInput('t'), ic)
        val state2 = handler.handleAction(KeyAction.CharInput('h'), ic)

        verifyOrder {
            ic.commitText("t", 1)
            ic.commitText("h", 1)
        }
        assertEquals("th", handler.activePrefix)
        assertNull(handler.previousWord)
        assertEquals("the", state1.topWord)
        assertEquals("that", state2.topWord)
        assertEquals("that", handler.predictionState.topWord)
        assertEquals(listOf("" to null, "t" to null, "th" to null), calls)
    }

    @Test
    fun `Space commits space, promotes non-blank activePrefix to previousWord, and resets activePrefix`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val calls = mutableListOf<Pair<String, String?>>()
        val handler = ImeKeyActionHandler { prefix, prev ->
            calls += prefix to prev
            val top = if (prefix.isEmpty() && prev == "hello") "world" else "hello"
            fakePrediction(prefix, prev, top)
        }

        handler.handleAction(KeyAction.CharInput('h'), ic)
        handler.handleAction(KeyAction.CharInput('e'), ic)
        handler.handleAction(KeyAction.CharInput('l'), ic)
        handler.handleAction(KeyAction.CharInput('l'), ic)
        handler.handleAction(KeyAction.CharInput('o'), ic)

        val afterSpace = handler.handleAction(KeyAction.Space, ic)

        verify(exactly = 1) { ic.commitText(" ", 1) }
        assertEquals("", handler.activePrefix)
        assertEquals("hello", handler.previousWord)
        assertEquals("world", afterSpace.topWord)
        assertEquals("" to "hello", calls.last())

        // Second space with empty activePrefix must keep existing previousWord
        handler.handleAction(KeyAction.Space, ic)
        verify(exactly = 2) { ic.commitText(" ", 1) }
        assertEquals("", handler.activePrefix)
        assertEquals("hello", handler.previousWord)
    }

    @Test
    fun `Backspace deletes one surrounding char, trims activePrefix, and refreshes predictions`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val calls = mutableListOf<Pair<String, String?>>()
        val handler = ImeKeyActionHandler { prefix, prev ->
            calls += prefix to prev
            fakePrediction(prefix, prev, topWord = prefix.ifEmpty { null })
        }

        handler.handleAction(KeyAction.CharInput('t'), ic)
        handler.handleAction(KeyAction.CharInput('h'), ic)

        val afterFirstBs = handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("t", handler.activePrefix)
        assertEquals("t", afterFirstBs.topWord)

        val afterSecondBs = handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("", handler.activePrefix)
        assertNull(afterSecondBs.topWord)

        // Backspace on empty activePrefix still sends deleteSurroundingText(1, 0) without throwing
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("", handler.activePrefix)

        verify(exactly = 3) { ic.deleteSurroundingText(1, 0) }
        assertEquals("" to null, calls.last())
    }

    @Test
    fun `CompleteWord replaces activePrefix inside batch edit, sets previousWord, and clears activePrefix`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val calls = mutableListOf<Pair<String, String?>>()
        val handler = ImeKeyActionHandler { prefix, prev ->
            calls += prefix to prev
            val top = when {
                prefix == "th" -> "think"
                prefix.isEmpty() && prev == "think" -> "about"
                else -> "the"
            }
            fakePrediction(prefix, prev, top)
        }

        handler.handleAction(KeyAction.CharInput('t'), ic)
        handler.handleAction(KeyAction.CharInput('h'), ic)

        val afterComplete = handler.handleAction(KeyAction.CompleteWord, ic)

        verifyOrder {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(2, 0)
            ic.commitText("think ", 1)
            ic.endBatchEdit()
        }
        assertEquals("", handler.activePrefix)
        assertEquals("think", handler.previousWord)
        assertEquals("about", afterComplete.topWord)
        assertEquals("" to "think", calls.last())
    }

    @Test
    fun `CompleteWord with empty activePrefix commits word without calling deleteSurroundingText`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler { prefix, prev ->
            val top = if (prev == null) "hello" else "world"
            fakePrediction(prefix, prev, top)
        }

        val afterComplete = handler.handleAction(KeyAction.CompleteWord, ic)

        verifyOrder {
            ic.beginBatchEdit()
            ic.commitText("hello ", 1)
            ic.endBatchEdit()
        }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
        assertEquals("", handler.activePrefix)
        assertEquals("hello", handler.previousWord)
        assertEquals("world", afterComplete.topWord)
    }

    @Test
    fun `CompleteWord with null topWord is a safe no-op`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler { prefix, prev ->
            fakePrediction(prefix, prev, topWord = null)
        }

        handler.handleAction(KeyAction.CharInput('z'), ic)
        val beforeState = handler.predictionState

        val afterComplete = handler.handleAction(KeyAction.CompleteWord, ic)

        verify(exactly = 0) { ic.beginBatchEdit() }
        verify(exactly = 0) { ic.endBatchEdit() }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
        verify(exactly = 1) { ic.commitText("z", 1) }
        assertEquals("z", handler.activePrefix)
        assertNull(handler.previousWord)
        assertEquals(beforeState, afterComplete)
    }

    @Test
    fun `reset clears activePrefix and previousWord buffers and refreshes predictions`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val calls = mutableListOf<Pair<String, String?>>()
        val handler = ImeKeyActionHandler { prefix, prev ->
            calls += prefix to prev
            fakePrediction(prefix, prev, topWord = if (prev == null && prefix.isEmpty()) "initial" else "other")
        }

        handler.handleAction(KeyAction.CharInput('w'), ic)
        handler.handleAction(KeyAction.CharInput('e'), ic)
        handler.handleAction(KeyAction.Space, ic)
        handler.handleAction(KeyAction.CharInput('a'), ic)

        assertEquals("a", handler.activePrefix)
        assertEquals("we", handler.previousWord)

        val resetState = handler.reset()

        assertEquals("", handler.activePrefix)
        assertNull(handler.previousWord)
        assertEquals("initial", resetState.topWord)
        assertEquals("" to null, calls.last())
    }

    @Test
    fun `handleAction safely no-ops when InputConnection is null`() {
        val handler = ImeKeyActionHandler { prefix, prev ->
            fakePrediction(prefix, prev, topWord = "the")
        }

        val initial = handler.predictionState
        val result = handler.handleAction(KeyAction.CharInput('a'), null)

        assertEquals(initial, result)
        assertEquals("", handler.activePrefix)
        assertNull(handler.previousWord)
    }

    @Test
    fun `constructor with TrieBigramEngine defaultFallback produces valid predictions`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler(TrieBigramEngine.defaultFallback())

        assertFalse(handler.predictionState.fingerLetters.isEmpty())
        val updated = handler.handleAction(KeyAction.CharInput('t'), ic)

        verify(exactly = 1) { ic.commitText("t", 1) }
        assertEquals("t", handler.activePrefix)
        assertFalse(updated.fingerLetters.isEmpty())
    }

    @Test
    fun `Backspace past activePrefix recovers prior word and previousWord2 from session buffer`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler { prefix, prev ->
            fakePrediction(prefix, prev, topWord = prefix.ifEmpty { prev })
        }

        // Type "we are "
        handler.handleAction(KeyAction.CharInput('w'), ic)
        handler.handleAction(KeyAction.CharInput('e'), ic)
        handler.handleAction(KeyAction.Space, ic)
        handler.handleAction(KeyAction.CharInput('a'), ic)
        handler.handleAction(KeyAction.CharInput('r'), ic)
        handler.handleAction(KeyAction.CharInput('e'), ic)
        handler.handleAction(KeyAction.Space, ic)

        assertEquals("", handler.activePrefix)
        assertEquals("are", handler.previousWord)
        assertEquals("we", handler.previousWord2)

        // Backspace deletes the trailing space -> recovers "are" as activePrefix with previousWord = "we"
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("are", handler.activePrefix)
        assertEquals("we", handler.previousWord)
        assertNull(handler.previousWord2)

        // Backspace through "are" -> back to "we "
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("ar", handler.activePrefix)
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("a", handler.activePrefix)
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("", handler.activePrefix)
        assertEquals("we", handler.previousWord)

        // Backspace deletes space after "we" -> recovers "we" as activePrefix
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("we", handler.activePrefix)
        assertNull(handler.previousWord)
        assertNull(handler.previousWord2)
    }

    @Test
    fun `Backspace past activePrefix recovers pre-existing editor text via getTextBeforeCursor`() {
        val ic = mockk<InputConnection>(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } returns "good morn"
        val handler = ImeKeyActionHandler { prefix, prev ->
            fakePrediction(prefix, prev, topWord = if (prefix == "morn" && prev == "good") "morning" else null)
        }

        val updated = handler.handleAction(KeyAction.Backspace, ic)

        verify(exactly = 1) { ic.deleteSurroundingText(1, 0) }
        assertEquals("morn", handler.activePrefix)
        assertEquals("good", handler.previousWord)
        assertNull(handler.previousWord2)
        assertEquals("morning", updated.topWord)
    }

    @Test
    fun `Backspace after CompleteWord recovers completed word into activePrefix`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler { prefix, prev ->
            val top = if (prefix == "th") "think" else null
            fakePrediction(prefix, prev, top)
        }

        handler.handleAction(KeyAction.CharInput('t'), ic)
        handler.handleAction(KeyAction.CharInput('h'), ic)
        handler.handleAction(KeyAction.CompleteWord, ic)
        assertEquals("", handler.activePrefix)
        assertEquals("think", handler.previousWord)

        // Deleting trailing space after "think " recovers "think" into activePrefix
        handler.handleAction(KeyAction.Backspace, ic)
        assertEquals("think", handler.activePrefix)
        assertNull(handler.previousWord)
    }

    @Test
    fun `Left dominant hand mirrors fingerSlots cleanly and idempotently`() {
        val handler = ImeKeyActionHandler(
            predictor = { prefix, prev -> fakePrediction(prefix, prev, topWord = "the") },
            dominantHand = HandSide.LEFT,
        )

        // In fakePrediction: RIGHT INDEX='i', LEFT INDEX='a', RIGHT PINKY='s', LEFT PINKY='t'
        // Mirrored for LEFT dominant hand:
        assertEquals('i', handler.predictionState.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('a', handler.predictionState.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertEquals('s', handler.predictionState.fingerLetters[FingerSlot(HandSide.LEFT, Finger.PINKY)])
        assertEquals('t', handler.predictionState.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.PINKY)])

        // Setting LEFT again must NOT double-mirror
        val same = handler.setDominantHand(HandSide.LEFT)
        assertEquals('i', same.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('a', same.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])

        // Switching back to RIGHT restores original mapping
        val rightState = handler.setDominantHand(HandSide.RIGHT)
        assertEquals('a', rightState.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('i', rightState.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
    }

    @Test
    fun `Async non-blocking prediction split commits immediately without invoking predictor on caller thread`() {
        val ic = mockk<InputConnection>(relaxed = true)
        var predictInvocations = 0
        val handler = ImeKeyActionHandler(
            predictor = { prefix, prev ->
                predictInvocations++
                fakePrediction(prefix, prev, topWord = if (prefix == "h") "hello" else "the")
            },
            dominantHand = HandSide.LEFT,
        )
        assertEquals(1, predictInvocations) // initial prediction

        val request = handler.commitActionWithoutPredicting(KeyAction.CharInput('h'), ic)
        assertNotNull(request)
        // Text committed immediately, predictor NOT called synchronously
        verify(exactly = 1) { ic.commitText("h", 1) }
        assertEquals("h", handler.activePrefix)
        assertEquals(1, predictInvocations)

        // Execute off-thread and apply back on main thread with left-hand mirroring intact
        val raw = handler.executePredictionRequest(request!!)
        assertEquals(2, predictInvocations)
        val applied = handler.applyPredictionResult(raw)
        assertEquals("hello", applied.topWord)
        assertEquals('i', applied.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('a', applied.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
    }

    @Test
    fun `resetWithoutPredicting seeds prior word context from existing InputConnection text`() {
        val ic = mockk<InputConnection>(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } returns "hello world th"
        val handler = ImeKeyActionHandler { prefix, prev ->
            fakePrediction(prefix, prev, topWord = "that")
        }

        val req = handler.resetWithoutPredicting(ic)
        assertTrue(req.resetSessionCache)
        assertEquals("th", handler.activePrefix)
        assertEquals("world", handler.previousWord)
        assertEquals("hello", handler.previousWord2)
        assertEquals("th", req.prefix)
        assertEquals("world", req.previousWord)
        assertEquals("hello", req.previousWord2)
    }

    @Test
    fun `End-to-end pinch-to-commit pipeline commits mapped letter and thumb-tap completes word`() {
        val ic = mockk<InputConnection>(relaxed = true)
        val handler = ImeKeyActionHandler(
            predictor = { prefix, prev ->
                val top = if (prefix == "i") "in" else "the"
                fakePrediction(prefix, prev, topWord = top)
            },
            dominantHand = HandSide.RIGHT,
        )
        val gestureMachine = PinchGestureStateMachine()

        fun frame(
            timeMs: Long,
            rightIndexDist: Float = 0.08f,
            thumbSeparation: Float = 0.14f,
        ): BothHandsFrame {
            val leftThumb = Vec3(-thumbSeparation * 0.5f, 0f, -0.35f)
            val rightThumb = Vec3(thumbSeparation * 0.5f, 0f, -0.35f)
            val leftHand = HandPose(
                side = HandSide.LEFT,
                thumbTip = leftThumb,
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(leftThumb.x - 0.02f, 0.08f, -0.35f),
                    Finger.MIDDLE to Vec3(leftThumb.x - 0.04f, 0.08f, -0.35f),
                    Finger.RING to Vec3(leftThumb.x - 0.06f, 0.08f, -0.35f),
                    Finger.PINKY to Vec3(leftThumb.x - 0.08f, 0.08f, -0.35f),
                ),
            )
            val rightHand = HandPose(
                side = HandSide.RIGHT,
                thumbTip = rightThumb,
                fingerTips = mapOf(
                    Finger.INDEX to Vec3(rightThumb.x, rightThumb.y + rightIndexDist, -0.35f),
                    Finger.MIDDLE to Vec3(rightThumb.x + 0.04f, 0.08f, -0.35f),
                    Finger.RING to Vec3(rightThumb.x + 0.06f, 0.08f, -0.35f),
                    Finger.PINKY to Vec3(rightThumb.x + 0.08f, 0.08f, -0.35f),
                ),
            )
            return BothHandsFrame(
                timestampMs = timeMs,
                left = leftHand,
                right = rightHand,
                headForward = Vec3(0f, 0f, -1f),
                headUp = Vec3(0f, 1f, 0f),
            )
        }

        // Pinch right index ('i') across multiple frames so debounce passes, then release
        val actions = mutableListOf<KeyAction>()
        for (t in listOf(0L, 20L, 45L)) {
            gestureMachine.processFrame(
                frame(timeMs = t, rightIndexDist = 0.008f),
                handler.predictionState.fingerLetters,
            )?.let { actions += it }
        }
        gestureMachine.processFrame(
            frame(timeMs = 70L, rightIndexDist = 0.075f),
            handler.predictionState.fingerLetters,
        )?.let { actions += it }

        assertEquals(listOf(KeyAction.CharInput('i')), actions)
        handler.handleAction(actions.single(), ic)
        verify(exactly = 1) { ic.commitText("i", 1) }
        assertEquals("i", handler.activePrefix)
        assertEquals("in", handler.predictionState.topWord)

        // Tap thumbs together and release -> CompleteWord ("in ")
        val thumbActions = mutableListOf<KeyAction>()
        for (t in listOf(120L, 145L, 170L)) {
            gestureMachine.processFrame(
                frame(timeMs = t, thumbSeparation = 0.010f),
                handler.predictionState.fingerLetters,
            )?.let { thumbActions += it }
        }
        gestureMachine.processFrame(
            frame(timeMs = 200L, thumbSeparation = 0.14f),
            handler.predictionState.fingerLetters,
        )?.let { thumbActions += it }

        assertEquals(listOf(KeyAction.CompleteWord), thumbActions)
        handler.handleAction(thumbActions.single(), ic)
        verifyOrder {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText("in ", 1)
            ic.endBatchEdit()
        }
        assertEquals("", handler.activePrefix)
        assertEquals("in", handler.previousWord)
    }
}

