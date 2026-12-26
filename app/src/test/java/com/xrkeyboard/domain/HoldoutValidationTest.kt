package com.xrkeyboard.domain

import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.PythiaGruEnsembleEngine
import com.xrkeyboard.domain.prediction.PythiaKvHybridEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import org.junit.jupiter.api.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.ceil
import kotlin.test.assertTrue

/**
 * Blind 10,000-word multi-domain holdout A/B validation comparing:
 *   1. Checkpoint Baseline Engine (Pythia-14m KV ONNX + 35k KN Trie + Bayesian Cache)
 *   2. Stretch Engine (Pythia-14m + Stateful 2L-GRU Ensemble w/ Contraction BPE + 35k KN Trie + Cache)
 *
 * Pure Kotlin / JVM (zero Android/AndroidX imports).
 * Run strictly once on frozen engines, dictionaries, and model weights.
 */
class HoldoutValidationTest {

    private data class CorpusToken(
        val domain: String,
        val word: String,
        val isSentenceStart: Boolean,
    )

    private data class DomainStats(
        val words: Int,
        val chars: Int,
        val top8Hits: Int,
        val startTotal: Int,
        val startHits: Int,
        val midTotal: Int,
        val midHits: Int,
    )

    private data class PassAResult(
        val totalWords: Int,
        val totalChars: Int,
        val oovWords: Int,
        val top8Hits: Int,
        val centerHits: Int,
        val startTotal: Int,
        val startHits: Int,
        val midTotal: Int,
        val midHits: Int,
        val avgLatencyMs: Double,
        val p95LatencyMs: Double,
        val p99LatencyMs: Double,
        val domainStats: Map<String, DomainStats>,
    ) {
        val oovPct: Double get() = pct(oovWords, totalWords)
        val overallPct: Double get() = pct(top8Hits, totalChars)
        val centerPct: Double get() = pct(centerHits, totalChars)
        val startPct: Double get() = pct(startHits, startTotal)
        val midPct: Double get() = pct(midHits, midTotal)
    }

    private data class PassBResult(
        val totalWords: Int,
        val completionsUsed: Int,
        val completedAt0: Int,
        val completedAt1: Int,
        val completedAt2: Int,
        val completedAt3Plus: Int,
        val charsBeforeCompletionSum: Long,
        val baselinePinches: Long,
        val actualPinches: Long,
        val pinchesSaved: Long,
        val fallbackOpenCount: Int,
    ) {
        val completionPct: Double get() = pct(completionsUsed, totalWords)
        val avgCharsBeforeCompletion: Double
            get() = if (completionsUsed > 0) charsBeforeCompletionSum.toDouble() / completionsUsed else 0.0
        val ksrPct: Double get() = pct(pinchesSaved, baselinePinches)
        val effectiveFallbackPer100: Double
            get() = if (totalWords > 0) fallbackOpenCount.toDouble() * 100.0 / totalWords else 0.0
        val avgPinchesPerWord: Double
            get() = if (totalWords > 0) actualPinches.toDouble() / totalWords else 0.0
    }

    @Test
    fun `blind 10000-word multi-domain holdout A_B comparison`() {
        val holdoutFile = resolveHoldoutFile()
        val tokens = parseCorpus(holdoutFile)
        val domainCounts = tokens.groupingBy { it.domain }.eachCount()

        assertTrue(tokens.size >= 10000, "Expected >= 10,000 holdout words, got ${tokens.size}")
        assertTrue(domainCounts.size >= 3, "Expected >= 3 holdout domains, got ${domainCounts.keys}")

        println("=== BLIND 10,000-WORD HOLDOUT CORPUS ===")
        println("File: ${holdoutFile.path} | Total words: ${tokens.size} | Domains: $domainCounts")

        // 1. Evaluate Checkpoint Baseline Engine (exact Step 1 frozen snapshot if available)
        val baselineEngine = loadCheckpointBaselineEngine()
        val (baseA, baseB) = try {
            warmUp(baselineEngine)
            baselineEngine.resetSessionCache()
            val a = runPassA(baselineEngine, tokens)
            baselineEngine.resetSessionCache()
            val b = runPassB(baselineEngine, tokens)
            a to b
        } finally {
            (baselineEngine as? AutoCloseable)?.close()
        }
        printSummary("CHECKPOINT_BASELINE (Pythia-14m KV)", baseA, baseB)

        // 2. Evaluate Stretch Engine (Pythia-14m + Stateful 2L-GRU Ensemble w/ Contraction BPE)
        val stretchEngine = loadStretchEnsembleEngine()
        val (stretchA, stretchB) = try {
            warmUp(stretchEngine)
            stretchEngine.resetSessionCache()
            val a = runPassA(stretchEngine, tokens)
            stretchEngine.resetSessionCache()
            val b = runPassB(stretchEngine, tokens)
            a to b
        } finally {
            (stretchEngine as? AutoCloseable)?.close()
        }
        printSummary("STRETCH_ENGINE (Pythia-14m + GRU Ensemble)", stretchA, stretchB)
    }

