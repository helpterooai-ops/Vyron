package com.vyron.vyron.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt

enum class VadFrameDecision {
    WAITING_FOR_SPEECH,
    SPEAKING,
    UTTERANCE_COMPLETE,
    INITIAL_TIMEOUT
}

/**
 * كاشف نشاط صوتي عصبي محلي باستخدام نموذج Silero VAD ONNX (16kHz، نافذة 512 عينة = 32ms):
 * - يقتطع جملة المستخدم تلقائياً عند بلوغ صمت متصل مدته 800ms بعد بدء الكلام.
 * - يدعم تلقائياً Silero VAD v5 (state=[2,1,128] + context 64 عينة) وv4 (h/c=[2,1,64]).
 */
class SileroVadSegmenter(
    private val context: Context,
    private val speechThreshold: Float = 0.48f,
    private val silenceEndMs: Long = 800L,
    private val maxUtteranceMs: Long = 12_000L,
    private val initialSpeechTimeoutMs: Long = 4_500L
) {
    companion object {
        const val SAMPLE_RATE = 16_000
        const val WINDOW_SAMPLES = 512 // 32ms @ 16kHz
        private const val FRAME_MS = 32L
        private const val CONTEXT_SAMPLES_V5 = 64
        private const val MODEL_ASSET = "models/silero_vad.onnx"
    }

    private var ortEnv: OrtEnvironment? = null
    private var vadSession: OrtSession? = null
    private var isV5Model: Boolean = true
    private var srIsScalar: Boolean = true

    // حالة النموذج العصبي بين الإطارات المتتابعة
    private var stateV5 = FloatArray(2 * 1 * 128)
    private var contextV5 = FloatArray(CONTEXT_SAMPLES_V5)
    private var hV4 = FloatArray(2 * 1 * 64)
    private var cV4 = FloatArray(2 * 1 * 64)

    // عدادات اقتطاع الجملة
    private var speechStarted = false
    private var elapsedWaitingMs = 0L
    private var elapsedSpeakingMs = 0L
    private var trailingSilenceMs = 0L
    private var activeSpeechFrames = 0

    @Volatile
    var isNeuralReady: Boolean = false
        private set

    @Synchronized
    fun initialize(): Boolean {
        if (isNeuralReady) return true
        return try {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            }
            val session = env.createSession(bytes, opts)
            opts.close()

            val inputs = session.inputNames
            isV5Model = inputs.contains("state")
            val srInfo = session.inputInfo["sr"]?.info as? TensorInfo
            srIsScalar = srInfo != null && srInfo.shape.isEmpty()

            ortEnv = env
            vadSession = session
            resetUtterance()
            isNeuralReady = true
            true
        } catch (_: Exception) {
            isNeuralReady = false
            false
        }
    }

    @Synchronized
    fun resetUtterance() {
        stateV5.fill(0f)
        contextV5.fill(0f)
        hV4.fill(0f)
        cV4.fill(0f)
        speechStarted = false
        elapsedWaitingMs = 0L
        elapsedSpeakingMs = 0L
        trailingSilenceMs = 0L
        activeSpeechFrames = 0
    }

    /** فحص احتمالية الكلام في إطار 512 عينة بدون تغيير حالة الاقتطاع (للاستخدام السريع) */
    @Synchronized
    fun computeSpeechProbability(pcm512: ShortArray): Float {
        if (pcm512.size < WINDOW_SAMPLES) return 0f
        if (!isNeuralReady) {
            return fallbackEnergyProb(pcm512)
        }
        return try {
            if (isV5Model) inferV5(pcm512) else inferV4(pcm512)
        } catch (_: Exception) {
            fallbackEnergyProb(pcm512)
        }
    }

    /** تغذية إطار 512 عينة داخل جلسة اقتطاع جملة واحدة بحد صمت 800ms */
    @Synchronized
    fun feedUtteranceFrame(pcm512: ShortArray): VadFrameDecision {
        val prob = computeSpeechProbability(pcm512)
        val isSpeech = prob >= speechThreshold

        if (!speechStarted) {
            elapsedWaitingMs += FRAME_MS
            if (isSpeech) {
                activeSpeechFrames++
                if (activeSpeechFrames >= 2) {
                    speechStarted = true
                    elapsedSpeakingMs = activeSpeechFrames * FRAME_MS
                    trailingSilenceMs = 0L
                    return VadFrameDecision.SPEAKING
                }
            } else {
                activeSpeechFrames = 0
            }
            return if (elapsedWaitingMs >= initialSpeechTimeoutMs) {
                VadFrameDecision.INITIAL_TIMEOUT
            } else {
                VadFrameDecision.WAITING_FOR_SPEECH
            }
        }

        elapsedSpeakingMs += FRAME_MS
        if (isSpeech) {
            trailingSilenceMs = 0L
            activeSpeechFrames++
        } else {
            trailingSilenceMs += FRAME_MS
        }

        if (trailingSilenceMs >= silenceEndMs || elapsedSpeakingMs >= maxUtteranceMs) {
            return VadFrameDecision.UTTERANCE_COMPLETE
        }
        return VadFrameDecision.SPEAKING
    }

    private fun inferV5(pcm512: ShortArray): Float {
        val env = ortEnv ?: return 0f
        val session = vadSession ?: return 0f

        val inputFloats = FloatArray(CONTEXT_SAMPLES_V5 + WINDOW_SAMPLES)
        System.arraycopy(contextV5, 0, inputFloats, 0, CONTEXT_SAMPLES_V5)
        for (i in 0 until WINDOW_SAMPLES) {
            inputFloats[CONTEXT_SAMPLES_V5 + i] = pcm512[i] / 32768.0f
        }
        // تحديث سياق الـ 64 عينة للإطار التالي
        System.arraycopy(inputFloats, WINDOW_SAMPLES, contextV5, 0, CONTEXT_SAMPLES_V5)

        val inputTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(inputFloats),
            longArrayOf(1L, inputFloats.size.toLong())
        )
        val stateTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(stateV5),
            longArrayOf(2L, 1L, 128L)
        )
        val srShape = if (srIsScalar) longArrayOf() else longArrayOf(1L)
        val srTensor = OnnxTensor.createTensor(
            env,
            LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())),
            srShape
        )

        return inputTensor.use { inT ->
            stateTensor.use { stT ->
                srTensor.use { srT ->
                    val inputs = mapOf("input" to inT, "state" to stT, "sr" to srT)
                    session.run(inputs).use { res ->
                        val probBuf = (res[0] as OnnxTensor).floatBuffer
                        val prob = if (probBuf.remaining() > 0) probBuf.get(0) else 0f
                        if (res.size() > 1) {
                            val nextStateBuf = (res[1] as OnnxTensor).floatBuffer
                            val count = nextStateBuf.remaining().coerceAtMost(stateV5.size)
                            nextStateBuf.get(stateV5, 0, count)
                        }
                        prob
                    }
                }
            }
        }
    }

    private fun inferV4(pcm512: ShortArray): Float {
        val env = ortEnv ?: return 0f
        val session = vadSession ?: return 0f

        val inputFloats = FloatArray(WINDOW_SAMPLES) { i -> pcm512[i] / 32768.0f }
        val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputFloats), longArrayOf(1L, WINDOW_SAMPLES.toLong()))
        val hTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(hV4), longArrayOf(2L, 1L, 64L))
        val cTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(cV4), longArrayOf(2L, 1L, 64L))
        val srShape = if (srIsScalar) longArrayOf() else longArrayOf(1L)
        val srTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())), srShape)

        return inputTensor.use { inT ->
            hTensor.use { hT ->
                cTensor.use { cT ->
                    srTensor.use { srT ->
                        val inputs = mapOf("input" to inT, "h" to hT, "c" to cT, "sr" to srT)
                        session.run(inputs).use { res ->
                            val probBuf = (res[0] as OnnxTensor).floatBuffer
                            val prob = if (probBuf.remaining() > 0) probBuf.get(0) else 0f
                            if (res.size() >= 3) {
                                val hn = (res[1] as OnnxTensor).floatBuffer
                                hn.get(hV4, 0, hn.remaining().coerceAtMost(hV4.size))
                                val cn = (res[2] as OnnxTensor).floatBuffer
                                cn.get(cV4, 0, cn.remaining().coerceAtMost(cV4.size))
                            }
                            prob
                        }
                    }
                }
            }
        }
    }

    private fun fallbackEnergyProb(pcm: ShortArray): Float {
        var sumSq = 0.0
        for (i in 0 until WINDOW_SAMPLES) {
            val s = pcm[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / WINDOW_SAMPLES)
        return (rms / 1400.0).toFloat().coerceIn(0f, 1f)
    }

    @Synchronized
    fun close() {
        isNeuralReady = false
        try {
            vadSession?.close()
        } catch (_: Exception) {
        }
        vadSession = null
        ortEnv = null
    }
}
