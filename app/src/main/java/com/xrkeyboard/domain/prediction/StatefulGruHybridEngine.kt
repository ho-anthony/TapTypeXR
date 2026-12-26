package com.xrkeyboard.domain.prediction

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.xrkeyboard.domain.model.PredictionState
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import kotlin.math.exp

/**
 * High-speed hybrid predictive engine combining a Stateful T=1 2-Layer Residual INT8 GRU
 * (~4.6 MB ONNX, ~0.20ms avg / ~0.31ms P99 CPU) with 3-character suffix embeddings and
 * [TrieBigramEngine] (35k Interpolated Kneser-Ney Trie + Char 5-gram backoff +
 * Bayesian 256-word In-Session Adaptive Cache).
 *
 * Pure JVM / Kotlin (zero Android/AndroidX imports).
 *
 * Key advantages:
 * - O(1) per-word neural update (single T=1 step updating hidden states h1, h2), eliminating
 *   Transformer sequence recomputation overhead and carrying continuous paragraph/document
 *   topic memory across sentence boundaries via [SEP].
 * - Zero neural calls on mid-word keystrokes: reuses cached first-letter-bucketed top-2560
 *   word probabilities in ~0.02ms.
 * - Background [warmUp] eliminates cold-start latency.
 */
class StatefulGruHybridEngine(
    val baseEngine: TrieBigramEngine,
    onnxModelBytes: ByteArray,
    inputVocab: List<String>,
    suffixVocab: List<String>,
    headWords: List<String>,
    private val hiddenSize: Int = DEFAULT_HIDDEN_SIZE,
) : PredictionEngine, AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val tokenToId: HashMap<String, Long> = HashMap(inputVocab.size * 2)
    private val suffixToId: HashMap<String, Long> = HashMap(suffixVocab.size * 2)
    private val headWordList: Array<String> = headWords.toTypedArray()
    private val headWordFirstCharIdx: IntArray = IntArray(headWords.size) { i ->
        val w = headWords[i]
        if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
    }

    // Persistent recurrent hidden states across the active typing session.
    private var h1 = FloatArray(hiddenSize)
    private var h2 = FloatArray(hiddenSize)
    private var hasStartedSession = false
    private var pendingSep = false

    // Pending (tokenId, suffixId) pairs queued by recordCommittedWord to advance on next predict().
    private val pendingSteps = ArrayDeque<Pair<Long, Long>>(8)

    // Cached neural predictions for the current word boundary.
    private var cacheValid = false
    private var cachedLetterProbs: DoubleArray? = null
    private var cachedTopWords: List<Pair<String, Double>> = emptyList()
    private val cachedWordsByFirstChar: Array<ArrayList<Pair<String, Double>>> =
        Array(ALPHABET_SIZE) { ArrayList(32) }

    init {
        for (i in inputVocab.indices) tokenToId[inputVocab[i]] = i.toLong()
        for (i in suffixVocab.indices) suffixToId[suffixVocab[i]] = i.toLong()

        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        session = env.createSession(onnxModelBytes, opts)
    }

    /**
     * Executes synthetic single-step ONNX passes to warm arenas and JIT off the main thread.
     */
    fun warmUp(iterations: Int = 32) {
        var wh1 = FloatArray(hiddenSize)
        var wh2 = FloatArray(hiddenSize)
        repeat(iterations) { idx ->
            val stepOut = runGruStep(
                tokenId = if (idx == 0) BOS_ID else ((idx % 100) + 4L),
                suffixId = (idx % 16).toLong(),
                inH1 = wh1,
                inH2 = wh2,
            )
            wh1 = stepOut.nh1
            wh2 = stepOut.nh2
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

        if (!hasStartedSession) {
            pendingSteps.addLast(BOS_ID to 0L)
            hasStartedSession = true
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSep) {
            pendingSteps.addLast(SEP_ID to 0L)
        }
        pendingSep = false

        val norm = word.trim().lowercase()
        if (norm.isNotEmpty()) {
            val tid = tokenToId[norm] ?: UNK_ID
            val suf = if (norm.length <= 3) norm else norm.substring(norm.length - 3)
            val sid = suffixToId[suf] ?: 0L
            pendingSteps.addLast(tid to sid)
            cacheValid = false
        }
    }

    override fun resetSessionCache() {
        baseEngine.resetSessionCache()
        h1 = FloatArray(hiddenSize)
        h2 = FloatArray(hiddenSize)
        hasStartedSession = false
        pendingSep = false
        pendingSteps.clear()
        cacheValid = false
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
        if (!hasStartedSession) {
            pendingSteps.addLast(BOS_ID to 0L)
            hasStartedSession = true
            cacheValid = false
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSep) {
            pendingSteps.addLast(SEP_ID to 0L)
            pendingSep = true
            cacheValid = false
        }

        if (!cacheValid) {
            flushPendingStepsAndUpdateCache()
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

    private fun flushPendingStepsAndUpdateCache() {
        if (pendingSteps.isEmpty()) {
            cacheValid = true
            return
        }
        var lastOut: StepResult? = null
        while (pendingSteps.isNotEmpty()) {
            val (tid, sid) = pendingSteps.removeFirst()
            val out = runGruStep(tid, sid, h1, h2)
            h1 = out.nh1
            h2 = out.nh2
            lastOut = out
        }

        val finalOut = lastOut ?: return
        val letterProbs = softmaxToDouble(finalOut.letterLogits)
        val wordProbs = softmaxToDouble(finalOut.wordLogits)

        val wordHeadLetterSum = DoubleArray(ALPHABET_SIZE)
        var whTotal = 0.0
        for (bucket in cachedWordsByFirstChar) bucket.clear()
        val topWords = ArrayList<Pair<String, Double>>(180)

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
                letterProbs[c] = 0.92 * letterProbs[c] + 0.08 * (wordHeadLetterSum[c] * invWh)
            }
        }

        cachedLetterProbs = letterProbs
        cachedTopWords = topWords
        cacheValid = true
    }

    private data class StepResult(
        val letterLogits: FloatArray,
        val wordLogits: FloatArray,
        val nh1: FloatArray,
        val nh2: FloatArray,
    )

    private fun runGruStep(
        tokenId: Long,
        suffixId: Long,
        inH1: FloatArray,
        inH2: FloatArray,
    ): StepResult {
        val idShape = longArrayOf(1L)
        val hShape = longArrayOf(1L, hiddenSize.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(tokenId)), idShape).use { tTok ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(suffixId)), idShape).use { tSuf ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(inH1), hShape).use { tH1 ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(inH2), hShape).use { tH2 ->
                        val inputs = mapOf(
                            "token_id" to tTok,
                            "suffix_id" to tSuf,
                            "h1" to tH1,
                            "h2" to tH2,
                        )
                        session.run(inputs).use { res ->
                            @Suppress("UNCHECKED_CAST")
                            val lLogits = (res[0].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val wLogits = (res[1].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val outH1 = (res[2].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val outH2 = (res[3].value as Array<FloatArray>)[0]
                            return StepResult(lLogits, wLogits, outH1, outH2)
                        }
                    }
                }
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
        private const val DEFAULT_HIDDEN_SIZE = 448
        private const val UNK_ID = 1L
        private const val BOS_ID = 2L
        private const val SEP_ID = 3L
        private const val MIN_CACHED_WORD_PROB = 0.0004

        fun fromStreams(
            baseEngine: TrieBigramEngine,
            onnxModelStream: InputStream,
            inputVocabStream: InputStream,
            suffixVocabStream: InputStream,
            headWordsStream: InputStream,
            hiddenSize: Int = DEFAULT_HIDDEN_SIZE,
        ): StatefulGruHybridEngine {
            return StatefulGruHybridEngine(
                baseEngine = baseEngine,
                onnxModelBytes = onnxModelStream.readBytes(),
                inputVocab = readLines(inputVocabStream),
                suffixVocab = readLines(suffixVocabStream),
                headWords = readLines(headWordsStream),
                hiddenSize = hiddenSize,
            )
        }

        private fun readLines(stream: InputStream): List<String> =
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