    private fun printSummary(label: String, a: PassAResult, b: PassBResult) {
        println()
        println("=== $label ===")
        println("PASS_A_SUMMARY|words=${a.totalWords}|chars=${a.totalChars}|oov=${fmt(a.oovPct)}%|overall=${fmt(a.overallPct)}%|start=${fmt(a.startPct)}%|mid=${fmt(a.midPct)}%|center=${fmt(a.centerPct)}%|avgMs=${fmt3(a.avgLatencyMs)}|p95Ms=${fmt3(a.p95LatencyMs)}|p99Ms=${fmt3(a.p99LatencyMs)}")
        for ((dom, st) in a.domainStats.entries.sortedBy { it.key }) {
            println("PASS_A_DOMAIN|$dom|words=${st.words}|chars=${st.chars}|overall=${fmt(pct(st.top8Hits, st.chars))}%|start=${fmt(pct(st.startHits, st.startTotal))}%|mid=${fmt(pct(st.midHits, st.midTotal))}%")
        }
        println("PASS_B_SUMMARY|comp=${b.completionsUsed}/${b.totalWords}(${fmt(b.completionPct)}%)|at0=${b.completedAt0}(${fmt(pct(b.completedAt0, b.totalWords))}%)|at1=${b.completedAt1}(${fmt(pct(b.completedAt1, b.totalWords))}%)|at2=${b.completedAt2}(${fmt(pct(b.completedAt2, b.totalWords))}%)|at3p=${b.completedAt3Plus}(${fmt(pct(b.completedAt3Plus, b.totalWords))}%)|avgChars=${fmt(b.avgCharsBeforeCompletion)}|saved=${b.pinchesSaved}/${b.baselinePinches}|ksr=${fmt(b.ksrPct)}%|fallback=${b.fallbackOpenCount}(${fmt(b.effectiveFallbackPer100)}/100w)|pinchesPerWord=${fmt(b.avgPinchesPerWord)}")
    }

