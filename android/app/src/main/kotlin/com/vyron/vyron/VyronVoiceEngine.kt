package com.vyron.vyron

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class VyronVoiceEngine(
    private val isMediaPlayingProvider: () -> Boolean,
    private val onVoiceActivity: (Boolean) -> Unit,
    private val onSpeechCaptured: (wavBase64: String, durationMs: Long) -> Unit
) {
    companion object {
        private const val SAMPLE_RATE = 16000
        private const val FRAME_SAMPLES = 800 // 50ms لكل إطار صوتي
        private const val PRE_ROLL_SAMPLES = 16000 // ثانية كاملة مخزّنة مسبقاً لمنع قص أول كلمة
        private const val MIN_SPEECH_MS = 520L
        private const val MAX_SPEECH_MS = 12500L
        private const val SILENCE_END_FRAMES = 17 // 850ms صمت لإنهاء الجملة بسلاسة
    }

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null

    fun start() {
        if (running.getAndSet(true)) return
        paused.set(false)
        workerThread = Thread({ captureLoop() }, "VyronVoiceVAD").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun stop() {
        running.set(false)
        paused.set(false)
        releaseHardware()
        workerThread?.interrupt()
        workerThread = null
        onVoiceActivity(false)
    }

    fun setPaused(shouldPause: Boolean) {
        val prev = paused.getAndSet(shouldPause)
        if (shouldPause && !prev) {
            releaseHardware()
            onVoiceActivity(false)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openHardware(): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_SAMPLES * 4 * 2)

            val rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                return null
            }

            // تفعيل إلغاء الصدى وكتم الضوضاء العتادي على معالج الصوت
            val sid = rec.audioSessionId
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    aec = AcousticEchoCanceler.create(sid)?.apply { enabled = true }
                }
            } catch (_: Exception) {
            }
            try {
                if (NoiseSuppressor.isAvailable()) {
                    ns = NoiseSuppressor.create(sid)?.apply { enabled = true }
                }
            } catch (_: Exception) {
            }

            rec.startRecording()
            audioRecord = rec
            rec
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseHardware() {
        try {
            aec?.release()
        } catch (_: Exception) {
        }
        aec = null
        try {
            ns?.release()
        } catch (_: Exception) {
        }
        ns = null
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        try {
            audioRecord?.release()
        } catch (_: Exception) {
        }
        audioRecord = null
    }

    private fun captureLoop() {
        val frame = ShortArray(FRAME_SAMPLES)
        val preRoll = ShortArray(PRE_ROLL_SAMPLES)
        var preRollPos = 0
        var preRollCount = 0

        var noiseFloor = 340.0
        var inSpeech = false
        var activeTriggerStreak = 0
        var silenceFrames = 0
        var speechStartMs = 0L
        var activeVoiceFrames = 0
        val speechPcm = ByteArrayOutputStream(64 * 1024)

        while (running.get()) {
            if (paused.get()) {
                if (inSpeech) {
                    inSpeech = false
                    speechPcm.reset()
                    onVoiceActivity(false)
                }
                preRollCount = 0
                preRollPos = 0
                activeTriggerStreak = 0
                try {
                    Thread.sleep(140L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val rec = audioRecord ?: openHardware()
            if (rec == null) {
                try {
                    Thread.sleep(1200L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val read = try {
                rec.read(frame, 0, frame.size)
            } catch (_: Exception) {
                -1
            }

            if (read <= 0) {
                releaseHardware()
                try {
                    Thread.sleep(300L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val rms = computeRms(frame, read)
            val mediaActive = VyronEventBus.mediaProtection && isMediaPlayingProvider()
            val startThreshold = maxOf(
                noiseFloor * if (mediaActive) 2.9 else 2.25,
                if (mediaActive) 1050.0 else 480.0
            )
            val sustainThreshold = maxOf(
                noiseFloor * if (mediaActive) 1.85 else 1.45,
                if (mediaActive) 620.0 else 300.0
            )

            if (!inSpeech) {
                // تحديث مستوى ضوضاء الغرفة تدريجياً في فترات الهدوء
                if (rms < startThreshold) {
                    noiseFloor = (noiseFloor * 0.94 + rms * 0.06).coerceIn(140.0, 1800.0)
                    activeTriggerStreak = 0
                } else {
                    activeTriggerStreak++
                }

                // تخزين مستمر في الذاكرة الدائرية المسبقة (ثانية كاملة)
                for (i in 0 until read) {
                    preRoll[preRollPos] = frame[i]
                    preRollPos = (preRollPos + 1) % PRE_ROLL_SAMPLES
                    if (preRollCount < PRE_ROLL_SAMPLES) preRollCount++
                }

                // بدء الكلام بعد إطارين نشطين متتاليين (100ms) لتجاهل الطرقات المفاجئة
                if (activeTriggerStreak >= 2) {
                    inSpeech = true
                    silenceFrames = 0
                    activeVoiceFrames = 2
                    speechStartMs = System.currentTimeMillis()
                    speechPcm.reset()

                    // تفريغ الذاكرة المسبقة كاملة لضمان التقاط الكلمة الأولى 100%
                    val startIdx = if (preRollCount < PRE_ROLL_SAMPLES) 0 else preRollPos
                    for (i in 0 until preRollCount) {
                        appendShortLE(speechPcm, preRoll[(startIdx + i) % PRE_ROLL_SAMPLES])
                    }
                    preRollCount = 0
                    preRollPos = 0
                    onVoiceActivity(true)
                }
            } else {
                appendSamplesLE(speechPcm, frame, read)
                if (rms >= sustainThreshold) {
                    silenceFrames = 0
                    activeVoiceFrames++
                } else {
                    silenceFrames++
                }

                val elapsed = System.currentTimeMillis() - speechStartMs
                if (silenceFrames >= SILENCE_END_FRAMES || elapsed >= MAX_SPEECH_MS) {
                    inSpeech = false
                    activeTriggerStreak = 0
                    onVoiceActivity(false)

                    val rawBytes = speechPcm.toByteArray()
                    speechPcm.reset()

                    // نتأكد أن المقطع يحتوي على كلام فعلي وليس ضجة قصيرة
                    if (elapsed >= MIN_SPEECH_MS && activeVoiceFrames >= 6 && rawBytes.size > 12000) {
                        val wavBytes = wrapPcmAsWav(rawBytes)
                        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
                        onSpeechCaptured(b64, elapsed)
                    }
                }
            }
        }

        releaseHardware()
    }

    private fun computeRms(samples: ShortArray, count: Int): Double {
        var sum = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    private fun appendShortLE(out: ByteArrayOutputStream, sample: Short) {
        out.write(sample.toInt() and 0xFF)
        out.write((sample.toInt() shr 8) and 0xFF)
    }

    private fun appendSamplesLE(out: ByteArrayOutputStream, samples: ShortArray, count: Int) {
        for (i in 0 until count) {
            appendShortLE(out, samples[i])
        }
    }

    private fun wrapPcmAsWav(pcmData: ByteArray): ByteArray {
        val totalDataLen = pcmData.size + 36
        val byteRate = SAMPLE_RATE * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // AudioFormat = PCM
            putShort(1) // Mono
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort(2) // BlockAlign
            putShort(16) // BitsPerSample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()

        val result = ByteArray(44 + pcmData.size)
        System.arraycopy(header, 0, result, 0, 44)
        System.arraycopy(pcmData, 0, result, 44, pcmData.size)
        return result
    }
}
