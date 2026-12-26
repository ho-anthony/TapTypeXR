package com.xrkeyboard.domain

import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.prediction.EnsembleNeuralHybridEngine
import com.xrkeyboard.domain.prediction.NeuralHybridPredictionEngine
import com.xrkeyboard.domain.prediction.PredictionEngine
import com.xrkeyboard.domain.prediction.PythiaGruEnsembleEngine
import com.xrkeyboard.domain.prediction.PythiaKvHybridEngine
import com.xrkeyboard.domain.prediction.StatefulGruHybridEngine
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import org.junit.jupiter.api.Test
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import kotlin.math.ceil
import kotlin.test.assertTrue

/**
 * End-to-end 5,000-word multi-domain typing simulation benchmark for the 8-finger
 * dynamic predictive spatial keyboard engine.
 *
 * Pure Kotlin / JVM test (zero Android/AndroidX imports).
 */
class PredictionBenchmarkTest {

    private data class CorpusToken(
        val domain: String,
        val word: String,
        val isSentenceStart: Boolean,
    )

    private data class PassAMetrics(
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
        val topMissedCases: List<Pair<String, Int>>,
    ) {
        val oovRatePct: Double get() = pct(oovWords, totalWords)
        val top8SuccessPct: Double get() = pct(top8Hits, totalChars)
        val failureCount: Int get() = totalChars - top8Hits
        val failureRatePct: Double get() = pct(failureCount, totalChars)
        val centerHitPct: Double get() = pct(centerHits, totalChars)
        val startSuccessPct: Double get() = pct(startHits, startTotal)
        val midSuccessPct: Double get() = pct(midHits, midTotal)
    }

    private data class DomainStats(
        val words: Int,
        val chars: Int,
        val top8Hits: Int,
        val startTotal: Int,
        val startHits: Int,
        val midTotal: Int,
        val midHits: Int,
    )

    private data class PassBMetrics(
        val totalWords: Int,
        val totalChars: Int,
        val completionsUsed: Int,
        val completedAt0: Int,
        val completedAt1: Int,
        val completedAt2: Int,
        val completedAt3Plus: Int,
        val charsTypedBeforeCompletionSum: Long,
        val totalCharsTypedInPassB: Long,
        val baselinePinches: Long,
        val actualPinches: Long,
        val pinchesSaved: Long,
        val fallbackOpenCount: Int,
    ) {
        val wordCompletionRatePct: Double get() = pct(completionsUsed, totalWords)
        val avgCharsBeforeCompletion: Double
            get() = if (completionsUsed > 0) charsTypedBeforeCompletionSum.toDouble() / completionsUsed else 0.0
        val ksrPct: Double get() = pct(pinchesSaved, baselinePinches)
        val effectiveFallbackPer100Words: Double
            get() = if (totalWords > 0) fallbackOpenCount.toDouble() * 100.0 / totalWords else 0.0
        val avgPinchesPerWord: Double
            get() = if (totalWords > 0) actualPinches.toDouble() / totalWords else 0.0
    }

    private data class IterationRecord(
        val iteration: String,
        val description: String,
        val overallTop8Pct: Double,
        val startTop8Pct: Double,
        val midTop8Pct: Double,
        val centerHitPct: Double,
        val oovPct: Double,
        val wordCompPct: Double,
        val ksrPct: Double,
        val p99Ms: Double,
    )