    private fun runPassA(engine: PredictionEngine, tokens: List<CorpusToken>): PassAResult {
        val rightIndex = FingerSlot(HandSide.RIGHT, Finger.INDEX)
        val leftIndex = FingerSlot(HandSide.LEFT, Finger.INDEX)

        var totalChars = 0
        var oovWords = 0
        var top8Hits = 0
        var centerHits = 0
        var startTotal = 0
        var startHits = 0
        var midTotal = 0
        var midHits = 0

        val latenciesNs = ArrayList<Long>(tokens.size * 5)
        val dWords = HashMap<String, Int>()
        val dChars = HashMap<String, Int>()
        val dHits = HashMap<String, Int>()
        val dStartTotal = HashMap<String, Int>()
        val dStartHits = HashMap<String, Int>()
        val dMidTotal = HashMap<String, Int>()
        val dMidHits = HashMap<String, Int>()

        var previousWord: String? = null
        var previousWord2: String? = null
        var prevWasSentenceStart = false

        for (token in tokens) {
            if (token.isSentenceStart) {
                previousWord = null
                previousWord2 = null
                prevWasSentenceStart = false
            }

            val word = token.word
            dWords[token.domain] = (dWords[token.domain] ?: 0) + 1
            if (!engine.containsWord(word)) oovWords++

            val effPrev2 = if (previousWord != null && previousWord2 == null && prevWasSentenceStart) {
                TrieBigramEngine.BOS_TOKEN
            } else {
                previousWord2
            }

            for (i in word.indices) {
                val prefix = word.substring(0, i)
                val expected = word[i]

                val t0 = System.nanoTime()
                val pred = engine.predict(
                    prefix = prefix,
                    previousWord = previousWord,
                    previousWord2 = effPrev2,
                    isSentenceStart = token.isSentenceStart,
                )
                val dt = System.nanoTime() - t0
                latenciesNs.add(dt)

                val fl = pred.fingerLetters
                val hit = expected in fl.values
                val cHit = fl[rightIndex] == expected || fl[leftIndex] == expected

                totalChars++
                dChars[token.domain] = (dChars[token.domain] ?: 0) + 1
                if (hit) {
                    top8Hits++
                    dHits[token.domain] = (dHits[token.domain] ?: 0) + 1
                }
                if (cHit) centerHits++

                if (i == 0) {
                    startTotal++
                    dStartTotal[token.domain] = (dStartTotal[token.domain] ?: 0) + 1
                    if (hit) {
                        startHits++
                        dStartHits[token.domain] = (dStartHits[token.domain] ?: 0) + 1
                    }
                } else {
                    midTotal++
                    dMidTotal[token.domain] = (dMidTotal[token.domain] ?: 0) + 1
                    if (hit) {
                        midHits++
                        dMidHits[token.domain] = (dMidHits[token.domain] ?: 0) + 1
                    }
                }
            }

            engine.recordCommittedWord(
                word = word,
                previousWord = previousWord,
                previousWord2 = effPrev2,
                isSentenceStart = token.isSentenceStart,
            )
            previousWord2 = previousWord
            previousWord = word
            prevWasSentenceStart = token.isSentenceStart
        }

        val sorted = latenciesNs.sorted()
        val avgMs = if (latenciesNs.isNotEmpty()) latenciesNs.sum().toDouble() / latenciesNs.size / 1_000_000.0 else 0.0
        val p95Ms = percentileNs(sorted, 0.95) / 1_000_000.0
        val p99Ms = percentileNs(sorted, 0.99) / 1_000_000.0

        val domStats = dWords.keys.sorted().associateWith { d ->
            DomainStats(
                words = dWords[d] ?: 0,
                chars = dChars[d] ?: 0,
                top8Hits = dHits[d] ?: 0,
                startTotal = dStartTotal[d] ?: 0,
                startHits = dStartHits[d] ?: 0,
                midTotal = dMidTotal[d] ?: 0,
                midHits = dMidHits[d] ?: 0,
            )
        }

        return PassAResult(
            totalWords = tokens.size,
            totalChars = totalChars,
            oovWords = oovWords,
            top8Hits = top8Hits,
            centerHits = centerHits,
            startTotal = startTotal,
            startHits = startHits,
            midTotal = midTotal,
            midHits = midHits,
            avgLatencyMs = avgMs,
            p95LatencyMs = p95Ms,
            p99LatencyMs = p99Ms,
            domainStats = domStats,
        )
    }

