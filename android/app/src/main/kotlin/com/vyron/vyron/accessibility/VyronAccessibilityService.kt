package com.vyron.vyron.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.speech.tts.TextToSpeech
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.vyron.vyron.grounding.CoordinateMapper
import com.vyron.vyron.grounding.DisplayGeometry
import com.vyron.vyron.grounding.EncodedScreenshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

data class CapturedFrame(
    val bitmap: Bitmap,
    val encodedWebP: EncodedScreenshot,
    val geometry: DisplayGeometry,
    val capturedAtMs: Long
) {
    fun recycle() {
        if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }
}

class VyronAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var instance: VyronAccessibilityService? = null

        @Volatile
        var overlayHideCallback: ((Boolean) -> Unit)? = null

        @Volatile
        var onCommandDispatch: ((VyronAccessibilityService, String) -> Unit)? = null

        @Volatile
        var onCancelRequested: ((String) -> Unit)? = null

        private const val MIN_SCREENSHOT_INTERVAL_MS = 1050L
    }

    val serviceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var actionExecutor: ActionExecutor
        private set

    private val _uiContentEvents = MutableSharedFlow<Long>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val uiContentEvents: SharedFlow<Long> = _uiContentEvents.asSharedFlow()

    val lastUiEventAtMs: AtomicLong = AtomicLong(0L)
    private val lastScreenshotAtMs: AtomicLong = AtomicLong(0L)

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        actionExecutor = ActionExecutor(
            service = this,
            setAppOverlaysHidden = { hidden -> overlayHideCallback?.invoke(hidden) }
        )
        tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("ar"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg == "com.vyron.vyron") return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            val now = System.currentTimeMillis()
            lastUiEventAtMs.set(now)
            _uiContentEvents.tryEmit(now)
        }
    }

    override fun onInterrupt() {
        onCancelRequested?.invoke("توقفت الخدمة مؤقتاً من النظام")
    }

    override fun onDestroy() {
        onCancelRequested?.invoke("تم إيقاف خدمة الوصول")
        serviceScope.cancel()
        VyronCursorOverlay.detach()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        instance = null
        super.onDestroy()
    }

    fun speakBrief(text: String, enabled: Boolean) {
        if (enabled && ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vyron_tts")
        }
    }

    fun executeCommand(rawCommand: String) {
        val clean = rawCommand.trim()
        if (clean.isEmpty()) return
        onCommandDispatch?.invoke(this, clean)
    }

    fun cancelActiveTask(reason: String = "تم إيقاف المهمة فوراً") {
        onCancelRequested?.invoke(reason)
    }

    fun measureDisplay(): DisplayGeometry = CoordinateMapper.measureDisplay(this)

    fun pruneCurrentScreen(geometry: DisplayGeometry = measureDisplay()): PrunedScreenTree {
        return OcclusionPruner.prune(this, geometry)
    }

    fun currentForegroundPackage(): String {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return ""
        return try {
            root.packageName?.toString()?.lowercase(Locale.ROOT).orEmpty()
        } finally {
            OcclusionPruner.safeRecycle(root)
        }
    }

    /**
     * التقاط لقطة شاشة نظيفة بصيغة WebP (جودة 85) بدون أي مربعات Set-of-Mark:
     * - يخفي جميع الـ Overlays قبل 50ms ويعيدها فور الالتقاط.
     * - يراعي مهلة النظام بين اللقطات ويغلق HardwareBuffer فوراً لمنع تسرب الذاكرة.
     */
    suspend fun captureCleanScreenshot(
        maxLongEdge: Int = 1280,
        quality: Int = 85
    ): CapturedFrame? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null

        val elapsed = System.currentTimeMillis() - lastScreenshotAtMs.get()
        if (elapsed < MIN_SCREENSHOT_INTERVAL_MS) {
            delay(MIN_SCREENSHOT_INTERVAL_MS - elapsed)
        }

        val rawSoftBitmap: Bitmap = actionExecutor.withOverlaysHidden {
            lastScreenshotAtMs.set(System.currentTimeMillis())
            takeScreenshotBitmapSuspend()
        } ?: return null

        return withContext(Dispatchers.Default) {
            try {
                val encoded = CoordinateMapper.encodeCleanWebP(
                    source = rawSoftBitmap,
                    maxLongEdge = maxLongEdge,
                    quality = quality
                )
                val geometry = CoordinateMapper.measureDisplay(
                    context = this@VyronAccessibilityService,
                    imageWidth = encoded.width,
                    imageHeight = encoded.height
                )
                CapturedFrame(
                    bitmap = rawSoftBitmap,
                    encodedWebP = encoded,
                    geometry = geometry,
                    capturedAtMs = System.currentTimeMillis()
                )
            } catch (_: Exception) {
                if (!rawSoftBitmap.isRecycled) rawSoftBitmap.recycle()
                null
            }
        }
    }

    private suspend fun takeScreenshotBitmapSuspend(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                val hwBuffer = screenshot.hardwareBuffer
                                val soft: Bitmap? = try {
                                    val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                                    val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    wrapped?.recycle()
                                    copy
                                } catch (_: Exception) {
                                    null
                                } finally {
                                    try {
                                        hwBuffer.close()
                                    } catch (_: Exception) {
                                    }
                                }
                                if (cont.isActive) cont.resume(soft) else soft?.recycle()
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                    )
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