    @Test
    fun `5000-word multi-domain typing simulation benchmark meets accuracy, completion, and latency gates`() {
        val corpusFile = resolveBenchmarkFile()
        val tokens = parseCorpus(corpusFile)
        val domainCounts = tokens.groupingBy { it.domain }.eachCount()

        assertTrue(tokens.size >= 5000, "Expected >= 5,000 benchmark words, got ${tokens.size}")
        assertTrue(domainCounts.size >= 3, "Expected 3 benchmark domains, got ${domainCounts.keys}")

        val engine = loadProductionEngine()

        // Warm up JVM JIT on synthetic unrelated prefixes so P99 reflects steady-state XR frame latency.
        warmUp(engine)

        engine.resetSessionCache()
        val passA = runPassA(engine, tokens)
        engine.resetSessionCache()
        val passB = runPassB(engine, tokens)

        val currentLabel = System.getProperty("benchmark.iteration") ?: CURRENT_ITERATION_LABEL
        val currentDesc = System.getProperty("benchmark.description") ?: CURRENT_ITERATION_DESC

        val currentRecord = IterationRecord(
            iteration = currentLabel,
            description = currentDesc,
            overallTop8Pct = passA.top8SuccessPct,
            startTop8Pct = passA.startSuccessPct,
            midTop8Pct = passA.midSuccessPct,
            centerHitPct = passA.centerHitPct,
            oovPct = passA.oovRatePct,
            wordCompPct = passB.wordCompletionRatePct,
            ksrPct = passB.ksrPct,
            p99Ms = passA.p99LatencyMs,
        )

        val history = ITERATION_HISTORY + currentRecord
        val report = buildMarkdownReport(
            corpusPath = corpusFile.path,
            domainCounts = domainCounts,
            passA = passA,
            passB = passB,
            history = history,
        )

        writeReports(report)
        println(report)

        // Exit Gate Assertions (including strict < 2.0ms desktop JVM P99 guardrail for < 5.0ms XR SoC)
        assertTrue(
            passA.totalWords >= 5000,
            "Gate 1 failed: expected >= 5,000 words, got ${passA.totalWords}",
        )
        assertTrue(
            passA.top8SuccessPct >= 88.0,
            "Gate 2a failed: Overall Top-8 Success Rate ${fmt(passA.top8SuccessPct)}% < 88.0%",
        )
        assertTrue(
            passA.midSuccessPct >= 92.0,
            "Gate 2b failed: Mid-Word Top-8 Success Rate ${fmt(passA.midSuccessPct)}% < 92.0%",
        )
        assertTrue(
            passA.startSuccessPct >= 70.0,
            "Gate 2c failed: Start-of-Word Top-8 Success Rate ${fmt(passA.startSuccessPct)}% < 70.0%",
        )
        assertTrue(
            passB.ksrPct >= 25.0,
            "Gate 3 failed: Keystroke Savings Rate ${fmt(passB.ksrPct)}% < 25.0%",
        )
        assertTrue(
            passA.p99LatencyMs < 2.0,
            "Gate 4 failed: P99 predict() latency ${fmt3(passA.p99LatencyMs)}ms >= 2.0ms JVM guardrail",
        )
    }