    private fun runPassB(engine: PredictionEngine, tokens: List<CorpusToken>): PassBResult {
        var completionsUsed = 0
        var completedAt0 = 0
        var completedAt1 = 0
        var completedAt2 = 0
        var completedAt3Plus = 0
        var charsBeforeCompletionSum = 0L
        var baselinePinches = 0L
        var actualPinches = 0L
        var fallbackOpenCount = 0

        var previousWord: String? = null
        var previousWord2: String? = null
        var prevWasSentenceStart = false

        for (token in tokens) {
            if (token.isSentenceStart) {
                previousWord = null
                previousWord2 = null
                prevWasSentenceStart = false
            }

            val word = token.word
            baselinePinches += word.length.toLong() + 1L

            val effPrev2 = if (previousWord != null && previousWord2 == null && prevWasSentenceStart) {
                TrieBigramEngine.BOS_TOKEN
            } else {
                previousWord2
            }

            var completed = false
            var prefixLen = 0
            while (prefixLen < word.length) {
                val prefix = word.substring(0, prefixLen)
                val pred = engine.predict(
                    prefix = prefix,
                    previousWord = previousWord,
                    previousWord2 = effPrev2,
                    isSentenceStart = token.isSentenceStart,
                )

                val remaining = word.length - prefixLen
                if (remaining >= 1 && pred.topWord == word) {
                    completionsUsed++
                    charsBeforeCompletionSum += prefixLen.toLong()
                    when (prefixLen) {
                        0 -> completedAt0++
                        1 -> completedAt1++
                        2 -> completedAt2++
                        else -> completedAt3Plus++
                    }
                    actualPinches += 1L
                    completed = true
                    break
                }

                val expected = word[prefixLen]
                if (expected in pred.fingerLetters.values) {
                    actualPinches += 1L
                } else {
                    fallbackOpenCount++
                    actualPinches += 2L
                }
                prefixLen++
            }

            if (!completed) {
                actualPinches += 1L
            }

            engine.recordCommittedWord(
                word = word,
                previousWord = previousWord,
                previousWord2 = effPrev2,
                isSentenceStart = token.isSentenceStart,
            )
            previousWord2 = previousWord
            previousWord = word
            prevWasSentenceStart = token.isSentenceStart
        }

        return PassBResult(
            totalWords = tokens.size,
            completionsUsed = completionsUsed,
            completedAt0 = completedAt0,
            completedAt1 = completedAt1,
            completedAt2 = completedAt2,
            completedAt3Plus = completedAt3Plus,
            charsBeforeCompletionSum = charsBeforeCompletionSum,
            baselinePinches = baselinePinches,
            actualPinches = actualPinches,
            pinchesSaved = baselinePinches - actualPinches,
            fallbackOpenCount = fallbackOpenCount,
        )
    }

    private fun warmUp(engine: PredictionEngine) {
        val prefixes = listOf("", "t", "th", "s", "st", "w", "wh", "a", "co", "pr")
        val prevs = listOf(null, "the", "to", "in", "i", "we", "you", "for", "and")
        repeat(60) { i ->
            engine.predict(
                prefix = prefixes[i % prefixes.size],
                previousWord = prevs[i % prevs.size],
                previousWord2 = prevs[(i + 3) % prevs.size],
                isSentenceStart = i % 7 == 0,
            )
        }
    }

    private fun loadBaseTrie(): TrieBigramEngine {
        val wordsFile = resolveRawFile("words_en.txt")
        val bigramsFile = resolveRawFile("bigrams_en.txt")
        val trigramsFile = resolveOptionalRawFile("trigrams_en.txt")
        val priorsFile = resolveOptionalRawFile("first_char_priors_en.txt")
        val charNgramsFile = resolveOptionalRawFile("char_ngrams_en.txt")

        return FileInputStream(wordsFile).use { w ->
            FileInputStream(bigramsFile).use { b ->
                val t = trigramsFile?.let { FileInputStream(it) }
                val p = priorsFile?.let { FileInputStream(it) }
                val c = charNgramsFile?.let { FileInputStream(it) }
                try {
                    TrieBigramEngine.fromStreams(w, b, t, p, c).also { it.enableSessionCache = true }
                } finally {
                    t?.close(); p?.close(); c?.close()
                }
            }
        }
    }

    private fun loadCheckpointBaselineEngine(): PredictionEngine {
        val base = loadBaseTrie()
        val snapDir = File("/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/cef79a1e-42e8-4ed6-a07e-847576abe732/scratch/baseline_v1")
        val onnx = File(snapDir, "xr_pythia14m_int8.onnx").takeIf { it.isFile } ?: resolveRawFile("xr_pythia14m_int8.onnx")
        val vocab = File(snapDir, "pythia14m_vocab.txt").takeIf { it.isFile } ?: resolveRawFile("pythia14m_vocab.txt")
        val head = File(snapDir, "pythia14m_head_words.txt").takeIf { it.isFile } ?: resolveRawFile("pythia14m_head_words.txt")
        return FileInputStream(onnx).use { m ->
            FileInputStream(vocab).use { v ->
                FileInputStream(head).use { h ->
                    PythiaKvHybridEngine.fromStreams(
                        baseEngine = base,
                        onnxStream = m,
                        vocabStream = v,
                        headWordsStream = h,
                        numLayers = 6,
                        numHeads = 4,
                        headDim = 32,
                        maxCtx = 84,
                    )
                }
            }
        }
    }

