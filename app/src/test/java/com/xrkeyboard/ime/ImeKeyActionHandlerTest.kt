package com.xrkeyboard.ime

import android.view.inputmethod.InputConnection
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.model.PredictionState
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
}
