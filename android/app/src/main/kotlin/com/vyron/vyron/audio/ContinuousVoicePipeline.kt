package com.vyron.vyron.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.vyron.vyron.agent.AudioTranscriptionResult
import com.vyron.vyron.agent.GeminiUnifiedProvider
import com.vyron.vyron.bridge.VyronEventBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ContinuousVoicePipeline(
    private val context: Context,
    private val onStateVisualChanged: (listening: Boolean, hearing: Boolean) -> Unit,
    private val onCommandTranscribed: (command: String, tokens: Int, model: String) -> Unit
) {
    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val RING_BUFFER_SAMPLES = 24_000 // 1.5 ثانية
        private const val VAD_FRAME_SIZE = SileroVadSegmenter.WINDOW_SAMPLES // 512 عينة = 32ms
        private const val WAKE_FRAME_SIZE = WakeWordDetector.FRAME_SAMPLES   // 1280 عينة = 80ms
        private const val MIN_UTTERANCE_SAMPLES = 6_400 // 400ms
    }

    private enum class PipelineMode {
        IDLE_WATCH,
        CAPTURING_COMMAND
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val pipelineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val ringBuffer = AudioRingBuffer(RING_BUFFER_SAMPLES)
    private val wakeDetector = WakeWordDetector(context)
    private val vadSegmenter = SileroVadSegmenter(context, silenceEndMs = 800L)

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val manualTriggerRequested = AtomicBoolean(false)
    private val transcribing = AtomicBoolean(false)

    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var activeFocusRequest: AudioFocusRequest? = null

    fun start() {
        if (running.getAndSet(true)) return
        paused.set(false)

        captureJob = pipelineScope.launch {
            val wakeOk = wakeDetector.initialize()
            val vadOk = vadSegmenter.initialize()
            VyronEventBus.emit(
                "status",
                "الصوت المحلي: WakeWord=${if (wakeOk) "ONNX" else "غير متوفر"} | SileroVAD=${if (vadOk) "ONNX" else "طاقة"}"
            )
            runAudioLoop()
        }
    }

    fun stop() {
        running.set(false)
        paused.set(false)
        manualTriggerRequested.set(false)
        captureJob?.cancel()
        captureJob = null
        releaseAudioRecord()
        abandonMediaAudioFocus()
        wakeDetector.close()
        vadSegmenter.close()
        pipelineScope.cancel()
        onStateVisualChanged(false, false)
    }

    fun setPaused(shouldPause: Boolean) {
        val prev = paused.getAndSet(shouldPause)
        if (shouldPause && !prev) {
            releaseAudioRecord()
            abandonMediaAudioFocus()
            ringBuffer.clear()
            wakeDetector.resetState()
            vadSegmenter.resetUtterance()
            onStateVisualChanged(false, false)
        }
    }

    /** بدء التقاط جملة فوراً (يُستخدم عند فتح الشريط العلوي يدوياً) */
    fun triggerImmediateCapture() {
        manualTriggerRequested.set(true)
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecord(): AudioRecord? {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(VAD_FRAME_SIZE * 8 * 2)

            // استخدام AudioSource.VOICE_RECOGNITION حصراً بدون VOICE_COMMUNICATION
            // للحفاظ الكامل على جودة صوت فيديوهات تيك توك ويوتيوب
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
            rec.startRecording()
            audioRecord = rec
            rec
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseAudioRecord() {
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

    /** طلب تركيز الصوت الحصري المؤقت لإيقاف/خفض صوت تيك توك ويوتيوب لحظياً */
    private fun requestMediaAudioFocus() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                activeFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {
        }
    }

    /** تحرير تركيز الصوت فور انتهاء التقاط جملة المستخدم */
    private fun abandonMediaAudioFocus() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                activeFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    private fun runAudioLoop() {
        val readFrame = ShortArray(VAD_FRAME_SIZE)
        val wakeAccum = ShortArray(WAKE_FRAME_SIZE)
        var wakeAccumPos = 0

        var mode = PipelineMode.IDLE_WATCH
        val capturedSamples = ArrayList<Short>(SAMPLE_RATE * 6)
        var directVadHitStreak = 0

        onStateVisualChanged(true, false)

        while (running.get() && pipelineScope.isActive) {
            if (paused.get()) {
                if (mode == PipelineMode.CAPTURING_COMMAND) {
                    mode = PipelineMode.IDLE_WATCH
                    capturedSamples.clear()
                    abandonMediaAudioFocus()
                }
                wakeAccumPos = 0
                directVadHitStreak = 0
                try {
                    Thread.sleep(90L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val rec = audioRecord ?: openAudioRecord()
            if (rec == null) {
                try {
                    Thread.sleep(900L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            val read = try {
                rec.read(readFrame, 0, readFrame.size)
            } catch (_: Exception) {
                -1
            }

            if (read <= 0) {
                releaseAudioRecord()
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }

            // كتابة دائمة في الـ Ring Buffer (1.5 ثانية) لضمان عدم قص بداية الكلام
            ringBuffer.write(readFrame, read)

            if (mode == PipelineMode.IDLE_WATCH) {
                var shouldStartCapture = false
                var includeFullPreRoll = true

                if (manualTriggerRequested.getAndSet(false)) {
                    shouldStartCapture = true
                    includeFullPreRoll = false
                } else {
                    val useLocalWakeWord = VyronEventBus.wakeWordEnabled && wakeDetector.isReady
                    if (useLocalWakeWord) {
                        // تجميع إطارات 1280 عينة (80ms) لتمريرها لـ openWakeWord محلياً بصفر توكن
                        var srcIdx = 0
                        while (srcIdx < read) {
                            val toCopy = (WAKE_FRAME_SIZE - wakeAccumPos).coerceAtMost(read - srcIdx)
                            System.arraycopy(readFrame, srcIdx, wakeAccum, wakeAccumPos, toCopy)
                            wakeAccumPos += toCopy
                            srcIdx += toCopy
                            if (wakeAccumPos >= WAKE_FRAME_SIZE) {
                                wakeAccumPos = 0
                                if (wakeDetector.processFrame1280(wakeAccum)) {
                                    shouldStartCapture = true
                                    includeFullPreRoll = false
                                    break
                                }
                            }
                        }
                    } else if (!VyronEventBus.mediaProtection || !audioManager.isMusicActive) {
                        // عند تعطيل كلمة النداء (أو عدم وجود ملفها): كشف الكلام محلياً بـ Silero VAD
                        // مع منع الالتقاط التلقائي أثناء تشغيل موسيقى/فيديو إذا كانت الحماية مفعلة
                        if (read == VAD_FRAME_SIZE) {
                            val prob = vadSegmenter.computeSpeechProbability(readFrame)
                            if (prob >= 0.62f) {
                                directVadHitStreak++
                                if (directVadHitStreak >= 3) {
                                    directVadHitStreak = 0
                                    shouldStartCapture = true
                                    includeFullPreRoll = true
                                }
                            } else {
                                directVadHitStreak = 0
                            }
                        }
                    }
                }

                if (shouldStartCapture) {
                    if (VyronEventBus.mediaProtection) {
                        requestMediaAudioFocus()
                    }
                    mode = PipelineMode.CAPTURING_COMMAND
                    vadSegmenter.resetUtterance()
                    capturedSamples.clear()

                    // حقن الـ Ring Buffer (1.5 ثانية كاملة أو 450ms بعد كلمة النداء)
                    val preRoll = if (includeFullPreRoll) {
                        ringBuffer.snapshotLast(RING_BUFFER_SAMPLES)
                    } else {
                        ringBuffer.snapshotLast(7_200) // 450ms لالتقاط أول كلمة تلي النداء مباشرة
                    }
                    for (s in preRoll) capturedSamples.add(s)

                    onStateVisualChanged(true, true)
                    VyronEventBus.emit("status", "جاري الاستماع لأمرك (Silero VAD)...")
                }
            } else {
                // طور CAPTURING_COMMAND: تجميع الصوت حتى صمت 800ms وفق Silero VAD
                for (i in 0 until read) capturedSamples.add(readFrame[i])

                if (read == VAD_FRAME_SIZE) {
                    when (vadSegmenter.feedUtteranceFrame(readFrame)) {
                        VadFrameDecision.UTTERANCE_COMPLETE -> {
                            val pcmCopy = ShortArray(capturedSamples.size) { idx -> capturedSamples[idx] }
                            capturedSamples.clear()
                            mode = PipelineMode.IDLE_WATCH
                            wakeDetector.resetState()
                            abandonMediaAudioFocus()
                            onStateVisualChanged(true, false)

                            if (pcmCopy.size >= MIN_UTTERANCE_SAMPLES) {
                                dispatchForTranscription(pcmCopy)
                            }
                        }
                        VadFrameDecision.INITIAL_TIMEOUT -> {
                            capturedSamples.clear()
                            mode = PipelineMode.IDLE_WATCH
                            wakeDetector.resetState()
                            abandonMediaAudioFocus()
                            onStateVisualChanged(true, false)
                        }
                        else -> Unit
                    }
                }
            }
        }

        releaseAudioRecord()
        abandonMediaAudioFocus()
    }

    private fun dispatchForTranscription(pcmSamples: ShortArray) {
        if (!transcribing.compareAndSet(false, true)) return

        pipelineScope.launch {
            try {
                // ضغط المقطع الصوتي إلى Opus/OGG قبل الإرسال
                val clip = OpusAudioEncoder.encode(context, pcmSamples)
                val res = if (VyronEventBus.sttProvider == "whisper_api" &&
                    VyronEventBus.sttApiKey.isNotBlank() &&
                    VyronEventBus.sttBaseUrl.isNotBlank()
                ) {
                    transcribeViaWhisperApi(clip)
                } else {
                    val routinesHint = VyronEventBus.routines
                        .take(6)
                        .joinToString(", ") { it.trigger }
                    GeminiUnifiedProvider(context, VyronEventBus.geminiApiKey).transcribeAudio(
                        audioBase64 = clip.base64,
                        mimeType = clip.mimeType,
                        routinesHint = routinesHint
                    )
                }

                if (res.ok && res.transcript.isNotBlank()) {
                    onCommandTranscribed(res.transcript, res.tokensUsed, res.modelUsed)
                }
            } finally {
                transcribing.set(false)
            }
        }
    }

    /** إرسال ملف Opus/OGG عبر Multipart إلى Whisper-large-v3-turbo (متوافق مع Groq/OpenAI) */
    private fun transcribeViaWhisperApi(clip: EncodedAudioClip): AudioTranscriptionResult {
        var conn: HttpURLConnection? = null
        return try {
            val boundary = "----VyronBoundary${UUID.randomUUID().toString().replace("-", "")}"
            val endpoint = VyronEventBus.sttBaseUrl.trim()
            val model = VyronEventBus.sttModel.trim().ifEmpty { "whisper-large-v3-turbo" }

            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 18_000
                doOutput = true
                setRequestProperty("Authorization", "Bearer ${VyronEventBus.sttApiKey.trim()}")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }

            DataOutputStream(conn.outputStream).use { out ->
                // حقل model
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"model\"\r\n\r\n")
                out.writeBytes("$model\r\n")

                // حقل language
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"language\"\r\n\r\n")
                out.writeBytes("ar\r\n")

                // حقل الملف الصوتي المضغوط Opus/OGG
                out.writeBytes("--$boundary\r\n")
                out.writeBytes(
                    "Content-Disposition: form-data; name=\"file\"; filename=\"command.${clip.fileExtension}\"\r\n"
                )
                out.writeBytes("Content-Type: ${clip.mimeType}\r\n\r\n")
                out.write(clip.bytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()

            if (code in 200..299) {
                val text = JSONObject(body).optString("text", "").trim()
                AudioTranscriptionResult(
                    ok = text.isNotEmpty(),
                    transcript = text,
                    tokensUsed = 0,
                    modelUsed = model
                )
            } else {
                AudioTranscriptionResult(false)
            }
        } catch (_: Exception) {
            AudioTranscriptionResult(false)
        } finally {
            conn?.disconnect()
        }
    }
}