    private fun runPassA(engine: PredictionEngine, tokens: List<CorpusToken>): PassAMetrics {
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
        val missCounts = HashMap<String, Int>(2048)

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

            if (!engine.containsWord(word)) {
                oovWords++
            }

            val effPrev2 = if (previousWord != null && previousWord2 == null && prevWasSentenceStart) {
                TrieBigramEngine.BOS_TOKEN
            } else {
                previousWord2
            }

            for (i in word.indices) {
                val prefix = word.substring(0, i)
                val expected = word[i]

                val t0 = System.nanoTime()
                val prediction = engine.predict(
                    prefix = prefix,
                    previousWord = previousWord,
                    previousWord2 = effPrev2,
                    isSentenceStart = token.isSentenceStart,
                )
                val dt = System.nanoTime() - t0
                latenciesNs.add(dt)

                val fingerLetters = prediction.fingerLetters
                val hit = expected in fingerLetters.values
                val centerHit = fingerLetters[rightIndex] == expected || fingerLetters[leftIndex] == expected

                totalChars++
                dChars[token.domain] = (dChars[token.domain] ?: 0) + 1
                if (hit) {
                    top8Hits++
                    dHits[token.domain] = (dHits[token.domain] ?: 0) + 1
                } else {
                    val ctx = if (prefix.isEmpty()) {
                        "prev=${previousWord ?: "<BOS>"} | prefix=\"\" -> '$expected'"
                    } else {
                        "prefix=\"$prefix\" -> '$expected'"
                    }
                    missCounts[ctx] = (missCounts[ctx] ?: 0) + 1
                }
                if (centerHit) centerHits++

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

        latenciesNs.sort()
        val avgMs = latenciesNs.average() / 1_000_000.0
        val p95Ms = percentileNs(latenciesNs, 0.95) / 1_000_000.0
        val p99Ms = percentileNs(latenciesNs, 0.99) / 1_000_000.0

        val domainStats = dWords.keys.sorted().associateWith { d ->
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

        val topMissed = missCounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(15)
            .map { it.key to it.value }

        return PassAMetrics(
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
            domainStats = domainStats,
            topMissedCases = topMissed,
        )
    }

    private fun runPassB(engine: PredictionEngine, tokens: List<CorpusToken>): PassBMetrics {
        var totalChars = 0
        var completionsUsed = 0
        var completedAt0 = 0
        var completedAt1 = 0
        var completedAt2 = 0
        var completedAt3Plus = 0
        var charsTypedBeforeCompletionSum = 0L
        var totalCharsTypedInPassB = 0L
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
            totalChars += word.length

            val effPrev2 = if (previousWord != null && previousWord2 == null && prevWasSentenceStart) {
                TrieBigramEngine.BOS_TOKEN
            } else {
                previousWord2
            }

            for (i in word.indices) {
                val prefix = word.substring(0, i)
                val prediction = engine.predict(
                    prefix = prefix,
                    previousWord = previousWord,
                    previousWord2 = effPrev2,
                    isSentenceStart = token.isSentenceStart,
                )

                // Whenever topWord == targetWord (with >= 1 char remaining), trigger thumb-to-thumb CompleteWord.
                if (prediction.topWord == word) {
                    completionsUsed++
                    charsTypedBeforeCompletionSum += i.toLong()
                    when (i) {
                        0 -> completedAt0++
                        1 -> completedAt1++
                        2 -> completedAt2++
                        else -> completedAt3Plus++
                    }
                    break
                }

                val expected = word[i]
                if (expected !in prediction.fingerLetters.values) {
                    fallbackOpenCount++
                }
                totalCharsTypedInPassB++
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

        val baselinePinches = totalChars.toLong() + tokens.size.toLong()
        val actualPinches = totalCharsTypedInPassB + tokens.size.toLong()
        val pinchesSaved = baselinePinches - actualPinches

        return PassBMetrics(
            totalWords = tokens.size,
            totalChars = totalChars,
            completionsUsed = completionsUsed,
            completedAt0 = completedAt0,
            completedAt1 = completedAt1,
            completedAt2 = completedAt2,
            completedAt3Plus = completedAt3Plus,
            charsTypedBeforeCompletionSum = charsTypedBeforeCompletionSum,
            totalCharsTypedInPassB = totalCharsTypedInPassB,
            baselinePinches = baselinePinches,
            actualPinches = actualPinches,
            pinchesSaved = pinchesSaved,
            fallbackOpenCount = fallbackOpenCount,
        )
    }

    private fun warmUp(engine: PredictionEngine) {
        when (engine) {
            is EnsembleNeuralHybridEngine -> engine.warmUp(iterations = 40)
            is StatefulGruHybridEngine -> engine.warmUp(iterations = 48)
            is NeuralHybridPredictionEngine -> engine.warmUp(iterations = 40)
        }
        val samplePrefixes = listOf("", "a", "th", "pro", "com", "xzq", "in", "re", "st", "wh")
        val samplePrev = listOf(null, "the", "in", "to", "i", "we", "and")
        repeat(600) { iter ->
            engine.predict(
                prefix = samplePrefixes[iter % samplePrefixes.size],
                previousWord = samplePrev[iter % samplePrev.size],
                previousWord2 = samplePrev[(iter + 2) % samplePrev.size],
                isSentenceStart = iter % 5 == 0,
            )
        }
    }

    private fun loadProductionEngine(): PredictionEngine {
        val wordsFile = resolveRawFile("words_en.txt")
        val bigramsFile = resolveRawFile("bigrams_en.txt")
        val trigramsFile = resolveOptionalRawFile("trigrams_en.txt")
        val priorsFile = resolveOptionalRawFile("first_char_priors_en.txt")
        val charNgramsFile = resolveOptionalRawFile("char_ngrams_en.txt")
        val baseEngine = FileInputStream(wordsFile).use { w ->
            FileInputStream(bigramsFile).use { b ->
                val tStream = trigramsFile?.let { FileInputStream(it) }
                val pStream = priorsFile?.let { FileInputStream(it) }
                val cStream = charNgramsFile?.let { FileInputStream(it) }
                try {
                    TrieBigramEngine.fromStreams(
                        wordsStream = w,
                        bigramsStream = b,
                        trigramsStream = tStream,
                        firstCharPriorsStream = pStream,
                        charNgramsStream = cStream,
                    )
                } finally {
                    tStream?.close()
                    pStream?.close()
                    cStream?.close()
                }
            }
        }
        baseEngine.enableSessionCache = true

        val pythiaOnnx = resolveOptionalRawFile("xr_pythia14m_int8.onnx")
        val pythiaVocab = resolveOptionalRawFile("pythia14m_vocab.txt")
        val pythiaHead = resolveOptionalRawFile("pythia14m_head_words.txt")
        if (pythiaOnnx != null && pythiaVocab != null && pythiaHead != null) {
            return FileInputStream(pythiaOnnx).use { mStream ->
                FileInputStream(pythiaVocab).use { vStream ->
                    FileInputStream(pythiaHead).use { hStream ->
                        PythiaKvHybridEngine.fromStreams(
                            baseEngine = baseEngine,
                            onnxStream = mStream,
                            vocabStream = vStream,
                            headWordsStream = hStream,
                            numLayers = 6,
                            numHeads = 4,
                            headDim = 32,
                            maxCtx = 84,
                        )
                    }
                }
            }
        }

        val gruOnnx = resolveOptionalRawFile("xr_gru_context_int8.onnx")
        val gruVocab = resolveOptionalRawFile("gru_input_vocab.txt")
        val gruSuf = resolveOptionalRawFile("gru_suffix_vocab.txt")
        val gruHead = resolveOptionalRawFile("gru_head_words.txt")

        val trfOnnx = resolveOptionalRawFile("xr_next_context_int8.onnx")
        if (gruOnnx != null && trfOnnx != null && gruVocab != null && gruSuf != null && gruHead != null) {
            return FileInputStream(gruOnnx).use { gStream ->
                FileInputStream(trfOnnx).use { tStream ->
                    FileInputStream(gruVocab).use { vStream ->
                        FileInputStream(gruSuf).use { sStream ->
                            FileInputStream(gruHead).use { hStream ->
                                EnsembleNeuralHybridEngine.fromStreams(
                                    baseEngine = baseEngine,
                                    gruOnnxStream = gStream,
                                    trfOnnxStream = tStream,
                                    inputVocabStream = vStream,
                                    suffixVocabStream = sStream,
                                    headWordsStream = hStream,
                                    gruWeight = 0.58,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (gruOnnx != null && gruVocab != null && gruSuf != null && gruHead != null) {
            return FileInputStream(gruOnnx).use { mStream ->
                FileInputStream(gruVocab).use { vStream ->
                    FileInputStream(gruSuf).use { sStream ->
                        FileInputStream(gruHead).use { hStream ->
                            StatefulGruHybridEngine.fromStreams(
                                baseEngine = baseEngine,
                                onnxModelStream = mStream,
                                inputVocabStream = vStream,
                                suffixVocabStream = sStream,
                                headWordsStream = hStream,
                            )
                        }
                    }
                }
            }
        }
        return baseEngine
    }

    private fun resolveRawFile(name: String): File =
        resolveOptionalRawFile(name)
            ?: error("Could not locate raw resource $name from ${File(".").absolutePath}")

    private fun resolveOptionalRawFile(name: String): File? {
        val candidates = listOf(
            File("src/main/res/raw/$name"),
            File("app/src/main/res/raw/$name"),
        )
        return candidates.firstOrNull { it.isFile }
    }

    private fun resolveBenchmarkFile(): File {
        val candidates = listOf(
            File("src/test/resources/benchmark_5000_words.txt"),
            File("app/src/test/resources/benchmark_5000_words.txt"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate benchmark_5000_words.txt from ${File(".").absolutePath}")
    }

    private fun parseCorpus(file: File): List<CorpusToken> {
        val result = ArrayList<CorpusToken>(6000)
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
                    result.add(
                        CorpusToken(
                            domain = currentDomain,
                            word = cleaned,
                            isSentenceStart = nextIsSentenceStart,
                        ),
                    )
                    nextIsSentenceStart = false
                }
                if (endsSentence) {
                    nextIsSentenceStart = true
                }
            }
        }
        return result
    }

    private fun writeReports(markdown: String) {
        val targets = listOf(
            File("build/reports/prediction_benchmark.md"),
            File("../build/reports/prediction_benchmark.md"),
        )
        for (target in targets) {
            val canonical = target.canonicalFile
            if (!canonical.path.startsWith(File("/home/antigravity").canonicalPath)) continue
            canonical.parentFile?.mkdirs()
            canonical.writeText(markdown)
        }
    }

    private fun buildMarkdownReport(
        corpusPath: String,
        domainCounts: Map<String, Int>,
        passA: PassAMetrics,
        passB: PassBMetrics,
        history: List<IterationRecord>,
    ): String = buildString {
        appendLine("# 8-Finger Dynamic Predictive Spatial Keyboard — 5,000-Word Benchmark Report")
        appendLine()
        appendLine("- **Corpus:** `$corpusPath` (**${passA.totalWords}** words, **${passA.totalChars}** characters)")
        appendLine(
            "- **Domain Breakdown:** " + domainCounts.entries.sortedBy { it.key }
                .joinToString(", ") { "${it.key}: ${it.value} words" },
        )
        appendLine()

        appendLine("## Iteration History")
        appendLine()
        appendLine("| Iteration | Upgrade Summary | Overall Top-8 | Start-of-Word | Mid-Word | Center-Scan (#1/#2) | OOV | Word Comp % | KSR % | P99 Latency |")
        appendLine("| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |")
        for (rec in history) {
            appendLine(
                "| ${rec.iteration} | ${rec.description} | ${fmt(rec.overallTop8Pct)}% | ${fmt(rec.startTop8Pct)}% | ${fmt(rec.midTop8Pct)}% | ${fmt(rec.centerHitPct)}% | ${fmt(rec.oovPct)}% | ${fmt(rec.wordCompPct)}% | ${fmt(rec.ksrPct)}% | ${fmt3(rec.p99Ms)} ms |",
            )
        }
        appendLine()

        appendLine("## Pass A — Pure Character-by-Character (Raw Predictor Stress Test)")
        appendLine()
        appendLine("| Metric | Value | Gate |")
        appendLine("| --- | ---: | --- |")
        appendLine("| Total Words Evaluated | ${passA.totalWords} | >= 5,000 |")
        appendLine("| Total Characters Evaluated | ${passA.totalChars} | — |")
        appendLine("| Out-of-Vocabulary (OOV) Words | ${passA.oovWords} (${fmt(passA.oovRatePct)}%) | — |")
        appendLine("| **Overall Top-8 Success Rate** | **${fmt(passA.top8SuccessPct)}%** (${passA.top8Hits} / ${passA.totalChars}) | >= 88.0% |")
        appendLine("| Failure / Fallback Rate | ${fmt(passA.failureRatePct)}% (${passA.failureCount} misses) | — |")
        appendLine("| Center-Scan Hit Rate (R-Idx #1 + L-Idx #2) | ${fmt(passA.centerHitPct)}% (${passA.centerHits} / ${passA.totalChars}) | — |")
        appendLine("| **Start-of-Word Top-8 Success Rate** | **${fmt(passA.startSuccessPct)}%** (${passA.startHits} / ${passA.startTotal}) | >= 70.0% |")
        appendLine("| **Mid-Word Top-8 Success Rate** | **${fmt(passA.midSuccessPct)}%** (${passA.midHits} / ${passA.midTotal}) | >= 92.0% |")
        appendLine("| Average `predict()` Latency | ${fmt3(passA.avgLatencyMs)} ms | — |")
        appendLine("| P95 `predict()` Latency | ${fmt3(passA.p95LatencyMs)} ms | — |")
        appendLine("| **P99 `predict()` Latency** | **${fmt3(passA.p99LatencyMs)} ms** | < 2.0 ms (JVM) / < 5.0 ms (XR) |")
        appendLine()

        appendLine("### Pass A Breakdown by Domain")
        appendLine()
        appendLine("| Domain | Words | Chars | Overall Top-8 | Start-of-Word | Mid-Word |")
        appendLine("| --- | ---: | ---: | ---: | ---: | ---: |")
        for ((domain, st) in passA.domainStats) {
            appendLine(
                "| $domain | ${st.words} | ${st.chars} | ${fmt(pct(st.top8Hits, st.chars))}% | ${fmt(pct(st.startHits, st.startTotal))}% | ${fmt(pct(st.midHits, st.midTotal))}% |",
            )
        }
        appendLine()

        appendLine("## Pass B — Realistic Typing (With Thumb-to-Thumb Word Completion)")
        appendLine()
        appendLine("| Metric | Value | Gate |")
        appendLine("| --- | ---: | --- |")
        appendLine("| Predictive Word Completions Used | ${passB.completionsUsed} / ${passB.totalWords} | Reported |")
        appendLine("| **Word Completion Rate** | **${fmt(passB.wordCompletionRatePct)}%** | Reported |")
        appendLine("| Completed at 0 letters (Next-Word) | ${passB.completedAt0} (${fmt(pct(passB.completedAt0, passB.totalWords))}%) | — |")
        appendLine("| Completed at 1 letter | ${passB.completedAt1} (${fmt(pct(passB.completedAt1, passB.totalWords))}%) | — |")
        appendLine("| Completed at 2 letters | ${passB.completedAt2} (${fmt(pct(passB.completedAt2, passB.totalWords))}%) | — |")
        appendLine("| Completed at 3+ letters | ${passB.completedAt3Plus} (${fmt(pct(passB.completedAt3Plus, passB.totalWords))}%) | — |")
        appendLine("| Average Characters Typed Before Completion | ${fmt(passB.avgCharsBeforeCompletion)} chars | — |")
        appendLine("| Baseline Gestures (Chars + Spaces) | ${passB.baselinePinches} | — |")
        appendLine("| Actual Gestures Used | ${passB.actualPinches} | — |")
        appendLine("| Total Pinches Saved | ${passB.pinchesSaved} | — |")
        appendLine("| **Keystroke Savings Rate (KSR)** | **${fmt(passB.ksrPct)}%** | >= 25.0% |")
        appendLine("| Effective `ABC` Fallback Opens | ${passB.fallbackOpenCount} (${fmt(passB.effectiveFallbackPer100Words)} per 100 words) | — |")
        appendLine("| Average Pinches per Word | ${fmt(passB.avgPinchesPerWord)} | — |")
        appendLine()

        appendLine("## Top 15 Most Frequently Missed Cases (Pass A)")
        appendLine()
        appendLine("| Rank | Context + Prefix -> Expected Char | Miss Count |")
        appendLine("| ---: | --- | ---: |")
        passA.topMissedCases.forEachIndexed { idx, (label, count) ->
            appendLine("| ${idx + 1} | `$label` | $count |")
        }
    }

    private fun percentileNs(sorted: List<Long>, q: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(sorted.size * q).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    companion object {
        private const val CURRENT_ITERATION_LABEL = "Frozen Active (Pythia-14m KV)"
        private const val CURRENT_ITERATION_DESC = "4.22 MB INT8 Pythia-14m (cased rotated-KV, 20.5k vocab w/ contractions, direct-buffer ORT) + 35k KN Trie + Bayesian Cache"
        private val ITERATION_HISTORY: List<IterationRecord> = listOf(
            IterationRecord(
                iteration = "Iter 0 (Baseline)",
                description = "5k unigrams + 1.8k bigrams TrieBigramEngine",
                overallTop8Pct = 85.25,
                startTop8Pct = 61.83,
                midTop8Pct = 90.79,
                centerHitPct = 57.67,
                oovPct = 22.30,
                wordCompPct = 55.48,
                ksrPct = 20.74,
                p99Ms = 0.060,
            ),
            IterationRecord(
                iteration = "Iter 1",
                description = "30k wordfreq + 60k KN bigrams + 45k KN trigrams + <bos>/first-char priors",
                overallTop8Pct = 90.69,
                startTop8Pct = 64.87,
                midTop8Pct = 96.80,
                centerHitPct = 66.44,
                oovPct = 2.88,
                wordCompPct = 71.09,
                ksrPct = 27.08,
                p99Ms = 0.216,
            ),
            IterationRecord(
                iteration = "Iter 2",
                description = "35k vocab + Norvig Web 1T + balanced NLTK + char 5-gram backoff + causal session cache",
                overallTop8Pct = 91.76,
                startTop8Pct = 66.34,
                midTop8Pct = 97.78,
                centerHitPct = 69.01,
                oovPct = 2.13,
                wordCompPct = 73.23,
                ksrPct = 30.24,
                p99Ms = 0.800,
            ),
            IterationRecord(
                iteration = "Iter 3 (Hybrid ONNX)",
                description = "2.18 MB INT8 2L-H128 causal bert-tiny ONNX + 35k KN Trie + Char 5-gram + 256-word Session Cache",
                overallTop8Pct = 92.12,
                startTop8Pct = 68.05,
                midTop8Pct = 97.82,
                centerHitPct = 69.87,
                oovPct = 2.13,
                wordCompPct = 74.11,
                ksrPct = 31.03,
                p99Ms = 1.166,
            ),
            IterationRecord(
                iteration = "Iter 4 (Distilled 4L ONNX)",
                description = "3.17 MB INT8 4L-H128 distilgpt2-distilled multi-sentence [SEP] ONNX + Bayesian Session Cache + 35k KN Trie",
                overallTop8Pct = 92.26,
                startTop8Pct = 68.42,
                midTop8Pct = 97.89,
                centerHitPct = 69.77,
                oovPct = 2.13,
                wordCompPct = 74.73,
                ksrPct = 31.49,
                p99Ms = 1.624,
            ),
            IterationRecord(
                iteration = "Iter 5 (Stateful 2L-GRU Ep1)",
                description = "4.53 MB INT8 Stateful T=1 2L-GRU H=448 (4.2M modern tokens, Ep1) + Modern KN Trie + Bayesian Cache",
                overallTop8Pct = 92.28,
                startTop8Pct = 68.92,
                midTop8Pct = 97.81,
                centerHitPct = 69.58,
                oovPct = 2.13,
                wordCompPct = 75.29,
                ksrPct = 31.78,
                p99Ms = 1.262,
            ),
            IterationRecord(
                iteration = "Iter 6 (Stateful 2L-GRU Ep2)",
                description = "4.53 MB INT8 Stateful T=1 2L-GRU H=448 (8.7M modern tokens, Ep2, neuralW=0.78) + Modern KN Trie + Bayesian Cache",
                overallTop8Pct = 92.31,
                startTop8Pct = 69.12,
                midTop8Pct = 97.80,
                centerHitPct = 69.83,
                oovPct = 2.13,
                wordCompPct = 75.56,
                ksrPct = 32.04,
                p99Ms = 1.029,
            ),
            IterationRecord(
                iteration = "Iter 7 (GPT-2 Distilled 2L-GRU)",
                description = "4.53 MB INT8 Stateful T=1 2L-GRU H=448 + GPT-2 (124M) dual-head KL distillation + Modern KN Trie + Bayesian Cache",
                overallTop8Pct = 92.34,
                startTop8Pct = 69.18,
                midTop8Pct = 97.81,
                centerHitPct = 69.79,
                oovPct = 2.13,
                wordCompPct = 75.33,
                ksrPct = 31.76,
                p99Ms = 0.909,
            ),
            IterationRecord(
                iteration = "Iter 8 (GRU+Trf Ensemble)",
                description = "GPT-2-distilled Stateful 2L-GRU (4.53MB) + Modern 2L-H128 bert-tiny Trf (2.25MB) + 35k KN Trie + Bayesian Cache",
                overallTop8Pct = 92.39,
                startTop8Pct = 69.36,
                midTop8Pct = 97.83,
                centerHitPct = 70.03,
                oovPct = 2.13,
                wordCompPct = 75.60,
                ksrPct = 32.01,
                p99Ms = 1.546,
            ),
            IterationRecord(
                iteration = "Iter 9 (Pythia-14m KV Baseline)",
                description = "4.22 MB INT8 Pythia-14m (300B-token pretrained, cased rotated-KV, 3072 word head->26, direct-buffer ORT) + 35k KN Trie + Bayesian Cache",
                overallTop8Pct = 92.73,
                startTop8Pct = 70.31,
                midTop8Pct = 98.03,
                centerHitPct = 70.97,
                oovPct = 2.13,
                wordCompPct = 77.30,
                ksrPct = 33.79,
                p99Ms = 1.449,
            ),
            IterationRecord(
                iteration = "Iter 10 (Stretch 1: FT Pythia-14m)",
                description = "4.22 MB INT8 Dual-Objective Fine-Tuned Pythia-14m (LM CE + direct 26-letter NLL on modern English) + 35k KN Trie + Bayesian Cache",
                overallTop8Pct = 92.70,
                startTop8Pct = 70.12,
                midTop8Pct = 98.04,
                centerHitPct = 70.66,
                oovPct = 2.13,
                wordCompPct = 76.79,
                ksrPct = 33.41,
                p99Ms = 1.366,
            ),
            IterationRecord(
                iteration = "Iter 11 (Stretch 2: Pythia-31m KV)",
                description = "9.05 MB INT8 Pythia-31m (L=6 H=256 A=8, cased rotated-KV; INT8 outlier loss on letters) + 35k KN Trie + Bayesian Cache",
                overallTop8Pct = 92.48,
                startTop8Pct = 69.05,
                midTop8Pct = 98.03,
                centerHitPct = 70.85,
                oovPct = 2.13,
                wordCompPct = 77.06,
                ksrPct = 34.00,
                p99Ms = 1.997,
            ),
            IterationRecord(
                iteration = "Iter 12 (Stretch 3: Pythia-14m+GRU Ensemble)",
                description = "INT8 Pythia-14m (4.22MB, contraction BPE) + GPT-2-distilled Stateful 2L-GRU (4.53MB, 60/40 blend) + 35k KN Trie + Bayesian Cache",
                overallTop8Pct = 92.69,
                startTop8Pct = 70.30,
                midTop8Pct = 97.99,
                centerHitPct = 71.05,
                oovPct = 2.13,
                wordCompPct = 77.48,
                ksrPct = 33.81,
                p99Ms = 1.980,
            ),
        )

        private fun pct(num: Int, den: Int): Double = if (den > 0) num.toDouble() * 100.0 / den else 0.0
        private fun pct(num: Long, den: Long): Double = if (den > 0L) num.toDouble() * 100.0 / den else 0.0
        private fun fmt(v: Double): String = String.format(Locale.US, "%.2f", v)
        private fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", v)
    }
}