    private fun loadStretchEnsembleEngine(): PredictionEngine {
        val base = loadBaseTrie()
        val pOnnx = resolveRawFile("xr_pythia14m_int8.onnx")
        val pVocab = resolveRawFile("pythia14m_vocab.txt")
        val pHead = resolveRawFile("pythia14m_head_words.txt")
        val gOnnx = resolveRawFile("xr_gru_context_int8.onnx")
        val gVocab = resolveRawFile("gru_input_vocab.txt")
        val gSuf = resolveRawFile("gru_suffix_vocab.txt")
        val gHead = resolveRawFile("gru_head_words.txt")
        return FileInputStream(pOnnx).use { pm ->
            FileInputStream(pVocab).use { pv ->
                FileInputStream(pHead).use { ph ->
                    FileInputStream(gOnnx).use { gm ->
                        FileInputStream(gVocab).use { gv ->
                            FileInputStream(gSuf).use { gs ->
                                FileInputStream(gHead).use { gh ->
                                    PythiaGruEnsembleEngine.fromStreams(
                                        baseEngine = base,
                                        pythiaOnnxStream = pm,
                                        pythiaVocabStream = pv,
                                        pythiaHeadStream = ph,
                                        gruOnnxStream = gm,
                                        gruVocabStream = gv,
                                        gruSuffixStream = gs,
                                        gruHeadStream = gh,
                                        pythiaShare = 0.60,
                                        neuralLetterWeight = 0.90,
                                        neuralWordWeight = 2.60,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveRawFile(name: String): File =
        resolveOptionalRawFile(name) ?: error("Missing raw resource $name")

    private fun resolveOptionalRawFile(name: String): File? =
        listOf(File("src/main/res/raw/$name"), File("app/src/main/res/raw/$name")).firstOrNull { it.isFile }

    private fun resolveHoldoutFile(): File =
        listOf(
            File("src/test/resources/benchmark_holdout_10000_words.txt"),
            File("app/src/test/resources/benchmark_holdout_10000_words.txt"),
        ).firstOrNull { it.isFile } ?: error("Missing benchmark_holdout_10000_words.txt")

    private fun parseCorpus(file: File): List<CorpusToken> {
        val result = ArrayList<CorpusToken>(11000)
        var currentDomain = "UNKNOWN"
        var nextIsSentenceStart = true
        for (rawLine in file.readLines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) {
                nextIsSentenceStart = true
                continue
            }
            if (line.startsWith("# DOMAIN:")) {
                currentDomain = line.removePrefix("# DOMAIN:").trim()
                nextIsSentenceStart = true
                continue
            }
            if (line.startsWith("#")) continue
            for (rawToken in line.split(Regex("\\s+"))) {
                val endsSentence = rawToken.endsWith(".") || rawToken.endsWith("!") || rawToken.endsWith("?")
                val cleaned = rawToken.lowercase(Locale.US).replace(Regex("[^a-z]"), "")
                if (cleaned.isNotEmpty()) {
                    result.add(CorpusToken(currentDomain, cleaned, nextIsSentenceStart))
                    nextIsSentenceStart = false
                }
                if (endsSentence) nextIsSentenceStart = true
            }
        }
        return result
    }

    private fun percentileNs(sorted: List<Long>, q: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(sorted.size * q).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    companion object {
        private fun pct(num: Int, den: Int): Double = if (den > 0) num.toDouble() * 100.0 / den else 0.0
        private fun pct(num: Long, den: Long): Double = if (den > 0L) num.toDouble() * 100.0 / den else 0.0
        private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
        private fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", v)
    }
}
