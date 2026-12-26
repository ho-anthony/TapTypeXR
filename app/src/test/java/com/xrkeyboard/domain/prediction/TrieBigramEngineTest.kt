package com.xrkeyboard.domain.prediction

import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.system.measureNanoTime
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrieBigramEngineTest {

    @Test
    fun `finger order maps top 8 next letters center-out`() {
        val engine = TrieBigramEngine(
            words = listOf(
                "ha" to 800L,
                "hb" to 700L,
                "hc" to 600L,
                "hd" to 500L,
                "he" to 400L,
                "hf" to 300L,
                "hg" to 200L,
                "hh" to 100L,
                "hi" to 50L,
            ),
        )

        val state = engine.predict(prefix = "h")

        assertEquals(8, state.fingerLetters.size)
        assertEquals('a', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertEquals('b', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('c', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.MIDDLE)])
        assertEquals('d', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.MIDDLE)])
        assertEquals('e', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.RING)])
        assertEquals('f', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.RING)])
        assertEquals('g', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.PINKY)])
        assertEquals('h', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.PINKY)])
        assertEquals("ha", state.topWord)
        assertEquals(listOf("ha", "hb", "hc", "hd", "he"), state.wordSuggestions)
    }

    @Test
    fun `bigram context shifts start-of-word predictions when prefix is empty`() {
        val engine = TrieBigramEngine(
            words = listOf(
                "the" to 10_000L,
                "and" to 8_000L,
                "you" to 500L,
                "morning" to 200L,
                "night" to 100L,
            ),
            bigrams = mapOf(
                "thank" to mapOf("you" to 500L),
                "good" to mapOf("morning" to 800L, "night" to 200L),
            ),
        )

        val noContext = engine.predict(prefix = "", previousWord = null)
        assertEquals("the", noContext.topWord)
        assertEquals('t', noContext.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])

        val afterThank = engine.predict(prefix = "", previousWord = "thank")
        assertEquals("you", afterThank.topWord)
        assertEquals('y', afterThank.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])

        val afterGood = engine.predict(prefix = "", previousWord = "good")
        assertEquals("morning", afterGood.topWord)
        assertEquals('m', afterGood.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertEquals('n', afterGood.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
    }

    @Test
    fun `unknown prefix falls back to general English letter frequency across all 8 fingers`() {
        val engine = TrieBigramEngine.defaultFallback()

        val state = engine.predict(prefix = "xzq")

        assertNull(state.topWord)
        assertTrue(state.wordSuggestions.isEmpty())
        assertEquals(8, state.fingerLetters.size)
        assertEquals(8, state.fingerLetters.values.toSet().size)
        assertEquals('e', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertEquals('t', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        assertEquals('a', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.MIDDLE)])
        assertEquals('o', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.MIDDLE)])
        assertEquals('i', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.RING)])
        assertEquals('n', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.RING)])
        assertEquals('s', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.PINKY)])
        assertEquals('h', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.PINKY)])
    }

    @Test
    fun `partial next-character matches pad remaining finger slots with distinct fallback letters`() {
        val engine = TrieBigramEngine(
            words = listOf(
                "quiz" to 500L,
                "queen" to 300L,
            ),
        )

        val state = engine.predict(prefix = "qu")

        assertEquals(8, state.fingerLetters.size)
        assertEquals(8, state.fingerLetters.values.toSet().size)
        assertEquals('i', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertEquals('e', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.INDEX)])
        // Remaining 6 slots should come from fallback order skipping 'e' and 'i': t, a, o, n, s, h
        assertEquals('t', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.MIDDLE)])
        assertEquals('a', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.MIDDLE)])
        assertEquals('o', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.RING)])
        assertEquals('n', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.RING)])
        assertEquals('s', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.PINKY)])
        assertEquals('h', state.fingerLetters[FingerSlot(HandSide.LEFT, Finger.PINKY)])
    }

    @Test
    fun `normalizes uppercase and whitespace in prefix and previousWord`() {
        val engine = TrieBigramEngine.defaultFallback()

        val state = engine.predict(prefix = "  MO ", previousWord = "  GOOD  ")

        assertEquals("morning", state.topWord)
        assertEquals('r', state.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
    }

    @Test
    fun `raw english dictionary and bigram assets load cleanly and predict in under 5ms`() {
        val wordsFile = resolveRawResource("words_en.txt")
        val bigramsFile = resolveRawResource("bigrams_en.txt")

        assertTrue(wordsFile.exists(), "Expected words_en.txt at ${wordsFile.absolutePath}")
        assertTrue(bigramsFile.exists(), "Expected bigrams_en.txt at ${bigramsFile.absolutePath}")

        val wordLineCount = wordsFile.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        val bigramLineCount = bigramsFile.readLines().count { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(wordLineCount >= 4500, "Expected >= 4,500 words, got $wordLineCount")
        assertTrue(bigramLineCount >= 500, "Expected >= 500 bigrams, got $bigramLineCount")

        val engine = wordsFile.inputStream().use { wStream ->
            bigramsFile.inputStream().use { bStream ->
                TrieBigramEngine.fromStreams(wStream, bStream)
            }
        }

        // Verify real dictionary predictions and bigram shifts
        val emptyUnigram = engine.predict("")
        assertEquals("the", emptyUnigram.topWord)
        assertEquals(8, emptyUnigram.fingerLetters.size)

        val afterThank = engine.predict("", previousWord = "thank")
        assertEquals("you", afterThank.topWord)
        assertEquals('y', afterThank.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])
        assertNotEquals(emptyUnigram.topWord, afterThank.topWord)

        val afterGood = engine.predict("", previousWord = "good")
        assertNotNull(afterGood.topWord)
        assertNotEquals(emptyUnigram.topWord, afterGood.topWord)

        val spatialPrefix = engine.predict("spat")
        assertEquals("spatial", spatialPrefix.topWord)
        assertEquals('i', spatialPrefix.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])

        val keyboardPrefix = engine.predict("keyb")
        assertEquals("keyboard", keyboardPrefix.topWord)
        assertEquals('o', keyboardPrefix.fingerLetters[FingerSlot(HandSide.RIGHT, Finger.INDEX)])

        val unknownPrefix = engine.predict("xzq")
        assertNull(unknownPrefix.topWord)
        assertEquals(8, unknownPrefix.fingerLetters.values.toSet().size)

        // Warmup JVM JIT
        val testQueries = listOf(
            "" to null,
            "" to "thank",
            "" to "good",
            "" to "in",
            "t" to null,
            "th" to "in",
            "hel" to null,
            "wor" to "hello",
            "morn" to "good",
            "xzq" to "thank",
        )
        repeat(50) {
            for ((prefix, prev) in testQueries) {
                assertNotNull(engine.predict(prefix, prev))
            }
        }

        // Measure per-call latency across all test queries
        for ((prefix, prev) in testQueries) {
            val nanos = measureNanoTime {
                val res = engine.predict(prefix, prev)
                assertEquals(8, res.fingerLetters.size)
            }
            val ms = nanos / 1_000_000.0
            assertTrue(ms < 5.0, "predict('$prefix', '$prev') took ${ms}ms, expected < 5.0ms")
        }
    }

    private fun resolveRawResource(filename: String): File {
        val candidates = listOf(
            File("src/main/res/raw/$filename"),
            File("app/src/main/res/raw/$filename"),
        )
        return candidates.firstOrNull { it.exists() } ?: candidates.first()
    }
}
