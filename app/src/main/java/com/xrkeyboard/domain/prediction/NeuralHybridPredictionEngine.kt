package com.xrkeyboard.domain.prediction

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.xrkeyboard.domain.model.PredictionState
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import kotlin.math.exp

/**
 * Hybrid predictive engine combining a compact quantized INT8 ONNX causal Transformer
 * (~2.3 MB, initialized from bert-tiny and adapted for left-to-right next-word / next-letter
 * prediction) with [TrieBigramEngine] (35k Kneser-Ney Trie + Char 5-gram backoff +
 * In-Session Adaptive Cache).
 *
 * Pure JVM / Kotlin (zero Android/AndroidX imports) — runs identically on Android XR via
 * `onnxruntime-android` and on desktop JVM via `onnxruntime`.
 *
 * Performance architecture:
 * - Runs ONNX Runtime **at most once per word boundary** and caches both the 26-letter
 *   probability vector and first-letter-bucketed top-2048 word probabilities.
 * - Mid-word character predictions reuse the cached buckets in ~0.02ms with zero neural calls.
 * - Supports explicit [warmUp] on a background thread to avoid cold-start latency.
 */
class NeuralHybridPredictionEngine(
    val baseEngine: TrieBigramEngine,
    onnxModelBytes: ByteArray,
    inputVocab: List<String>,
    headWords: List<String>,
) : PredictionEngine, AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val tokenToId: HashMap<String, Long> = HashMap(inputVocab.size * 2)
    private val headWordList: Array<String> = headWords.toTypedArray()
    private val headWordFirstCharIdx: IntArray = IntArray(headWords.size) { i ->
        val w = headWords[i]
        if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
    }

    // Causal sentence token history (bounded to MAX_SEQ_LEN tokens).
    private val contextIds = ArrayList<Long>(MAX_SEQ_LEN + 2).apply { add(BOS_ID) }
    private var contextVersion: Long = 1L

    // Per-word-boundary cached neural outputs (computed once per contextVersion).
    private var cachedVersion: Long = -1L
    private var cachedLetterProbs: DoubleArray? = null
    private var cachedTopWords: List<Pair<String, Double>> = emptyList()
    private val cachedWordsByFirstChar: Array<ArrayList<Pair<String, Double>>> =
        Array(ALPHABET_SIZE) { ArrayList(32) }

    init {
        for (i in inputVocab.indices) {
            tokenToId[inputVocab[i]] = i.toLong()
        }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(onnxModelBytes, opts)
    }

    /**
     * Runs synthetic warm-up inference passes so ONNX Runtime arenas and JIT paths
     * are hot before the first user keystroke. Safe to invoke on a background thread.
     */
    fun warmUp(iterations: Int = 24) {
        val sampleSeq = longArrayOf(BOS_ID, 3L, 4L, 5L, 6L, 7L, 8L, 9L)
        repeat(iterations) {
            runOnnxForward(sampleSeq)
        }
    }

    override fun containsWord(word: String): Boolean = baseEngine.containsWord(word)

    override fun recordCommittedWord(
        word: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ) {
        baseEngine.recordCommittedWord(word, previousWord, previousWord2, isSentenceStart)

        if (isSentenceStart && previousWord.isNullOrBlank() && contextIds.size > 1 && contextIds.last() != SEP_ID) {
            appendContextToken(SEP_ID)
        }
        val norm = word.trim().lowercase()
        if (norm.isNotEmpty()) {
            val id = tokenToId[norm] ?: UNK_ID
            appendContextToken(id)
            contextVersion++
        }
    }

    override fun resetSessionCache() {
        baseEngine.resetSessionCache()
        contextIds.clear()
        contextIds.add(BOS_ID)
        contextVersion++
        cachedVersion = -1L
        cachedLetterProbs = null
        cachedTopWords = emptyList()
        for (bucket in cachedWordsByFirstChar) bucket.clear()
    }

    override fun predict(
        prefix: String,
        previousWord: String?,
        previousWord2: String?,
        isSentenceStart: Boolean,
    ): PredictionState {
        // Push [SEP] on sentence boundary while retaining cross-sentence topic context in the 24-token window.
        if (isSentenceStart && previousWord.isNullOrBlank() && contextIds.size > 1 && contextIds.last() != SEP_ID) {
            appendContextToken(SEP_ID)
            contextVersion++
        }

        // Compute neural context ONCE per word boundary; reuse cached results for all mid-word chars.
        if (cachedVersion != contextVersion) {
            refreshNeuralCache()
        }

        val normPrefix = prefix.trim().lowercase()
        val relevantNeuralWords = if (normPrefix.isEmpty()) {
            cachedTopWords
        } else {
            val firstIdx = normPrefix[0] - 'a'
            if (firstIdx in 0 until ALPHABET_SIZE) cachedWordsByFirstChar[firstIdx] else emptyList()
        }

        return baseEngine.predictWithNeuralContext(
            prefix = prefix,
            previousWord = previousWord,
            previousWord2 = previousWord2,
            isSentenceStart = isSentenceStart,
            neuralFirstLetterProbs = if (normPrefix.isEmpty()) cachedLetterProbs else null,
            neuralTopWords = relevantNeuralWords,
        )
    }

    private fun appendContextToken(id: Long) {
        contextIds.add(id)
        if (contextIds.size > MAX_SEQ_LEN) {
            contextIds.removeAt(0)
        }
    }

    private fun refreshNeuralCache() {
        val len = contextIds.size
        val arr = LongArray(len) { i -> contextIds[i] }
        val (letterLogits, wordLogits) = runOnnxForward(arr)

        val letterProbs = softmaxToDouble(letterLogits)
        val wordProbs = softmaxToDouble(wordLogits)

        // Blend a small fraction of the 2048-word head's initial-letter sum into letterProbs
        // for extra precision on high-probability function & content words.
        val wordHeadLetterSum = DoubleArray(ALPHABET_SIZE)
        var whTotal = 0.0
        for (bucket in cachedWordsByFirstChar) bucket.clear()
        val topWords = ArrayList<Pair<String, Double>>(160)

        val nWords = minOf(wordProbs.size, headWordList.size)
        for (i in 0 until nWords) {
            val p = wordProbs[i]
            val cIdx = headWordFirstCharIdx[i]
            if (cIdx in 0 until ALPHABET_SIZE) {
                wordHeadLetterSum[cIdx] += p
                whTotal += p
            }
            if (p >= MIN_CACHED_WORD_PROB) {
                val entry = headWordList[i] to p
                topWords.add(entry)
                if (cIdx in 0 until ALPHABET_SIZE) {
                    cachedWordsByFirstChar[cIdx].add(entry)
                }
            }
        }

        if (whTotal > 0.0) {
            val invWh = 1.0 / whTotal
            for (c in 0 until ALPHABET_SIZE) {
                letterProbs[c] = 0.78 * letterProbs[c] + 0.22 * (wordHeadLetterSum[c] * invWh)
            }
        }

        cachedLetterProbs = letterProbs
        cachedTopWords = topWords
        cachedVersion = contextVersion
    }

    private fun runOnnxForward(inputSeq: LongArray): Pair<FloatArray, FloatArray> {
        val shape = longArrayOf(1L, inputSeq.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(inputSeq), shape).use { inputTensor ->
            session.run(mapOf(INPUT_NAME to inputTensor)).use { results ->
                @Suppress("UNCHECKED_CAST")
                val letterBatch = results[0].value as Array<FloatArray>
                @Suppress("UNCHECKED_CAST")
                val wordBatch = results[1].value as Array<FloatArray>
                return letterBatch[0] to wordBatch[0]
            }
        }
    }

    private fun softmaxToDouble(logits: FloatArray): DoubleArray {
        var maxVal = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > maxVal) maxVal = v
        val out = DoubleArray(logits.size)
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp((logits[i] - maxVal).toDouble())
            out[i] = e
            sum += e
        }
        if (sum > 0.0) {
            val inv = 1.0 / sum
            for (i in out.indices) out[i] *= inv
        }
        return out
    }

    override fun close() {
        session.close()
    }

    companion object {
        private const val ALPHABET_SIZE = 26
        private const val MAX_SEQ_LEN = 24
        private const val UNK_ID = 1L
        private const val BOS_ID = 2L
        private const val SEP_ID = 3L
        private const val INPUT_NAME = "input_ids"
        private const val MIN_CACHED_WORD_PROB = 0.0004

        fun fromStreams(
            baseEngine: TrieBigramEngine,
            onnxModelStream: InputStream,
            inputVocabStream: InputStream,
            headWordsStream: InputStream,
        ): NeuralHybridPredictionEngine {
            val bytes = onnxModelStream.readBytes()
            val inputVocab = readLines(inputVocabStream)
            val headWords = readLines(headWordsStream)
            return NeuralHybridPredictionEngine(
                baseEngine = baseEngine,
                onnxModelBytes = bytes,
                inputVocab = inputVocab,
                headWords = headWords,
            )
        }

        private fun readLines(stream: InputStream): List<String> =
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
