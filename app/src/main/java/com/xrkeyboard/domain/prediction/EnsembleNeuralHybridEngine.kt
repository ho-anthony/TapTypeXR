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
 * Multi-family hybrid predictive engine combining three orthogonal paradigms behind
 * [PredictionEngine]:
 *  1. **Stateful T=1 2-Layer Residual INT8 GRU (H=448)** with 3-char suffix embeddings
 *     for O(1) continuous document-level recurrent memory (~0.25ms avg).
 *  2. **2-Layer H=128 Causal INT8 Transformer** initialized from 3.3B-word bert-tiny and
 *     dual-head distilled from GPT-2 (124M) for crisp 24-token self-attention (~0.28ms avg).
 *  3. **[TrieBigramEngine]** (35k Interpolated Kneser-Ney Trie + Char 5-gram backoff +
 *     Bayesian 256-word In-Session Adaptive Cache, ~0.02ms).
 *
 * Pure JVM / Kotlin (zero Android/AndroidX imports). Runs neural forward passes at most
 * once per word boundary and reuses first-letter-bucketed caches for all mid-word keystrokes.
 */
class EnsembleNeuralHybridEngine(
    val baseEngine: TrieBigramEngine,
    gruOnnxBytes: ByteArray,
    trfOnnxBytes: ByteArray,
    inputVocab: List<String>,
    suffixVocab: List<String>,
    headWords: List<String>,
    private val gruHiddenSize: Int = DEFAULT_GRU_HIDDEN,
    private val gruWeight: Double = 0.55,
) : PredictionEngine, AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val gruSession: OrtSession
    private val trfSession: OrtSession

    private val tokenToId: HashMap<String, Long> = HashMap(inputVocab.size * 2)
    private val suffixToId: HashMap<String, Long> = HashMap(suffixVocab.size * 2)
    private val headWordList: Array<String> = headWords.toTypedArray()
    private val headWordFirstCharIdx: IntArray = IntArray(headWords.size) { i ->
        val w = headWords[i]
        if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
    }

    // Stateful GRU persistent hidden states + pending step queue
    private var h1 = FloatArray(gruHiddenSize)
    private var h2 = FloatArray(gruHiddenSize)
    private val pendingGruSteps = ArrayDeque<Pair<Long, Long>>(8)

    // Transformer rolling 24-token multi-sentence context
    private val trfContextIds = ArrayList<Long>(MAX_TRF_SEQ_LEN + 2)

    private var hasStartedSession = false
    private var pendingSep = false

    // Per-word-boundary cached ensemble predictions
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
        gruSession = env.createSession(gruOnnxBytes, opts)
        trfSession = env.createSession(trfOnnxBytes, opts)
    }

    /**
     * Warms both ONNX Runtime sessions off the main thread to eliminate cold-start jitter.
     */
    fun warmUp(iterations: Int = 32) {
        var wh1 = FloatArray(gruHiddenSize)
        var wh2 = FloatArray(gruHiddenSize)
        val sampleSeq = longArrayOf(BOS_ID, 4L, 5L, 6L, 7L, 8L, 9L, 10L)
        repeat(iterations) { idx ->
            val g = runGruStep(
                tokenId = if (idx == 0) BOS_ID else ((idx % 100) + 4L),
                suffixId = (idx % 16).toLong(),
                inH1 = wh1,
                inH2 = wh2,
            )
            wh1 = g.nh1
            wh2 = g.nh2
            runTrfForward(sampleSeq)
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
            pendingGruSteps.addLast(BOS_ID to 0L)
            appendTrfToken(BOS_ID)
            hasStartedSession = true
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSep) {
            pendingGruSteps.addLast(SEP_ID to 0L)
            appendTrfToken(SEP_ID)
        }
        pendingSep = false

        val norm = word.trim().lowercase()
        if (norm.isNotEmpty()) {
            val tid = tokenToId[norm] ?: UNK_ID
            val suf = if (norm.length <= 3) norm else norm.substring(norm.length - 3)
            val sid = suffixToId[suf] ?: 0L
            pendingGruSteps.addLast(tid to sid)
            appendTrfToken(tid)
            cacheValid = false
        }
    }

    override fun resetSessionCache() {
        baseEngine.resetSessionCache()
        h1 = FloatArray(gruHiddenSize)
        h2 = FloatArray(gruHiddenSize)
        pendingGruSteps.clear()
        trfContextIds.clear()
        hasStartedSession = false
        pendingSep = false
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
            pendingGruSteps.addLast(BOS_ID to 0L)
            appendTrfToken(BOS_ID)
            hasStartedSession = true
            cacheValid = false
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSep) {
            pendingGruSteps.addLast(SEP_ID to 0L)
            appendTrfToken(SEP_ID)
            pendingSep = true
            cacheValid = false
        }

        if (!cacheValid) {
            refreshEnsembleCache()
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

    private fun appendTrfToken(id: Long) {
        trfContextIds.add(id)
        if (trfContextIds.size > MAX_TRF_SEQ_LEN) {
            trfContextIds.removeAt(0)
        }
    }

    private fun refreshEnsembleCache() {
        var lastGru: GruStepResult? = null
        while (pendingGruSteps.isNotEmpty()) {
            val (tid, sid) = pendingGruSteps.removeFirst()
            val out = runGruStep(tid, sid, h1, h2)
            h1 = out.nh1
            h2 = out.nh2
            lastGru = out
        }

        val seq = LongArray(trfContextIds.size) { i -> trfContextIds[i] }
        val (trfLetterLogits, trfWordLogits) = runTrfForward(seq)

        val trfLetterProbs = softmaxToDouble(trfLetterLogits)
        val trfWordProbs = softmaxToDouble(trfWordLogits)

        val blendedLetters = DoubleArray(ALPHABET_SIZE)
        val nWords = minOf(headWordList.size, trfWordProbs.size)
        val blendedWords = DoubleArray(nWords)

        if (lastGru != null) {
            val gruLetterProbs = softmaxToDouble(lastGru.letterLogits)
            val gruWordProbs = softmaxToDouble(lastGru.wordLogits)
            val gw = gruWeight
            val tw = 1.0 - gw
            for (c in 0 until ALPHABET_SIZE) {
                blendedLetters[c] = gw * gruLetterProbs[c] + tw * trfLetterProbs[c]
            }
            val limit = minOf(nWords, gruWordProbs.size)
            for (i in 0 until limit) {
                blendedWords[i] = gw * gruWordProbs[i] + tw * trfWordProbs[i]
            }
        } else {
            for (c in 0 until ALPHABET_SIZE) blendedLetters[c] = trfLetterProbs[c]
            for (i in 0 until nWords) blendedWords[i] = trfWordProbs[i]
        }

        // Build first-letter buckets + mild word-head calibration
        val wordHeadLetterSum = DoubleArray(ALPHABET_SIZE)
        var whTotal = 0.0
        for (bucket in cachedWordsByFirstChar) bucket.clear()
        val topWords = ArrayList<Pair<String, Double>>(180)

        for (i in 0 until nWords) {
            val p = blendedWords[i]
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
                blendedLetters[c] = 0.90 * blendedLetters[c] + 0.10 * (wordHeadLetterSum[c] * invWh)
            }
        }

        cachedLetterProbs = blendedLetters
        cachedTopWords = topWords
        cacheValid = true
    }

    private data class GruStepResult(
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
    ): GruStepResult {
        val idShape = longArrayOf(1L)
        val hShape = longArrayOf(1L, gruHiddenSize.toLong())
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
                        gruSession.run(inputs).use { res ->
                            @Suppress("UNCHECKED_CAST")
                            val lLogits = (res[0].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val wLogits = (res[1].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val outH1 = (res[2].value as Array<FloatArray>)[0]
                            @Suppress("UNCHECKED_CAST")
                            val outH2 = (res[3].value as Array<FloatArray>)[0]
                            return GruStepResult(lLogits, wLogits, outH1, outH2)
                        }
                    }
                }
            }
        }
    }

    private fun runTrfForward(inputSeq: LongArray): Pair<FloatArray, FloatArray> {
        val shape = longArrayOf(1L, inputSeq.size.toLong())
        OnnxTensor.createTensor(env, LongBuffer.wrap(inputSeq), shape).use { inputTensor ->
            trfSession.run(mapOf("input_ids" to inputTensor)).use { res ->
                @Suppress("UNCHECKED_CAST")
                val lBatch = res[0].value as Array<FloatArray>
                @Suppress("UNCHECKED_CAST")
                val wBatch = res[1].value as Array<FloatArray>
                return lBatch[0] to wBatch[0]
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
        gruSession.close()
        trfSession.close()
    }

    companion object {
        private const val ALPHABET_SIZE = 26
        private const val DEFAULT_GRU_HIDDEN = 448
        private const val MAX_TRF_SEQ_LEN = 24
        private const val UNK_ID = 1L
        private const val BOS_ID = 2L
        private const val SEP_ID = 3L
        private const val MIN_CACHED_WORD_PROB = 0.0004

        fun fromStreams(
            baseEngine: TrieBigramEngine,
            gruOnnxStream: InputStream,
            trfOnnxStream: InputStream,
            inputVocabStream: InputStream,
            suffixVocabStream: InputStream,
            headWordsStream: InputStream,
            gruHiddenSize: Int = DEFAULT_GRU_HIDDEN,
            gruWeight: Double = 0.55,
        ): EnsembleNeuralHybridEngine {
            return EnsembleNeuralHybridEngine(
                baseEngine = baseEngine,
                gruOnnxBytes = gruOnnxStream.readBytes(),
                trfOnnxBytes = trfOnnxStream.readBytes(),
                inputVocab = readLines(inputVocabStream),
                suffixVocab = readLines(suffixVocabStream),
                headWords = readLines(headWordsStream),
                gruHiddenSize = gruHiddenSize,
                gruWeight = gruWeight,
            )
        }

        private fun readLines(stream: InputStream): List<String> =
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
