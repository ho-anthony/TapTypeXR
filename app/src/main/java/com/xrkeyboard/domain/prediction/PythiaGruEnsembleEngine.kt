package com.xrkeyboard.domain.prediction

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.xrkeyboard.domain.model.PredictionState
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.exp

/**
 * High-accuracy, sub-2ms dual-architecture ensemble engine combining:
 *   1. Pretrained 300B-token GPT-NeoX (Pythia-14m, L=6 H=128 A=4, 4.22 MB INT8) with
 *      rotated-KV zero-copy direct-buffer caching, case-matched BPE feeding, and canonical
 *      apostrophe-less contraction expansion ("dont" -> ["Ġdon", "'t"], "im" -> ["ĠI", "'m"]).
 *   2. GPT-2-distilled Stateful T=1 2-Layer Residual GRU (H=448, 4.53 MB INT8) with
 *      infinite-horizon continuous recurrent state and 3-char suffix embeddings.
 *   3. [TrieBigramEngine] (35k Interpolated Kneser-Ney Trie + Char 5-gram OOV backoff +
 *      Bayesian 256-word In-Session Adaptive Cache).
 *
 * Pure Kotlin / JVM (zero Android or AndroidX imports).
 *
 * Updates BOTH neural models strictly once per word boundary (zero ONNX inference mid-word).
 */
