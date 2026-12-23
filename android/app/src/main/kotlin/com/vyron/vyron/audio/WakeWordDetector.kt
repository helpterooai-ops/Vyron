package com.vyron.vyron.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * كاشف كلمة نداء محلي بالكامل (0 توكن أثناء الخمول) متوافق مع معمارية openWakeWord ONNX:
 * 1) melspectrogram.onnx: يحوّل إطار 1280 عينة (80ms @ 16kHz) إلى 5 إطارات Mel-spectrogram (32 قناة).
 * 2) embedding_model.onnx: يحوّل نافذة 76 إطار Mel إلى متجه سمات صوتية (96 بُعداً).
 * 3) wakeword.onnx: يصنّف نافذة 16 متجه سمات ويعيد احتمال كلمة النداء (0..1).
 */
class WakeWordDetector(
    private val context: Context,
    private val threshold: Float = 0.52f,
    private val cooldownMs: Long = 1600L
) {
    companion object {
        const val FRAME_SAMPLES = 1280 // 80ms @ 16kHz
        private const val MEL_BINS = 32
        private const val MEL_WINDOW_FRAMES = 76
        private const val MEL_BUFFER_MAX = 160
        private const val EMBEDDING_DIM = 96
        private const val EMBEDDING_WINDOW = 16

        private const val MODEL_DIR = "models"
        private const val MEL_ASSET = "$MODEL_DIR/melspectrogram.onnx"
        private const val EMB_ASSET = "$MODEL_DIR/embedding_model.onnx"
        private const val WAKE_ASSET = "$MODEL_DIR/wakeword.onnx"
    }

    private var ortEnv: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var embSession: OrtSession? = null
    private var wakeSession: OrtSession? = null

    private var melInputName: String = ""
    private var embInputName: String = ""
    private var wakeInputName: String = ""

    private val melFrames = ArrayDeque<FloatArray>(MEL_BUFFER_MAX + 8)
    private val embeddingFrames = ArrayDeque<FloatArray>(EMBEDDING_WINDOW + 4)

    private var lastTriggerAtMs: Long = 0L
    private var consecutiveHits: Int = 0

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    var statusMessage: String = "لم يُهيّأ بعد"
        private set

    @Synchronized
    fun initialize(): Boolean {
        if (isReady) return true
        return try {
            val melBytes = readAssetOrNull(MEL_ASSET)
            val embBytes = readAssetOrNull(EMB_ASSET)
            val wakeBytes = readAssetOrNull(WAKE_ASSET)

            if (melBytes == null || embBytes == null || wakeBytes == null) {
                statusMessage = "ملفات openWakeWord ONNX غير موجودة في assets/models/"
                isReady = false
                return false
            }

            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }

            val mSess = env.createSession(melBytes, opts)
            val eSess = env.createSession(embBytes, opts)
            val wSess = env.createSession(wakeBytes, opts)
            opts.close()

            ortEnv = env
            melSession = mSess
            embSession = eSess
            wakeSession = wSess

            melInputName = mSess.inputNames.first()
            embInputName = eSess.inputNames.first()
            wakeInputName = wSess.inputNames.first()

            resetState()
            isReady = true
            statusMessage = "openWakeWord ONNX جاهز محلياً (صفر توكن)"
            true
        } catch (e: Exception) {
            close()
            statusMessage = "تعذّر تهيئة openWakeWord: ${e.message ?: "خطأ ONNX"}"
            false
        }
    }

    @Synchronized
    fun resetState() {
        melFrames.clear()
        embeddingFrames.clear()
        consecutiveHits = 0
    }

    /**
     * معالجة إطار 1280 عينة (80ms) وإرجاع true فور التقاط كلمة النداء.
     */
    @Synchronized
    fun processFrame1280(pcmFrame: ShortArray): Boolean {
        if (!isReady || pcmFrame.size < FRAME_SAMPLES) return false
        val env = ortEnv ?: return false
        val mSess = melSession ?: return false
        val eSess = embSession ?: return false
        val wSess = wakeSession ?: return false

        val now = System.currentTimeMillis()
        if (now - lastTriggerAtMs < cooldownMs) return false

        return try {
            // 1) تحويل PCM16 إلى Float32 خام كما يتوقعه نموذج melspectrogram.onnx الرسمي لـ openWakeWord
            val audioFloats = FloatArray(FRAME_SAMPLES) { idx -> pcmFrame[idx].toFloat() }
            val newMelRows = runMelSpectrogram(env, mSess, audioFloats)
            for (row in newMelRows) {
                if (melFrames.size >= MEL_BUFFER_MAX) melFrames.removeFirst()
                melFrames.addLast(row)
            }

            if (melFrames.size < MEL_WINDOW_FRAMES) return false

            // 2) استخراج متجه السمات (96 بُعداً) من آخر 76 إطار Mel
            val embedding = runEmbedding(env, eSess)
            if (embeddingFrames.size >= EMBEDDING_WINDOW) embeddingFrames.removeFirst()
            embeddingFrames.addLast(embedding)

            if (embeddingFrames.size < EMBEDDING_WINDOW) return false

            // 3) تصنيف كلمة النداء من آخر 16 متجه سمات
            val score = runClassifier(env, wSess)
            if (score >= threshold) {
                consecutiveHits++
                if (consecutiveHits >= 2) {
                    lastTriggerAtMs = now
                    resetState()
                    return true
                }
            } else {
                consecutiveHits = 0
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun runMelSpectrogram(
        env: OrtEnvironment,
        session: OrtSession,
        audioFloats: FloatArray
    ): List<FloatArray> {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(audioFloats),
            longArrayOf(1L, FRAME_SAMPLES.toLong())
        )
        return tensor.use { input ->
            session.run(mapOf(melInputName to input)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                val total = fb.remaining()
                val raw = FloatArray(total)
                fb.get(raw)

                // التطبيع المعتمد في openWakeWord: x / 10.0 + 2.0
                val rowCount = (total / MEL_BINS).coerceAtLeast(1)
                val rows = ArrayList<FloatArray>(rowCount)
                for (r in 0 until rowCount) {
                    val row = FloatArray(MEL_BINS) { c ->
                        (raw[r * MEL_BINS + c] / 10.0f) + 2.0f
                    }
                    rows.add(row)
                }
                rows
            }
        }
    }

    private fun runEmbedding(env: OrtEnvironment, session: OrtSession): FloatArray {
        val windowFlat = FloatArray(MEL_WINDOW_FRAMES * MEL_BINS)
        val startOffset = melFrames.size - MEL_WINDOW_FRAMES
        var outIdx = 0
        for (i in startOffset until melFrames.size) {
            val row = melFrames[i]
            System.arraycopy(row, 0, windowFlat, outIdx, MEL_BINS)
            outIdx += MEL_BINS
        }

        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(windowFlat),
            longArrayOf(1L, MEL_WINDOW_FRAMES.toLong(), MEL_BINS.toLong(), 1L)
        )
        return tensor.use { input ->
            session.run(mapOf(embInputName to input)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                val emb = FloatArray(EMBEDDING_DIM)
                val toRead = fb.remaining().coerceAtMost(EMBEDDING_DIM)
                fb.get(emb, 0, toRead)
                emb
            }
        }
    }

    private fun runClassifier(env: OrtEnvironment, session: OrtSession): Float {
        val flat = FloatArray(EMBEDDING_WINDOW * EMBEDDING_DIM)
        var outIdx = 0
        for (i in 0 until EMBEDDING_WINDOW) {
            val emb = embeddingFrames[i]
            System.arraycopy(emb, 0, flat, outIdx, EMBEDDING_DIM)
            outIdx += EMBEDDING_DIM
        }

        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(flat),
            longArrayOf(1L, EMBEDDING_WINDOW.toLong(), EMBEDDING_DIM.toLong())
        )
        return tensor.use { input ->
            session.run(mapOf(wakeInputName to input)).use { result ->
                val outTensor = result[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                if (fb.remaining() > 0) fb.get(0) else 0f
            }
        }
    }

    private fun readAssetOrNull(assetPath: String): ByteArray? {
        return try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun close() {
        isReady = false
        try {
            wakeSession?.close()
        } catch (_: Exception) {
        }
        try {
            embSession?.close()
        } catch (_: Exception) {
        }
        try {
            melSession?.close()
        } catch (_: Exception) {
        }
        wakeSession = null
        embSession = null
        melSession = null
        ortEnv = null
        resetState()
    }
}
