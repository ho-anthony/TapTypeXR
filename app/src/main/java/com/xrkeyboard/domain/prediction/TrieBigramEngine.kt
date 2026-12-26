package com.xrkeyboard.domain.prediction

import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.PredictionState
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import kotlin.math.exp

/**
 * Pure Kotlin Trie + Interpolated Kneser-Ney Bigram/Trigram + Character 5-gram Backoff +
 * In-Session Adaptive Cache predictive engine for the 8-finger dynamic spatial keyboard.
 *
 * Precomputes per-node base probability sums and top-K candidates so that [predict]
 * runs in sub-millisecond time (< 0.25ms P99 on JVM, well inside the 5.0ms XR budget).
 */
class TrieBigramEngine(
    words: List<Pair<String, Long>>,
    bigrams: Map<String, Map<String, Long>> = emptyMap(),
    trigrams: Map<Pair<String, String>, Map<String, Long>> = emptyMap(),
    firstCharPriors: Map<String, DoubleArray> = emptyMap(),
    charNgrams: Map<String, List<Pair<Int, Double>>> = emptyMap(),
    var enableSessionCache: Boolean = true,
) : PredictionEngine {

    private data class WordEntry(val word: String, val score: Double)

    private data class KnContext(
        val lambda: Double,
        val entries: List<Pair<String, Double>>, // (nextWord, discountedProb)
        val entryMap: Map<String, Double>,
    )

    private data class SessionWordStat(
        var count: Int,
        var lastStep: Int,
    )

    private class TrieNode {
        val children: Array<TrieNode?> = arrayOfNulls(ALPHABET_SIZE)
        var word: String? = null
        var baseProb: Double = 0.0
        var subtreeBaseSum: Double = 0.0
        var topWords: List<WordEntry> = emptyList()
    }

    private val root = TrieNode()
    private val wordBaseProbs: Map<String, Double>
    private val bigramContexts: Map<String, KnContext>
    private val trigramContexts: Map<Pair<String, String>, KnContext>
    private val normalizedFirstCharPriors: Map<String, DoubleArray>
    private val charNgramTable: Map<String, List<Pair<Int, Double>>>

    // Lightweight bounded in-session adaptive cache (causal online updates only).
    private var sessionStep: Int = 0
    private val recentWindow = ArrayDeque<String>(SESSION_WINDOW_SIZE + 1)
    private val sessionUnigrams = HashMap<String, SessionWordStat>()
    private val sessionBigrams = HashMap<String, HashMap<String, SessionWordStat>>()
    private val sessionTrigrams = HashMap<Pair<String, String>, HashMap<String, SessionWordStat>>()

    init {
        val normalizedWords = HashMap<String, Long>(words.size * 2)
        for ((rawWord, freq) in words) {
            if (freq <= 0L) continue
            val word = normalizeToken(rawWord) ?: continue
            val existing = normalizedWords[word]
            normalizedWords[word] = if (existing == null) freq else maxOf(existing, freq)
        }

        // Compute Kneser-Ney continuation counts N1+(*, w) from observed bigrams.
        val continuationCounts = HashMap<String, Int>(normalizedWords.size)
        var totalContinuationPairs = 0L

        val filteredBigrams = HashMap<String, MutableMap<String, Long>>(bigrams.size)
        for ((rawPrev, nextMap) in bigrams) {
            val prev = normalizeContextToken(rawPrev) ?: continue
            val validInner = HashMap<String, Long>(nextMap.size)
            for ((rawNext, count) in nextMap) {
                if (count <= 0L) continue
                val next = normalizeToken(rawNext) ?: continue
                if (next !in normalizedWords) continue
                val prevCount = validInner[next]
                if (prevCount == null) {
                    continuationCounts[next] = (continuationCounts[next] ?: 0) + 1
                    totalContinuationPairs++
                    validInner[next] = count
                } else {
                    validInner[next] = prevCount + count
                }
            }
            if (validInner.isNotEmpty()) {
                filteredBigrams[prev] = validInner
            }
        }

        var totalUnigramFreq = 0.0
        for (freq in normalizedWords.values) {
            totalUnigramFreq += freq.toDouble()
        }
        if (totalUnigramFreq <= 0.0) totalUnigramFreq = 1.0

        val useKnContinuation = totalContinuationPairs >= 100L
        val baseMap = HashMap<String, Double>(normalizedWords.size * 2)
        for ((word, freq) in normalizedWords) {
            val pUni = freq.toDouble() / totalUnigramFreq
            val pBase = if (useKnContinuation) {
                val pCont = (continuationCounts[word] ?: 0).toDouble() / totalContinuationPairs.toDouble()
                0.70 * pUni + 0.30 * pCont
            } else {
                pUni
            }
            baseMap[word] = pBase
            insertWord(word, pBase)
        }
        wordBaseProbs = baseMap

        // Precompute subtreeBaseSum and top-K words bottom-up for every TrieNode.
        computeSubtreeStats(root)

        // Build Interpolated Kneser-Ney bigram tables.
        val builtBigrams = HashMap<String, KnContext>(filteredBigrams.size * 2)
        for ((prev, nextMap) in filteredBigrams) {
            var total = 0.0
            for (c in nextMap.values) total += c.toDouble()
            if (total <= 0.0) continue

            val discount = if (total > 2.0) KN_DISCOUNT_2 else 0.25
            val uniqueCount = nextMap.size.toDouble()
            val rawLambda = (discount * uniqueCount) / total
            val lambda = rawLambda.coerceIn(0.06, 0.92)
            val scale = 1.0 - lambda

            val entries = ArrayList<Pair<String, Double>>(nextMap.size)
            var discSum = 0.0
            for ((next, c) in nextMap) {
                val d = maxOf(c.toDouble() - discount, 0.05)
                discSum += d
                entries.add(next to d)
            }
            val normDenom = if (discSum > 0.0) discSum else 1.0
            val normalizedEntries = entries
                .map { (w, d) -> w to (scale * (d / normDenom)) }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            val entryMap = HashMap<String, Double>(normalizedEntries.size * 2)
            for ((w, p) in normalizedEntries) entryMap[w] = p
            builtBigrams[prev] = KnContext(lambda = lambda, entries = normalizedEntries, entryMap = entryMap)
        }
        bigramContexts = builtBigrams

        // Build Interpolated Kneser-Ney trigram tables.
        val builtTrigrams = HashMap<Pair<String, String>, KnContext>(trigrams.size * 2)
        for ((rawKey, nextMap) in trigrams) {
            val p2 = normalizeContextToken(rawKey.first) ?: continue
            val p1 = normalizeToken(rawKey.second) ?: continue
            var total = 0.0
            val valid = HashMap<String, Long>(nextMap.size)
            for ((rawNext, count) in nextMap) {
                if (count <= 0L) continue
                val next = normalizeToken(rawNext) ?: continue
                if (next !in normalizedWords) continue
                valid[next] = (valid[next] ?: 0L) + count
                total += count.toDouble()
            }
            if (valid.isEmpty() || total <= 0.0) continue

            val discount = KN_DISCOUNT_3
            val rawLambda = (discount * valid.size.toDouble()) / total
            val lambda = rawLambda.coerceIn(0.12, 0.90)
            val scale = 1.0 - lambda

            var discSum = 0.0
            val tmp = ArrayList<Pair<String, Double>>(valid.size)
            for ((w, c) in valid) {
                val d = maxOf(c.toDouble() - discount, 0.05)
                discSum += d
                tmp.add(w to d)
            }
            val normDenom = if (discSum > 0.0) discSum else 1.0
            val normalizedEntries = tmp
                .map { (w, d) -> w to (scale * (d / normDenom)) }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
            val entryMap = HashMap<String, Double>(normalizedEntries.size * 2)
            for ((w, p) in normalizedEntries) entryMap[w] = p
            builtTrigrams[p2 to p1] = KnContext(lambda = lambda, entries = normalizedEntries, entryMap = entryMap)
        }
        trigramContexts = builtTrigrams

        // Normalize empirical first-character priors P(firstChar | prev1) and P(firstChar | prev2|prev1).
        val normPriors = HashMap<String, DoubleArray>(firstCharPriors.size * 2)
        for ((rawKey, arr) in firstCharPriors) {
            if (arr.size != ALPHABET_SIZE) continue
            val key = normalizePriorKey(rawKey) ?: continue
            var sum = 0.0
            for (v in arr) if (v > 0.0) sum += v
            if (sum > 0.0) {
                val probs = DoubleArray(ALPHABET_SIZE) { i -> maxOf(arr[i], 0.0) / sum }
                normPriors[key] = probs
            }
        }
        normalizedFirstCharPriors = normPriors
        charNgramTable = charNgrams
    }

    override fun containsWord(word: String): Boolean {
        val norm = normalizeToken(word) ?: return false
        return norm in wordBaseProbs
    }

    override fun recordCommittedWord(
        word: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ) {
        if (!enableSessionCache) return
        val normWord = normalizeToken(word) ?: return
        sessionStep++

        recentWindow.addLast(normWord)
        val stat = sessionUnigrams[normWord]
        if (stat == null) {
            sessionUnigrams[normWord] = SessionWordStat(count = 1, lastStep = sessionStep)
        } else {
            stat.count++
            stat.lastStep = sessionStep
        }
        if (recentWindow.size > SESSION_WINDOW_SIZE) {
            val evicted = recentWindow.removeFirst()
            val evStat = sessionUnigrams[evicted]
            if (evStat != null) {
                evStat.count--
                if (evStat.count <= 0) {
                    sessionUnigrams.remove(evicted)
                }
            }
        }

        val effPrev1 = when {
            !previousWord.isNullOrBlank() -> normalizeContextToken(previousWord)
            isSentenceStart -> BOS_TOKEN
            else -> null
        }
        if (effPrev1 != null) {
            val inner = sessionBigrams.getOrPut(effPrev1) { HashMap() }
            val biStat = inner[normWord]
            if (biStat == null) {
                inner[normWord] = SessionWordStat(count = 1, lastStep = sessionStep)
            } else {
                biStat.count++
                biStat.lastStep = sessionStep
            }

            val effPrev2 = when {
                !previousWord2.isNullOrBlank() -> normalizeContextToken(previousWord2)
                else -> null
            }
            if (effPrev2 != null) {
                val triInner = sessionTrigrams.getOrPut(effPrev2 to effPrev1) { HashMap() }
                val triStat = triInner[normWord]
                if (triStat == null) {
                    triInner[normWord] = SessionWordStat(count = 1, lastStep = sessionStep)
                } else {
                    triStat.count++
                    triStat.lastStep = sessionStep
                }
            }
        }
    }

    override fun resetSessionCache() {
        sessionStep = 0
        recentWindow.clear()
        sessionUnigrams.clear()
        sessionBigrams.clear()
        sessionTrigrams.clear()
    }

    /**
     * Backwards-compatible 2-parameter overload for existing callers and unit tests.
     */
    fun predict(prefix: String, previousWord: String? = null): PredictionState =
        predict(
            prefix = prefix,
            previousWord = previousWord,
            previousWord2 = null,
            isSentenceStart = false,
        )

    override fun predict(
        prefix: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ): PredictionState = predictWithNeuralContext(
        prefix = prefix,
        previousWord = previousWord,
        previousWord2 = previousWord2,
        isSentenceStart = isSentenceStart,
        neuralFirstLetterProbs = null,
        neuralTopWords = null,
    )

    /**
     * Core prediction entry point that blends Trie + Interpolated Kneser-Ney + Char 5-gram
     * backoff + In-Session Adaptive Cache with optional neural context probabilities computed
     * once per word boundary by [NeuralHybridPredictionEngine].
     */
    fun predictWithNeuralContext(
        prefix: String,
        previousWord: String? = null,
        previousWord2: String? = null,
        isSentenceStart: Boolean = false,
        neuralFirstLetterProbs: DoubleArray? = null,
        neuralTopWords: List<Pair<String, Double>>? = null,
        neuralLetterWeight: Double = 0.78,
        neuralWordWeight: Double = 1.15,
    ): PredictionState {
        val normPrefix = prefix.trim().lowercase()
        val normPrev1 = previousWord?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val normPrev2 = previousWord2?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val effectivePrev1 = when {
            normPrev1 != null -> normPrev1
            isSentenceStart -> BOS_TOKEN
            else -> null
        }
        val effectivePrev2 = when {
            normPrev2 != null -> normPrev2
            normPrev1 != null && isSentenceStart -> BOS_TOKEN
            else -> null
        }

        val prefixNode = findNode(normPrefix)
        val charScores = DoubleArray(ALPHABET_SIZE)
        val prefixLen = normPrefix.length

        if (prefixNode == null) {
            if (enableSessionCache && sessionStep > 0) {
                applySessionCharBoost(charScores, normPrefix, effectivePrev1, effectivePrev2, oovOnly = true)
            }
            if (charNgramTable.isNotEmpty() && prefixLen > 0) {
                applyCharNgramBackoff(charScores, normPrefix, weight = 1.0)
            }
            val ranked = selectTopEightLetters(charScores)
            val sessionSuggestions = if (enableSessionCache && sessionStep > 0) {
                computeSessionOnlySuggestions(normPrefix, effectivePrev1, effectivePrev2)
            } else {
                emptyList()
            }
            return PredictionState(
                fingerLetters = mapLettersToFingers(ranked),
                topWord = sessionSuggestions.firstOrNull(),
                wordSuggestions = sessionSuggestions,
            )
        }

        val biCtx = effectivePrev1?.let { bigramContexts[it] }
        val triCtx = if (effectivePrev1 != null && effectivePrev2 != null) {
            trigramContexts[effectivePrev2 to effectivePrev1]
        } else {
            null
        }

        val lambda3 = triCtx?.lambda ?: 1.0
        val lambda2 = biCtx?.lambda ?: 1.0
        val baseScale = lambda3 * lambda2

        var positiveChildren = 0
        for (i in 0 until ALPHABET_SIZE) {
            val child = prefixNode.children[i]
            if (child != null && child.subtreeBaseSum > 0.0) {
                charScores[i] = baseScale * child.subtreeBaseSum
                positiveChildren++
            }
        }

        if (biCtx != null) {
            for ((nextWord, disc2) in biCtx.entries) {
                if (nextWord.length > prefixLen && nextWord.startsWith(normPrefix)) {
                    val idx = nextWord[prefixLen] - 'a'
                    if (idx in 0 until ALPHABET_SIZE) {
                        charScores[idx] += lambda3 * disc2
                    }
                }
            }
        }
        if (triCtx != null) {
            for ((nextWord, disc3) in triCtx.entries) {
                if (nextWord.length > prefixLen && nextWord.startsWith(normPrefix)) {
                    val idx = nextWord[prefixLen] - 'a'
                    if (idx in 0 until ALPHABET_SIZE) {
                        charScores[idx] += disc3
                    }
                }
            }
        }

        normalizeInPlace(charScores)

        // Start-of-word: blend unpruned empirical P(firstChar | prev1/prev2) and optional neural head.
        if (prefixLen == 0) {
            if (effectivePrev1 != null) {
                val emp2 = if (effectivePrev2 != null) {
                    normalizedFirstCharPriors["$effectivePrev2|$effectivePrev1"]
                } else {
                    null
                }
                val emp1 = normalizedFirstCharPriors[effectivePrev1]
                if (emp2 != null && emp1 != null) {
                    for (i in 0 until ALPHABET_SIZE) {
                        charScores[i] = 0.42 * charScores[i] + 0.34 * emp2[i] + 0.24 * emp1[i]
                    }
                } else if (emp2 != null) {
                    for (i in 0 until ALPHABET_SIZE) {
                        charScores[i] = 0.50 * charScores[i] + 0.50 * emp2[i]
                    }
                } else if (emp1 != null) {
                    val empWeight = if (triCtx != null) 0.45 else 0.58
                    val knWeight = 1.0 - empWeight
                    for (i in 0 until ALPHABET_SIZE) {
                        charScores[i] = knWeight * charScores[i] + empWeight * emp1[i]
                    }
                }
            }

            if (neuralFirstLetterProbs != null && neuralFirstLetterProbs.size == ALPHABET_SIZE) {
                normalizeInPlace(charScores)
                val neuralW = neuralLetterWeight.coerceIn(0.0, 1.0)
                val statW = 1.0 - neuralW
                for (i in 0 until ALPHABET_SIZE) {
                    charScores[i] = statW * charScores[i] + neuralW * neuralFirstLetterProbs[i]
                }
            }
        } else {
            // Mid-word: blend neural top-word continuation probabilities matching prefix (zero ONNX cost).
            if (neuralTopWords != null && neuralTopWords.isNotEmpty()) {
                val neuralMidChars = DoubleArray(ALPHABET_SIZE)
                var neuralSum = 0.0
                for ((word, prob) in neuralTopWords) {
                    if (word.length > prefixLen && word.startsWith(normPrefix)) {
                        val idx = word[prefixLen] - 'a'
                        if (idx in 0 until ALPHABET_SIZE) {
                            neuralMidChars[idx] += prob
                            neuralSum += prob
                        }
                    }
                }
                if (neuralSum > 0.0) {
                    val inv = 1.0 / neuralSum
                    // Stronger neural blend on 1-2 letter prefixes where sentence context disambiguates.
                    val blendW = if (prefixLen == 1) 0.44 else if (prefixLen == 2) 0.28 else 0.14
                    val statW = 1.0 - blendW
                    for (i in 0 until ALPHABET_SIZE) {
                        charScores[i] = statW * charScores[i] + blendW * (neuralMidChars[i] * inv)
                    }
                }
            }

            // Character 5..2-gram backoff when Trie branching is sparse.
            if (charNgramTable.isNotEmpty()) {
                val charBackoffWeight = when {
                    positiveChildren == 0 -> 1.0
                    positiveChildren < 4 -> 0.28
                    positiveChildren < 8 -> 0.10
                    else -> 0.02
                }
                applyCharNgramBackoff(charScores, normPrefix, weight = charBackoffWeight)
            }
        }

        // In-session adaptive cache boost (causal online history).
        if (enableSessionCache && sessionStep > 0) {
            applySessionCharBoost(charScores, normPrefix, effectivePrev1, effectivePrev2, oovOnly = false)
        }

        val rankedChars = selectTopEightLetters(charScores)
        val fingerLetters = mapLettersToFingers(rankedChars)

        val suggestions = computeTopSuggestions(
            prefixNode = prefixNode,
            normPrefix = normPrefix,
            biCtx = biCtx,
            triCtx = triCtx,
            lambda2 = lambda2,
            lambda3 = lambda3,
            effectivePrev1 = effectivePrev1,
            effectivePrev2 = effectivePrev2,
            neuralTopWords = neuralTopWords,
            neuralWordWeight = neuralWordWeight,
        )

        return PredictionState(
            fingerLetters = fingerLetters,
            topWord = suggestions.firstOrNull(),
            wordSuggestions = suggestions,
        )
    }

    private fun applyCharNgramBackoff(
        charScores: DoubleArray,
        normPrefix: String,
        weight: Double,
    ) {
        val padded = "^$normPrefix"
        val backoffScores = DoubleArray(ALPHABET_SIZE)
        var totalWeight = 0.0

        // Interpolated backoff from 5-gram (4-char ctx) down to 2-gram (1-char ctx).
        val orderWeights = doubleArrayOf(0.0, 0.08, 0.18, 0.34, 0.40)
        val maxCtx = minOf(4, padded.length)
        for (ctxLen in maxCtx downTo 1) {
            val ctx = padded.substring(padded.length - ctxLen)
            val dist = charNgramTable[ctx] ?: continue
            val w = orderWeights[ctxLen]
            totalWeight += w
            for ((idx, prob) in dist) {
                backoffScores[idx] += w * prob
            }
        }

        if (totalWeight <= 0.0) return
        val inv = weight / totalWeight
        for (i in 0 until ALPHABET_SIZE) {
            if (backoffScores[i] > 0.0) {
                charScores[i] += backoffScores[i] * inv
            }
        }
    }

    private fun applySessionCharBoost(
        charScores: DoubleArray,
        normPrefix: String,
        effectivePrev1: String?,
        effectivePrev2: String?,
        oovOnly: Boolean,
    ) {
        val prefixLen = normPrefix.length
        val cacheChars = DoubleArray(ALPHABET_SIZE)

        // 1. Session trigram boost with Bayesian shrinkage (prevents 1-count noise from dominating).
        if (effectivePrev1 != null && effectivePrev2 != null) {
            val triMap = sessionTrigrams[effectivePrev2 to effectivePrev1]
            if (triMap != null) {
                var triSum = 0.0
                for ((w, st) in triMap) {
                    if (w.length > prefixLen && w.startsWith(normPrefix)) {
                        triSum += st.count * recencyDecay(st.lastStep)
                    }
                }
                if (triSum > 0.0) {
                    val maxW = if (prefixLen == 0) 0.14 else 0.25
                    val effW = maxW * (triSum / (triSum + 4.0))
                    val inv = effW / triSum
                    for ((w, st) in triMap) {
                        if (w.length > prefixLen && w.startsWith(normPrefix)) {
                            val idx = w[prefixLen] - 'a'
                            if (idx in 0 until ALPHABET_SIZE) {
                                cacheChars[idx] += (st.count * recencyDecay(st.lastStep)) * inv
                            }
                        }
                    }
                }
            }
        }

        // 2. Session bigram boost with Bayesian shrinkage.
        if (effectivePrev1 != null) {
            val biMap = sessionBigrams[effectivePrev1]
            if (biMap != null) {
                var biSum = 0.0
                for ((w, st) in biMap) {
                    if (w.length > prefixLen && w.startsWith(normPrefix)) {
                        biSum += st.count * recencyDecay(st.lastStep)
                    }
                }
                if (biSum > 0.0) {
                    val maxW = if (prefixLen == 0) 0.08 else 0.16
                    val effW = maxW * (biSum / (biSum + 6.0))
                    val inv = effW / biSum
                    for ((w, st) in biMap) {
                        if (w.length > prefixLen && w.startsWith(normPrefix)) {
                            val idx = w[prefixLen] - 'a'
                            if (idx in 0 until ALPHABET_SIZE) {
                                cacheChars[idx] += (st.count * recencyDecay(st.lastStep)) * inv
                            }
                        }
                    }
                }
            }
        }

        // 3. Session unigram topic/recency boost (strong for OOV & mid-word; gentle Bayesian at start-of-word).
        val maxUniW = when {
            oovOnly -> 1.2
            prefixLen == 0 -> 0.04
            else -> 0.14
        }
        var uniSum = 0.0
        for ((w, st) in sessionUnigrams) {
            if (w.length > prefixLen && w.startsWith(normPrefix)) {
                uniSum += st.count * recencyDecay(st.lastStep)
            }
        }
        if (uniSum > 0.0) {
            val effW = if (oovOnly) maxUniW else maxUniW * (uniSum / (uniSum + 10.0))
            val inv = effW / uniSum
            for ((w, st) in sessionUnigrams) {
                if (w.length > prefixLen && w.startsWith(normPrefix)) {
                    val idx = w[prefixLen] - 'a'
                    if (idx in 0 until ALPHABET_SIZE) {
                        cacheChars[idx] += (st.count * recencyDecay(st.lastStep)) * inv
                    }
                }
            }
        }

        for (i in 0 until ALPHABET_SIZE) {
            charScores[i] += cacheChars[i]
        }
    }

    private fun computeSessionOnlySuggestions(
        normPrefix: String,
        effectivePrev1: String?,
        effectivePrev2: String?,
    ): List<String> {
        val scores = HashMap<String, Double>()
        for ((w, st) in sessionUnigrams) {
            if (w.startsWith(normPrefix)) {
                scores[w] = st.count * recencyDecay(st.lastStep)
            }
        }
        if (effectivePrev1 != null) {
            sessionBigrams[effectivePrev1]?.forEach { (w, st) ->
                if (w.startsWith(normPrefix)) {
                    scores[w] = (scores[w] ?: 0.0) + 3.0 * st.count * recencyDecay(st.lastStep)
                }
            }
            if (effectivePrev2 != null) {
                sessionTrigrams[effectivePrev2 to effectivePrev1]?.forEach { (w, st) ->
                    if (w.startsWith(normPrefix)) {
                        scores[w] = (scores[w] ?: 0.0) + 6.0 * st.count * recencyDecay(st.lastStep)
                    }
                }
            }
        }
        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(MAX_SUGGESTIONS)
            .map { it.key }
    }

    private fun computeTopSuggestions(
        prefixNode: TrieNode,
        normPrefix: String,
        biCtx: KnContext?,
        triCtx: KnContext?,
        lambda2: Double,
        lambda3: Double,
        effectivePrev1: String?,
        effectivePrev2: String?,
        neuralTopWords: List<Pair<String, Double>>? = null,
        neuralWordWeight: Double = 1.15,
    ): List<String> {
        val hasSession = enableSessionCache && sessionStep > 0
        val hasNeural = !neuralTopWords.isNullOrEmpty()
        if (biCtx == null && triCtx == null && !hasSession && !hasNeural) {
            return prefixNode.topWords.take(MAX_SUGGESTIONS).map { it.word }
        }

        val baseScale = lambda3 * lambda2
        val candidateScores = HashMap<String, Double>(
            MAX_SUGGESTIONS + (biCtx?.entries?.size ?: 0) + (triCtx?.entries?.size ?: 0) + 16,
        )

        for (entry in prefixNode.topWords) {
            candidateScores[entry.word] = baseScale * entry.score
        }

        if (biCtx != null) {
            for ((nextWord, disc2) in biCtx.entries) {
                if (nextWord.startsWith(normPrefix)) {
                    val base = wordBaseProbs[nextWord] ?: 0.0
                    candidateScores[nextWord] = baseScale * base + lambda3 * disc2
                }
            }
        }

        if (triCtx != null) {
            for ((nextWord, disc3) in triCtx.entries) {
                if (nextWord.startsWith(normPrefix)) {
                    val prevScore = candidateScores[nextWord] ?: run {
                        val base = wordBaseProbs[nextWord] ?: 0.0
                        val disc2 = biCtx?.entryMap?.get(nextWord) ?: 0.0
                        baseScale * base + lambda3 * disc2
                    }
                    candidateScores[nextWord] = prevScore + disc3
                }
            }
        }

        // Blend neural sentence-context word probabilities into candidate rankings.
        if (neuralTopWords != null && neuralTopWords.isNotEmpty()) {
            for ((word, nProb) in neuralTopWords) {
                if (word.startsWith(normPrefix)) {
                    val existing = candidateScores[word] ?: (baseScale * (wordBaseProbs[word] ?: 0.0))
                    candidateScores[word] = existing + neuralWordWeight * nProb
                }
            }
        }

        // Apply calibrated session cache boosts to candidate word scores.
        if (hasSession) {
            // Normalize base mass scale around prefixNode.subtreeBaseSum for coherent blending.
            val prefixMass = maxOf(prefixNode.subtreeBaseSum * baseScale, 1e-6)
            val uniScale = prefixMass * 0.35

            var uniSum = 0.0
            for ((w, st) in sessionUnigrams) {
                if (w.startsWith(normPrefix)) {
                    uniSum += st.count * recencyDecay(st.lastStep)
                }
            }
            if (uniSum > 0.0) {
                for ((w, st) in sessionUnigrams) {
                    if (w.startsWith(normPrefix)) {
                        val boost = uniScale * (st.count * recencyDecay(st.lastStep) / uniSum)
                        val existing = candidateScores[w] ?: (baseScale * (wordBaseProbs[w] ?: 0.0))
                        candidateScores[w] = existing + boost
                    }
                }
            }

            if (effectivePrev1 != null) {
                val biMap = sessionBigrams[effectivePrev1]
                if (biMap != null) {
                    var biSum = 0.0
                    for ((w, st) in biMap) {
                        if (w.startsWith(normPrefix)) biSum += st.count * recencyDecay(st.lastStep)
                    }
                    if (biSum > 0.0) {
                        val biScale = maxOf(prefixMass * 0.85, 0.06)
                        for ((w, st) in biMap) {
                            if (w.startsWith(normPrefix)) {
                                val boost = biScale * (st.count * recencyDecay(st.lastStep) / biSum)
                                val existing = candidateScores[w] ?: (baseScale * (wordBaseProbs[w] ?: 0.0))
                                candidateScores[w] = existing + boost
                            }
                        }
                    }
                }
                if (effectivePrev2 != null) {
                    val triMap = sessionTrigrams[effectivePrev2 to effectivePrev1]
                    if (triMap != null) {
                        var triSum = 0.0
                        for ((w, st) in triMap) {
                            if (w.startsWith(normPrefix)) triSum += st.count * recencyDecay(st.lastStep)
                        }
                        if (triSum > 0.0) {
                            val triScale = maxOf(prefixMass * 1.5, 0.15)
                            for ((w, st) in triMap) {
                                if (w.startsWith(normPrefix)) {
                                    val boost = triScale * (st.count * recencyDecay(st.lastStep) / triSum)
                                    val existing = candidateScores[w] ?: (baseScale * (wordBaseProbs[w] ?: 0.0))
                                    candidateScores[w] = existing + boost
                                }
                            }
                        }
                    }
                }
            }
        }

        return candidateScores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(MAX_SUGGESTIONS)
            .map { it.key }
    }

    private fun recencyDecay(lastStep: Int): Double {
        val age = (sessionStep - lastStep).coerceAtLeast(0)
        return exp(-0.008 * age)
    }

    private fun normalizeInPlace(scores: DoubleArray) {
        var sum = 0.0
        for (v in scores) if (v > 0.0) sum += v
        if (sum > 0.0) {
            val inv = 1.0 / sum
            for (i in scores.indices) scores[i] *= inv
        }
    }

    private fun selectTopEightLetters(charScores: DoubleArray): List<Char> {
        val positiveIndices = ArrayList<Int>(ALPHABET_SIZE)
        for (i in 0 until ALPHABET_SIZE) {
            if (charScores[i] > 0.0) {
                positiveIndices.add(i)
            }
        }
        positiveIndices.sortWith(
            compareByDescending<Int> { charScores[it] }
                .thenBy { it },
        )

        val result = ArrayList<Char>(FINGER_ORDER.size)
        val used = BooleanArray(ALPHABET_SIZE)
        for (idx in positiveIndices) {
            if (result.size == FINGER_ORDER.size) break
            result.add(('a'.code + idx).toChar())
            used[idx] = true
        }

        if (result.size < FINGER_ORDER.size) {
            for (fallbackChar in FALLBACK_LETTERS) {
                if (result.size == FINGER_ORDER.size) break
                val idx = fallbackChar - 'a'
                if (!used[idx]) {
                    result.add(fallbackChar)
                    used[idx] = true
                }
            }
        }
        return result
    }

    private fun mapLettersToFingers(letters: List<Char>): Map<FingerSlot, Char> {
        val map = LinkedHashMap<FingerSlot, Char>(FINGER_ORDER.size)
        for (i in FINGER_ORDER.indices) {
            map[FINGER_ORDER[i]] = letters[i]
        }
        return map
    }

    private fun insertWord(word: String, baseProb: Double) {
        var current = root
        for (ch in word) {
            val idx = ch - 'a'
            var next = current.children[idx]
            if (next == null) {
                next = TrieNode()
                current.children[idx] = next
            }
            current = next
        }
        current.word = word
        current.baseProb = baseProb
    }

    private fun computeSubtreeStats(node: TrieNode) {
        var sum = node.baseProb
        val merged = ArrayList<WordEntry>(MAX_SUGGESTIONS * 2)
        node.word?.let { w ->
            merged.add(WordEntry(w, node.baseProb))
        }

        for (i in 0 until ALPHABET_SIZE) {
            val child = node.children[i] ?: continue
            computeSubtreeStats(child)
            sum += child.subtreeBaseSum
            merged.addAll(child.topWords)
        }

        node.subtreeBaseSum = sum
        merged.sortWith(compareByDescending<WordEntry> { it.score }.thenBy { it.word })
        node.topWords = if (merged.size > MAX_SUGGESTIONS) merged.subList(0, MAX_SUGGESTIONS).toList() else merged
    }

    private fun findNode(normPrefix: String): TrieNode? {
        var current = root
        for (ch in normPrefix) {
            val idx = ch - 'a'
            if (idx !in 0 until ALPHABET_SIZE) return null
            current = current.children[idx] ?: return null
        }
        return current
    }

    companion object {
        private const val ALPHABET_SIZE = 26
        private const val MAX_SUGGESTIONS = 5
        private const val SESSION_WINDOW_SIZE = 256
        private const val KN_DISCOUNT_2 = 0.75
        private const val KN_DISCOUNT_3 = 0.75
        const val BOS_TOKEN = "<bos>"

        private val FALLBACK_LETTERS: List<Char> = listOf(
            'e', 't', 'a', 'o', 'i', 'n', 's', 'h', 'r', 'd', 'l', 'c', 'u',
            'm', 'w', 'f', 'g', 'y', 'p', 'b', 'v', 'k', 'j', 'x', 'q', 'z',
        )

        val FINGER_ORDER: List<FingerSlot> = listOf(
            FingerSlot(HandSide.RIGHT, Finger.INDEX),
            FingerSlot(HandSide.LEFT, Finger.INDEX),
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE),
            FingerSlot(HandSide.LEFT, Finger.MIDDLE),
            FingerSlot(HandSide.RIGHT, Finger.RING),
            FingerSlot(HandSide.LEFT, Finger.RING),
            FingerSlot(HandSide.RIGHT, Finger.PINKY),
            FingerSlot(HandSide.LEFT, Finger.PINKY),
        )

        fun fromStreams(
            wordsStream: InputStream,
            bigramsStream: InputStream? = null,
            trigramsStream: InputStream? = null,
            firstCharPriorsStream: InputStream? = null,
            charNgramsStream: InputStream? = null,
        ): TrieBigramEngine {
            val wordLines = readLinesUtf8(wordsStream)
            val bigramLines = bigramsStream?.let(::readLinesUtf8) ?: emptyList()
            val trigramLines = trigramsStream?.let(::readLinesUtf8) ?: emptyList()
            val priorLines = firstCharPriorsStream?.let(::readLinesUtf8) ?: emptyList()
            val charLines = charNgramsStream?.let(::readLinesUtf8) ?: emptyList()

            return fromLines(
                wordLines = wordLines.asSequence(),
                bigramLines = bigramLines.asSequence(),
                trigramLines = trigramLines.asSequence(),
                firstCharPriorLines = priorLines.asSequence(),
                charNgramLines = charLines.asSequence(),
            )
        }

        fun fromLines(
            wordLines: Sequence<String>,
            bigramLines: Sequence<String> = emptySequence(),
            trigramLines: Sequence<String> = emptySequence(),
            firstCharPriorLines: Sequence<String> = emptySequence(),
            charNgramLines: Sequence<String> = emptySequence(),
        ): TrieBigramEngine {
            val words = ArrayList<Pair<String, Long>>()
            for (rawLine in wordLines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(WHITESPACE_REGEX)
                if (parts.size < 2) continue
                val freq = parts[1].toLongOrNull() ?: continue
                if (freq > 0L) {
                    words.add(parts[0] to freq)
                }
            }

            val bigrams = HashMap<String, MutableMap<String, Long>>()
            for (rawLine in bigramLines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(WHITESPACE_REGEX)
                if (parts.size < 3) continue
                val count = parts[2].toLongOrNull() ?: continue
                if (count > 0L) {
                    val prev = parts[0].lowercase()
                    val next = parts[1].lowercase()
                    val inner = bigrams.getOrPut(prev) { HashMap() }
                    inner[next] = (inner[next] ?: 0L) + count
                }
            }

            val trigrams = HashMap<Pair<String, String>, MutableMap<String, Long>>()
            for (rawLine in trigramLines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(WHITESPACE_REGEX)
                if (parts.size < 4) continue
                val count = parts[3].toLongOrNull() ?: continue
                if (count > 0L) {
                    val key = parts[0].lowercase() to parts[1].lowercase()
                    val next = parts[2].lowercase()
                    val inner = trigrams.getOrPut(key) { HashMap() }
                    inner[next] = (inner[next] ?: 0L) + count
                }
            }

            val priors = HashMap<String, DoubleArray>()
            for (rawLine in firstCharPriorLines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val spaceIdx = line.indexOf(' ')
                if (spaceIdx <= 0) continue
                val key = line.substring(0, spaceIdx).lowercase()
                val nums = line.substring(spaceIdx + 1).split(',')
                if (nums.size != ALPHABET_SIZE) continue
                val arr = DoubleArray(ALPHABET_SIZE) { i -> nums[i].toDoubleOrNull() ?: 0.0 }
                priors[key] = arr
            }

            val charNgrams = HashMap<String, List<Pair<Int, Double>>>()
            for (rawLine in charNgramLines) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val spaceIdx = line.indexOf(' ')
                if (spaceIdx <= 0) continue
                val ctx = line.substring(0, spaceIdx).lowercase()
                val items = line.substring(spaceIdx + 1).split(',')
                val parsed = ArrayList<Pair<Int, Double>>(items.size)
                var sum = 0.0
                for (item in items) {
                    val colon = item.indexOf(':')
                    if (colon != 1) continue
                    val idx = item[0] - 'a'
                    val v = item.substring(2).toDoubleOrNull() ?: continue
                    if (idx in 0 until ALPHABET_SIZE && v > 0.0) {
                        parsed.add(idx to v)
                        sum += v
                    }
                }
                if (parsed.isNotEmpty() && sum > 0.0) {
                    charNgrams[ctx] = parsed.map { (i, v) -> i to (v / sum) }
                }
            }

            return TrieBigramEngine(
                words = words,
                bigrams = bigrams,
                trigrams = trigrams,
                firstCharPriors = priors,
                charNgrams = charNgrams,
            )
        }

        private fun readLinesUtf8(stream: InputStream): List<String> =
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readLines() }

        fun defaultFallback(): TrieBigramEngine {
            val words = listOf(
                "the" to 23135851L, "of" to 13151942L, "and" to 12997637L, "to" to 12136980L,
                "a" to 9081174L, "in" to 8469404L, "for" to 5933321L, "is" to 4705743L,
                "on" to 3750423L, "that" to 3400031L, "by" to 3350048L, "this" to 3228469L,
                "with" to 3183110L, "i" to 3086225L, "you" to 2996181L, "it" to 2813163L,
                "not" to 2633487L, "or" to 2590739L, "be" to 2398724L, "are" to 2393614L,
                "from" to 2275595L, "at" to 2272272L, "as" to 2247431L, "your" to 2062066L,
                "all" to 2022459L, "have" to 1564202L, "new" to 1551258L, "more" to 1544771L,
                "an" to 1518266L, "was" to 1483428L, "we" to 1390661L, "will" to 1356293L,
                "can" to 1242323L, "us" to 1229112L, "about" to 1226734L, "if" to 1019033L,
                "my" to 1000293L, "has" to 989659L, "but" to 999899L, "our" to 998722L,
                "one" to 993536L, "other" to 978481L, "do" to 950751L, "no" to 937112L,
                "time" to 908705L, "they" to 883223L, "what" to 851751L, "which" to 810514L,
                "their" to 782849L, "out" to 741601L, "there" to 701170L, "only" to 661844L,
                "when" to 650621L, "who" to 630983L, "also" to 604890L, "how" to 596077L,
                "like" to 520585L, "just" to 463087L, "into" to 460222L, "over" to 450819L,
                "see" to 449721L, "well" to 444406L, "some" to 433185L, "would" to 422792L,
                "make" to 415230L, "them" to 413540L, "first" to 411145L, "been" to 401730L,
                "could" to 381261L, "know" to 362831L, "good" to 356995L, "where" to 342874L,
                "work" to 340395L, "back" to 332856L, "any" to 326094L, "after" to 322972L,
                "should" to 319956L, "way" to 317972L, "take" to 313761L, "people" to 311571L,
                "want" to 309026L, "think" to 297952L, "please" to 285200L, "now" to 281623L,
                "look" to 275563L, "going" to 274714L, "world" to 267895L, "thank" to 245000L,
                "morning" to 145000L, "hello" to 95000L, "meet" to 85000L, "nice" to 82000L,
                "happy" to 80000L, "birthday" to 45000L, "keyboard" to 35000L, "spatial" to 15000L,
                "android" to 25000L, "am" to 180000L, "me" to 420000L, "let" to 175000L,
            )
            val bigrams = mapOf(
                "thank" to mapOf("you" to 180000L),
                "good" to mapOf("morning" to 45000L, "time" to 12000L),
                "how" to mapOf("are" to 60000L),
                "are" to mapOf("you" to 120000L),
                "i" to mapOf("am" to 200000L, "have" to 160000L, "think" to 120000L, "want" to 95000L),
                "going" to mapOf("to" to 140000L),
                "want" to mapOf("to" to 160000L),
                "would" to mapOf("like" to 120000L, "be" to 115000L),
                "see" to mapOf("you" to 65000L),
                "nice" to mapOf("to" to 55000L),
                "meet" to mapOf("you" to 48000L),
                "happy" to mapOf("birthday" to 45000L),
                "let" to mapOf("me" to 85000L),
                "hello" to mapOf("world" to 35000L),
                "spatial" to mapOf("keyboard" to 20000L),
                "in" to mapOf("the" to 1735111L),
                "of" to mapOf("the" to 2772205L),
                "to" to mapOf("the" to 1147345L, "be" to 513603L),
                "on" to mapOf("the" to 841095L),
                "for" to mapOf("the" to 726714L, "you" to 110000L),
                "at" to mapOf("the" to 449390L),
                "with" to mapOf("you" to 95000L, "the" to 480181L),
            )
            return TrieBigramEngine(words = words, bigrams = bigrams)
        }

        private val WHITESPACE_REGEX = Regex("\\s+")

        private fun normalizeToken(raw: String): String? {
            val cleaned = raw.trim().lowercase()
            if (cleaned.isEmpty()) return null
            for (ch in cleaned) {
                if (ch !in 'a'..'z') return null
            }
            return cleaned
        }

        private fun normalizeContextToken(raw: String): String? {
            val cleaned = raw.trim().lowercase()
            if (cleaned == BOS_TOKEN) return BOS_TOKEN
            return normalizeToken(cleaned)
        }

        private fun normalizePriorKey(raw: String): String? {
            val cleaned = raw.trim().lowercase()
            val pipe = cleaned.indexOf('|')
            if (pipe < 0) return normalizeContextToken(cleaned)
            val left = normalizeContextToken(cleaned.substring(0, pipe)) ?: return null
            val right = normalizeToken(cleaned.substring(pipe + 1)) ?: return null
            return "$left|$right"
        }
    }
}