class PythiaGruEnsembleEngine(
    val baseEngine: TrieBigramEngine,
    pythiaOnnxBytes: ByteArray,
    pythiaVocab: List<String>,
    pythiaHeadWords: List<String>,
    gruOnnxBytes: ByteArray,
    gruInputVocab: List<String>,
    gruSuffixVocab: List<String>,
    gruHeadWords: List<String>,
    private val pythiaLayers: Int = 6,
    private val pythiaHeads: Int = 4,
    private val pythiaHeadDim: Int = 32,
    private val pythiaMaxCtx: Int = 84,
    private val gruHiddenSize: Int = 448,
    private val pythiaShare: Double = 0.60,
    private val neuralLetterWeight: Double = 0.90,
    private val neuralWordWeight: Double = 2.60,
) : PredictionEngine, AutoCloseable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val pythiaSession: OrtSession
    private val gruSession: OrtSession

    // Pythia vocab & head lookup tables
    private val pTokenToId: HashMap<String, Long> = HashMap(pythiaVocab.size * 2)
    private val pHeadWordList: Array<String> = pythiaHeadWords.toTypedArray()
    private val pHeadFirstChar: IntArray = IntArray(pythiaHeadWords.size) { i ->
        val w = pythiaHeadWords[i]
        if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
    }

    // GRU vocab & head lookup tables
    private val gTokenToId: HashMap<String, Long> = HashMap(gruInputVocab.size * 2)
    private val gSuffixToId: HashMap<String, Long> = HashMap(gruSuffixVocab.size * 2)
    private val gHeadWordList: Array<String> = gruHeadWords.toTypedArray()
    private val gHeadFirstChar: IntArray = IntArray(gruHeadWords.size) { i ->
        val w = gruHeadWords[i]
        if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
    }

    // Reusable direct ByteBuffers for zero-copy Pythia KV cache ping-pong
    private val maxKvFloats: Int = pythiaLayers * pythiaHeads * (HARD_MAX_CTX + 8) * pythiaHeadDim
    private val kvKPool = arrayOf(
        ByteBuffer.allocateDirect(maxKvFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
        ByteBuffer.allocateDirect(maxKvFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
    )
    private val kvVPool = arrayOf(
        ByteBuffer.allocateDirect(maxKvFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
        ByteBuffer.allocateDirect(maxKvFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
    )
    private val pTokBuf: LongBuffer =
        ByteBuffer.allocateDirect(16 * 8).order(ByteOrder.nativeOrder()).asLongBuffer()
    private var activeKvSlot = 0
    private var kvLen = 0

    // Reusable direct ByteBuffers for zero-copy GRU recurrent state ping-pong
    private val gH1Pool = arrayOf(
        ByteBuffer.allocateDirect(gruHiddenSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
        ByteBuffer.allocateDirect(gruHiddenSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
    )
    private val gH2Pool = arrayOf(
        ByteBuffer.allocateDirect(gruHiddenSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
        ByteBuffer.allocateDirect(gruHiddenSize * 4).order(ByteOrder.nativeOrder()).asFloatBuffer(),
    )
    private val gTokBuf: LongBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer()
    private val gSufBuf: LongBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer()
    private val zeroHidden = FloatArray(gruHiddenSize)
    private var activeGruSlot = 0

    private var hasStartedSession = false
    private var pendingSentenceEnd = false

    private val pendingPythiaTokens = ArrayDeque<Long>(16)
    private val pendingGruSteps = ArrayDeque<Pair<Long, Long>>(8)

    private var cacheValid = false
    private var cachedLetterProbs: DoubleArray? = null
    private var cachedTopWords: List<Pair<String, Double>> = emptyList()
    private val cachedWordsByFirstChar: Array<ArrayList<Pair<String, Double>>> =
        Array(ALPHABET_SIZE) { ArrayList(32) }

    init {
        for (i in pythiaVocab.indices) pTokenToId[pythiaVocab[i]] = i.toLong()
        for (i in gruInputVocab.indices) gTokenToId[gruInputVocab[i]] = i.toLong()
        for (i in gruSuffixVocab.indices) gSuffixToId[gruSuffixVocab[i]] = i.toLong()

        val pOpts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val gOpts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        pythiaSession = env.createSession(pythiaOnnxBytes, pOpts)
        gruSession = env.createSession(gruOnnxBytes, gOpts)
        resetGruStateOnly()
    }

    /**
     * Warms both ONNX Runtime sessions and arenas off the main thread.
     */
    fun warmUp(iterations: Int = 24) {
        resetKvOnly()
        resetGruStateOnly()
        repeat(iterations) { idx ->
            val ptid = if (idx == 0) P_BOS_ID else ((idx % 128) + 2L)
            runPythiaStepInPlace(longArrayOf(ptid))
            if (kvLen >= pythiaMaxCtx) resetKvOnly()

            val gtid = if (idx == 0) G_BOS_ID else ((idx % 100) + 4L)
            runGruStepInPlace(gtid, (idx % 16).toLong())
        }
        resetKvOnly()
        resetGruStateOnly()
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
            pendingPythiaTokens.addLast(P_BOS_ID)
            pendingGruSteps.addLast(G_BOS_ID to 0L)
            hasStartedSession = true
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSentenceEnd) {
            if (kvLen >= pythiaMaxCtx) {
                resetKvOnly()
                pendingPythiaTokens.addLast(P_BOS_ID)
            } else {
                pendingPythiaTokens.addLast(P_PERIOD_ID)
            }
            pendingGruSteps.addLast(G_SEP_ID to 0L)
        }
        pendingSentenceEnd = false

        val norm = word.trim().lowercase(Locale.US)
        if (norm.isNotEmpty()) {
            val isStart = isSentenceStart || previousWord.isNullOrBlank()
            encodePythiaWordInto(norm, isSentenceStart = isStart, out = pendingPythiaTokens)

            val gtid = gTokenToId[norm] ?: G_UNK_ID
            val suf = if (norm.length <= 3) norm else norm.substring(norm.length - 3)
            val gsid = gSuffixToId[suf] ?: 0L
            pendingGruSteps.addLast(gtid to gsid)
            cacheValid = false
        }
    }

    private fun resetKvOnly() {
        kvLen = 0
        activeKvSlot = 0
        pendingPythiaTokens.clear()
    }

    private fun resetGruStateOnly() {
        activeGruSlot = 0
        for (slot in 0..1) {
            gH1Pool[slot].clear()
            gH1Pool[slot].put(zeroHidden)
            gH1Pool[slot].flip()
            gH2Pool[slot].clear()
            gH2Pool[slot].put(zeroHidden)
            gH2Pool[slot].flip()
        }
        pendingGruSteps.clear()
    }

    override fun resetSessionCache() {
        baseEngine.resetSessionCache()
        resetKvOnly()
        resetGruStateOnly()
        hasStartedSession = false
        pendingSentenceEnd = false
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
            pendingPythiaTokens.addLast(P_BOS_ID)
            pendingGruSteps.addLast(G_BOS_ID to 0L)
            hasStartedSession = true
            cacheValid = false
        } else if (isSentenceStart && previousWord.isNullOrBlank() && !pendingSentenceEnd) {
            if (kvLen >= pythiaMaxCtx) {
                resetKvOnly()
                pendingPythiaTokens.addLast(P_BOS_ID)
            } else {
                pendingPythiaTokens.addLast(P_PERIOD_ID)
            }
            pendingGruSteps.addLast(G_SEP_ID to 0L)
            pendingSentenceEnd = true
            cacheValid = false
        }

        if (!cacheValid) {
            flushBothAndBlend()
        }

        val normPrefix = prefix.trim().lowercase(Locale.US)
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
            neuralLetterWeight = neuralLetterWeight,
            neuralWordWeight = neuralWordWeight,
        )
    }

    private fun encodePythiaWordInto(normWord: String, isSentenceStart: Boolean, out: ArrayDeque<Long>) {
        // 1. Canonical apostrophe-less contraction expansion (matches 8-finger a-z input to Pythia BPE).
        val contraction = CONTRACTION_BPE[normWord]
        if (contraction != null) {
            val stem = if (isSentenceStart && contraction.first != "I") {
                contraction.first.replaceFirstChar { it.uppercaseChar() }
            } else {
                contraction.first
            }
            val stemId = pTokenToId["$SPACE_PREFIX$stem"] ?: pTokenToId["$SPACE_PREFIX${contraction.first}"]
            val sufId = pTokenToId[contraction.second]
            if (stemId != null && sufId != null) {
                out.addLast(stemId)
                out.addLast(sufId)
                return
            }
        }

        // 2. Case-matched whole-word lookup ("I", sentence-initial Title-Case, or lowercase).
        val cased = when {
            normWord == "i" -> "I"
            isSentenceStart -> normWord.replaceFirstChar { it.uppercaseChar() }
            else -> normWord
        }
        val directCased = pTokenToId["$SPACE_PREFIX$cased"]
        if (directCased != null) {
            out.addLast(directCased)
            return
        }
        val spacedLower = "$SPACE_PREFIX$normWord"
        val directLower = pTokenToId[spacedLower]
        if (directLower != null) {
            out.addLast(directLower)
            return
        }

        // 3. Greedy longest-piece subword fallback (capped at 2 tokens to bound latency).
        var pos = 0
        val len = spacedLower.length
        var emitted = 0
        while (pos < len && emitted < MAX_SUBWORDS_PER_WORD) {
            var matchedId: Long? = null
            var matchedEnd = pos
            for (end in len downTo pos + 1) {
                val id = pTokenToId[spacedLower.substring(pos, end)]
                if (id != null) {
                    matchedId = id
                    matchedEnd = end
                    break
                }
            }
            if (matchedId != null) {
                out.addLast(matchedId)
                pos = matchedEnd
                emitted++
            } else {
                pos++
            }
        }
    }

    private fun flushBothAndBlend() {
        var pythiaOut: StepLogits? = null
        if (pendingPythiaTokens.isNotEmpty()) {
            val batchIds = LongArray(pendingPythiaTokens.size)
            var bi = 0
            while (pendingPythiaTokens.isNotEmpty()) {
                batchIds[bi++] = pendingPythiaTokens.removeFirst()
            }
            pythiaOut = if (kvLen + batchIds.size >= HARD_MAX_CTX) {
                kvLen = 0
                val withBos = LongArray(batchIds.size + 1)
                withBos[0] = P_BOS_ID
                System.arraycopy(batchIds, 0, withBos, 1, batchIds.size)
                runPythiaStepInPlace(withBos)
            } else {
                runPythiaStepInPlace(batchIds)
            }
        }

        var gruOut: StepLogits? = null
        while (pendingGruSteps.isNotEmpty()) {
            val (gtid, gsid) = pendingGruSteps.removeFirst()
            gruOut = runGruStepInPlace(gtid, gsid)
        }

        if (pythiaOut == null && gruOut == null) {
            cacheValid = true
            return
        }

        val pLetterProbs = DoubleArray(ALPHABET_SIZE)
        val mergedWords = HashMap<String, Double>(320)
        val gShare = 1.0 - pythiaShare

        if (pythiaOut != null) {
            val pHeadLp = softmaxToDouble(pythiaOut.letterLogits)
            val pWordProbs = softmaxToDouble(pythiaOut.wordLogits)
            val pWord26 = DoubleArray(ALPHABET_SIZE)
            var whTotal = 0.0
            val nW = minOf(pWordProbs.size, pHeadWordList.size)
            for (i in 0 until nW) {
                val p = pWordProbs[i]
                val cIdx = pHeadFirstChar[i]
                if (cIdx in 0 until ALPHABET_SIZE) {
                    pWord26[cIdx] += p
                    whTotal += p
                }
                if (p >= MIN_CACHED_WORD_PROB) {
                    val w = pHeadWordList[i]
                    mergedWords[w] = (mergedWords[w] ?: 0.0) + pythiaShare * p
                }
            }
            val invWh = if (whTotal > 0.0) 1.0 / whTotal else 0.0
            for (c in 0 until ALPHABET_SIZE) {
                val pCombined = if (invWh > 0.0) {
                    WORD_HEAD_LETTER_SHARE * (pWord26[c] * invWh) + (1.0 - WORD_HEAD_LETTER_SHARE) * pHeadLp[c]
                } else {
                    pHeadLp[c]
                }
                pLetterProbs[c] += pythiaShare * pCombined
            }
        }

        if (gruOut != null) {
            val gHeadLp = softmaxToDouble(gruOut.letterLogits)
            val gWordProbs = softmaxToDouble(gruOut.wordLogits)
            val gWord26 = DoubleArray(ALPHABET_SIZE)
            var gWhTotal = 0.0
            val nW = minOf(gWordProbs.size, gHeadWordList.size)
            for (i in 0 until nW) {
                val p = gWordProbs[i]
                val cIdx = gHeadFirstChar[i]
                if (cIdx in 0 until ALPHABET_SIZE) {
                    gWord26[cIdx] += p
                    gWhTotal += p
                }
                if (p >= MIN_CACHED_WORD_PROB) {
                    val w = gHeadWordList[i]
                    mergedWords[w] = (mergedWords[w] ?: 0.0) + gShare * p
                }
            }
            val invGWh = if (gWhTotal > 0.0) 1.0 / gWhTotal else 0.0
            for (c in 0 until ALPHABET_SIZE) {
                val gCombined = if (invGWh > 0.0) {
                    0.92 * gHeadLp[c] + 0.08 * (gWord26[c] * invGWh)
                } else {
                    gHeadLp[c]
                }
                pLetterProbs[c] += gShare * gCombined
            }
        }

        // Normalize blended letter distribution
        var lSum = 0.0
        for (v in pLetterProbs) lSum += v
        if (lSum > 0.0) {
            val inv = 1.0 / lSum
            for (c in 0 until ALPHABET_SIZE) pLetterProbs[c] *= inv
        }

        for (bucket in cachedWordsByFirstChar) bucket.clear()
        val topWords = ArrayList<Pair<String, Double>>(mergedWords.size)
        for ((w, p) in mergedWords) {
            val entry = w to p
            topWords.add(entry)
            val cIdx = if (w.isNotEmpty() && w[0] in 'a'..'z') w[0] - 'a' else -1
            if (cIdx in 0 until ALPHABET_SIZE) {
                cachedWordsByFirstChar[cIdx].add(entry)
            }
        }

        cachedLetterProbs = pLetterProbs
        cachedTopWords = topWords
        cacheValid = true
    }

    private data class StepLogits(
        val letterLogits: FloatArray,
        val wordLogits: FloatArray,
    )

    private fun runPythiaStepInPlace(tokenIds: LongArray): StepLogits {
        val tokCount = tokenIds.size
        pTokBuf.clear()
        pTokBuf.put(tokenIds)
        pTokBuf.flip()

        val curK = kvKPool[activeKvSlot]
        val curV = kvVPool[activeKvSlot]
        val curElems = pythiaLayers * pythiaHeads * kvLen * pythiaHeadDim
        curK.position(0)
        curK.limit(curElems)
        curV.position(0)
        curV.limit(curElems)

        val tokShape = longArrayOf(1L, tokCount.toLong())
        val kvShape = longArrayOf(pythiaLayers.toLong(), pythiaHeads.toLong(), kvLen.toLong(), pythiaHeadDim.toLong())

        OnnxTensor.createTensor(env, pTokBuf, tokShape).use { tTok ->
            OnnxTensor.createTensor(env, curK, kvShape).use { tK ->
                OnnxTensor.createTensor(env, curV, kvShape).use { tV ->
                    val inputs = mapOf(
                        "token_id" to tTok,
                        "past_k" to tK,
                        "past_v" to tV,
                    )
                    pythiaSession.run(inputs).use { res ->
                        val lBuf = (res[0] as OnnxTensor).floatBuffer
                        val lLogits = FloatArray(lBuf.remaining())
                        lBuf.get(lLogits)

                        val wBuf = (res[1] as OnnxTensor).floatBuffer
                        val wLogits = FloatArray(wBuf.remaining())
                        wBuf.get(wLogits)

                        val nextSlot = 1 - activeKvSlot
                        val dstK = kvKPool[nextSlot]
                        val dstV = kvVPool[nextSlot]

                        val kTensor = res[2] as OnnxTensor
                        val newLen = kTensor.info.shape[2].toInt()
                        dstK.clear()
                        dstK.put(kTensor.floatBuffer)
                        dstK.flip()

                        dstV.clear()
                        dstV.put((res[3] as OnnxTensor).floatBuffer)
                        dstV.flip()

                        activeKvSlot = nextSlot
                        kvLen = newLen
                        return StepLogits(lLogits, wLogits)
                    }
                }
            }
        }
    }

    private fun runGruStepInPlace(tokenId: Long, suffixId: Long): StepLogits {
        gTokBuf.clear()
        gTokBuf.put(tokenId)
        gTokBuf.flip()
        gSufBuf.clear()
        gSufBuf.put(suffixId)
        gSufBuf.flip()

        val curH1 = gH1Pool[activeGruSlot]
        val curH2 = gH2Pool[activeGruSlot]
        curH1.position(0)
        curH1.limit(gruHiddenSize)
        curH2.position(0)
        curH2.limit(gruHiddenSize)

        val idShape = longArrayOf(1L)
        val hShape = longArrayOf(1L, gruHiddenSize.toLong())

        OnnxTensor.createTensor(env, gTokBuf, idShape).use { tTok ->
            OnnxTensor.createTensor(env, gSufBuf, idShape).use { tSuf ->
                OnnxTensor.createTensor(env, curH1, hShape).use { tH1 ->
                    OnnxTensor.createTensor(env, curH2, hShape).use { tH2 ->
                        val inputs = mapOf(
                            "token_id" to tTok,
                            "suffix_id" to tSuf,
                            "h1" to tH1,
                            "h2" to tH2,
                        )
                        gruSession.run(inputs).use { res ->
                            val lBuf = (res[0] as OnnxTensor).floatBuffer
                            val lLogits = FloatArray(lBuf.remaining())
                            lBuf.get(lLogits)

                            val wBuf = (res[1] as OnnxTensor).floatBuffer
                            val wLogits = FloatArray(wBuf.remaining())
                            wBuf.get(wLogits)

                            val nextSlot = 1 - activeGruSlot
                            val dstH1 = gH1Pool[nextSlot]
                            val dstH2 = gH2Pool[nextSlot]
                            dstH1.clear()
                            dstH1.put((res[2] as OnnxTensor).floatBuffer)
                            dstH1.flip()
                            dstH2.clear()
                            dstH2.put((res[3] as OnnxTensor).floatBuffer)
                            dstH2.flip()
                            activeGruSlot = nextSlot

                            return StepLogits(lLogits, wLogits)
                        }
                    }
                }
            }
        }
    }

    private fun softmaxToDouble(logits: FloatArray): DoubleArray {
        val out = DoubleArray(logits.size)
        if (logits.isEmpty()) return out
        var maxVal = logits[0].toDouble()
        for (i in 1 until logits.size) {
            val v = logits[i].toDouble()
            if (v > maxVal) maxVal = v
        }
        var sum = 0.0
        for (i in logits.indices) {
            val e = exp(logits[i].toDouble() - maxVal)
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
        pythiaSession.close()
        gruSession.close()
    }

    companion object {
        private const val ALPHABET_SIZE = 26
        private const val P_BOS_ID = 0L
        private const val P_PERIOD_ID = 1L
        private const val G_UNK_ID = 1L
        private const val G_BOS_ID = 2L
        private const val G_SEP_ID = 3L
        private const val SPACE_PREFIX = "\u0120"
        private const val HARD_MAX_CTX = 108
        private const val MAX_SUBWORDS_PER_WORD = 2
        private const val MIN_CACHED_WORD_PROB = 0.00020
        private const val WORD_HEAD_LETTER_SHARE = 0.85

        private val CONTRACTION_BPE: Map<String, Pair<String, String>> = mapOf(
            "dont" to ("don" to "'t"),
            "cant" to ("can" to "'t"),
            "wont" to ("won" to "'t"),
            "didnt" to ("didn" to "'t"),
            "isnt" to ("isn" to "'t"),
            "wasnt" to ("wasn" to "'t"),
            "arent" to ("aren" to "'t"),
            "werent" to ("weren" to "'t"),
            "doesnt" to ("doesn" to "'t"),
            "havent" to ("haven" to "'t"),
            "hasnt" to ("hasn" to "'t"),
            "hadnt" to ("hadn" to "'t"),
            "couldnt" to ("couldn" to "'t"),
            "wouldnt" to ("wouldn" to "'t"),
            "shouldnt" to ("shouldn" to "'t"),
            "im" to ("I" to "'m"),
            "ive" to ("I" to "'ve"),
            "youre" to ("you" to "'re"),
            "youve" to ("you" to "'ve"),
            "youll" to ("you" to "'ll"),
            "youd" to ("you" to "'d"),
            "weve" to ("we" to "'ve"),
            "theyre" to ("they" to "'re"),
            "theyve" to ("they" to "'ve"),
            "theyll" to ("they" to "'ll"),
            "thats" to ("that" to "'s"),
            "theres" to ("there" to "'s"),
            "whats" to ("what" to "'s"),
            "lets" to ("let" to "'s"),
            "hes" to ("he" to "'s"),
            "shes" to ("she" to "'s"),
            "whos" to ("who" to "'s"),
            "heres" to ("here" to "'s"),
        )

        fun fromStreams(
            baseEngine: TrieBigramEngine,
            pythiaOnnxStream: InputStream,
            pythiaVocabStream: InputStream,
            pythiaHeadStream: InputStream,
            gruOnnxStream: InputStream,
            gruVocabStream: InputStream,
            gruSuffixStream: InputStream,
            gruHeadStream: InputStream,
            pythiaShare: Double = 0.60,
            neuralLetterWeight: Double = 0.90,
            neuralWordWeight: Double = 2.60,
            runWarmUp: Boolean = true,
        ): PythiaGruEnsembleEngine {
            return PythiaGruEnsembleEngine(
                baseEngine = baseEngine,
                pythiaOnnxBytes = pythiaOnnxStream.use { it.readBytes() },
                pythiaVocab = readLines(pythiaVocabStream),
                pythiaHeadWords = readLines(pythiaHeadStream),
                gruOnnxBytes = gruOnnxStream.use { it.readBytes() },
                gruInputVocab = readLines(gruVocabStream),
                gruSuffixVocab = readLines(gruSuffixStream),
                gruHeadWords = readLines(gruHeadStream),
                pythiaShare = pythiaShare,
                neuralLetterWeight = neuralLetterWeight,
                neuralWordWeight = neuralWordWeight,
            ).also { if (runWarmUp) it.warmUp() }
        }

        private fun readLines(stream: InputStream): List<String> {
            val list = ArrayList<String>(4096)
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                reader.forEachLine { line ->
                    val cleaned = line.trimEnd('\r', '\n')
                    if (cleaned.isNotEmpty()) list.add(cleaned)
                }
            }
            return list
        }
    }
}
