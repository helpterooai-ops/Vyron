package com.vyron.vyron

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class VyronAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var instance: VyronAccessibilityService? = null
    }

    private data class InstalledAppInfo(
        val packageName: String,
        val displayLabel: String
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val taskGeneration = AtomicInteger(0)

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastScreenshotAtMs = 0L

    // حارس منع الحلقات والتكرار وسحب المستخدم بعد خروجه
    private var expectedWorkPackage: String = ""
    private var consecutiveNoChange: Int = 0
    private var lastActionFingerprint: String = ""

    private var pendingRiskX = 0f
    private var pendingRiskY = 0f
    private var pendingRiskGoal: String? = null
    private var pendingRiskPlan: String = ""
    private var pendingRiskHistory: MutableList<String> = mutableListOf()

    private val sensitiveKeywords = listOf(
        "ارسال", "إرسال", "حذف", "مسح", "ازاله", "إزالة",
        "دفع", "شراء", "اتصال", "مكالمه", "نشر",
        "send", "delete", "remove", "pay", "buy", "call", "post"
    )

    private val appAliases = mapOf(
        "واتساب" to listOf("whatsapp", "واتساب", "واتس"),
        "واتس" to listOf("whatsapp", "واتساب", "واتس"),
        "يوتيوب" to listOf("youtube", "يوتيوب"),
        "اليوتيوب" to listOf("youtube", "يوتيوب"),
        "تيك توك" to listOf("tiktok", "musically", "trill", "تيك توك", "تيكتوك"),
        "التيك توك" to listOf("tiktok", "musically", "trill", "تيك توك", "تيكتوك"),
        "تيكتوك" to listOf("tiktok", "musically", "trill", "تيك توك", "تيكتوك"),
        "جوجل كروم" to listOf("chrome", "كروم", "جوجل كروم"),
        "قوقل كروم" to listOf("chrome", "كروم", "جوجل كروم"),
        "كروم" to listOf("chrome", "كروم"),
        "فايرفوكس" to listOf("firefox", "فايرفوكس"),
        "تليجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "تلجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "انستقرام" to listOf("instagram", "انستقرام", "انستا"),
        "انستا" to listOf("instagram", "انستقرام", "انستا"),
        "الاعدادات" to listOf("settings", "الإعدادات", "الضبط"),
        "الضبط" to listOf("settings", "الإعدادات", "الضبط"),
        "الكاميرا" to listOf("camera", "الكاميرا"),
        "الخرائط" to listOf("maps", "خرائط"),
        "الهاتف" to listOf("phone", "dialer", "الهاتف", "الاتصال"),
        "الرسائل" to listOf("messages", "الرسائل"),
        "المعرض" to listOf("gallery", "photos", "المعرض", "الاستوديو"),
        "سناب" to listOf("snapchat", "سناب"),
        "فيسبوك" to listOf("facebook", "فيسبوك"),
        "المتجر" to listOf("play store", "vending", "متجر")
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        VyronEventBus.loadPersisted(this)
        tts = TextToSpeech(this, this)
        VyronEventBus.emit("status", "محرك الرؤية الدقيقة والحماية متصل وجاهز")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("ar"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        taskGeneration.incrementAndGet()
        VyronCursorOverlay.detach()
        tts?.stop()
        tts?.shutdown()
        instance = null
        super.onDestroy()
    }

    /** إيقاف طارئ فوري (يُستدعى بلمسة واحدة على الزر العائم أو بالأمر الصوتي «توقف») */
    fun cancelActiveTask(reason: String = "تم إيقاف المهمة فوراً") {
        taskGeneration.incrementAndGet()
        clearPendingRisk()
        resetLoopGuards()
        VyronCursorOverlay.scheduleHide(150L)
        VyronEventBus.setExecuting(false)
        report(reason, "توقّفت")
    }

    fun currentForegroundPackage(): String {
        return findBestActiveRoot()?.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
    }

    private fun getRealScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1))
        } else {
            val dm = resources.displayMetrics
            Pair(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
        }
    }

    private fun getSystemBarInsets(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val insets = wm.currentWindowMetrics.windowInsets
                val top = insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top
                val bottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
                return Pair(top, bottom)
            } catch (_: Exception) {
            }
        }
        val topId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val top = if (topId > 0) resources.getDimensionPixelSize(topId) else 72
        return Pair(top, 48)
    }

    /** اكتشاف ارتفاع لوحة المفاتيح المفتوحة حتى لا يُرقَّم أو يُنقر أي عنصر مخفي خلفها */
    private fun getImeTop(screenH: Int): Int {
        val allWindows = windows ?: return screenH
        for (win in allWindows) {
            if (win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                val r = Rect()
                win.getBoundsInScreen(r)
                if (!r.isEmpty && r.top in 200 until screenH) {
                    return r.top
                }
            }
        }
        return screenH
    }

    private fun resetLoopGuards() {
        expectedWorkPackage = ""
        consecutiveNoChange = 0
        lastActionFingerprint = ""
    }

    private fun isSystemShellPackage(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        return p.isEmpty() ||
            p.contains("launcher") ||
            p.contains("trebuchet") ||
            p.contains("finder") ||
            p.contains("systemui") ||
            p == "com.vyron.vyron"
    }

    private fun speakBrief(text: String) {
        if (VyronEventBus.whisperModeEnabled && ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vyron_tts")
        }
    }

    fun executeCommand(rawCommand: String) {
        val original = expandRoutineIfMatched(rawCommand.trim())
        val norm = normalizeArabic(original)
        if (norm.isEmpty()) return

        if (norm == "توقف" || norm == "وقف" || norm == "الغاء المهمه") {
            cancelActiveTask("تم إيقاف المهمة فوراً")
            return
        }

        if (VyronEventBus.pendingSensitiveTarget != null) {
            when {
                norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" || norm == "نفذ" -> {
                    val tx = pendingRiskX
                    val ty = pendingRiskY
                    val label = VyronEventBus.pendingSensitiveTarget ?: "الإجراء"
                    val resumeGoal = pendingRiskGoal
                    val resumePlan = pendingRiskPlan
                    val resumeHistory = pendingRiskHistory.toMutableList()
                    clearPendingRisk()

                    val gen = taskGeneration.incrementAndGet()
                    resetLoopGuards()
                    VyronEventBus.setExecuting(true)
                    VyronCursorOverlay.moveAndTap(this, tx, ty) {
                        dispatchPhysicalTap(tx, ty)
                        report("تم التأكيد: $label", "تم")
                        if (resumeGoal != null) {
                            resumeHistory.add("confirmed:$label")
                            mainHandler.postDelayed({
                                runVisionStep(gen, resumeGoal, 1, resumeHistory, resumePlan)
                            }, 800L)
                        } else {
                            finishTask(gen)
                        }
                    }
                    return
                }
                norm == "الغاء" || norm == "لا" -> {
                    clearPendingRisk()
                    VyronCursorOverlay.scheduleHide(180L)
                    report("تم إلغاء الإجراء الحساس", "تم الإلغاء")
                    return
                }
            }
        }

        val gen = taskGeneration.incrementAndGet()
        clearPendingRisk()
        resetLoopGuards()
        VyronEventBus.setExecuting(true)

        if (VyronEventBus.aiMode != "ai_only" && tryPureSingleLocalCommand(gen, original, norm)) {
            return
        }

        if (VyronEventBus.aiMode != "local_only" && VyronEventBus.geminiApiKey.isNotBlank()) {
            VyronEventBus.emit("ai_start", "ينفّذ بدقة: «$original»")
            runVisionStep(gen, original, 0, mutableListOf(), "")
            return
        }

        report("أضف مفتاح الذكاء واختبره في الإعدادات لتنفيذ: «$original»", "أضف مفتاح الذكاء")
        finishTask(gen)
    }

    private fun expandRoutineIfMatched(input: String): String {
        val normInput = normalizeArabic(input)
        for (r in VyronEventBus.routines) {
            val normTrigger = normalizeArabic(r.trigger)
            if (normTrigger.isNotEmpty() && (normInput == normTrigger || normInput.contains(normTrigger))) {
                VyronEventBus.emit("routine", "تشغيل اختصار «${r.trigger}»")
                return r.instruction
            }
        }
        return input
    }

    private fun tryPureSingleLocalCommand(gen: Int, original: String, norm: String): Boolean {
        when (norm) {
            "رجوع", "ارجع", "العوده" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                report("رجوع", "رجوع")
                finishTask(gen)
                return true
            }
            "الرئيسيه", "الهوم", "الشاشه الرئيسيه" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                report("الشاشة الرئيسية", "الرئيسية")
                finishTask(gen)
                return true
            }
            "الاشعارات", "افتح الاشعارات" -> {
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                report("الإشعارات", "الإشعارات")
                finishTask(gen)
                return true
            }
            "التطبيقات الاخيره", "الاخيره" -> {
                performGlobalAction(GLOBAL_ACTION_RECENTS)
                report("الأخيرة", "الأخيرة")
                finishTask(gen)
                return true
            }
        }

        val nextVideo = listOf(
            "انكش", "انكش الفيديو", "انكش الفيديو اللي بعده", "الفيديو اللي بعده",
            "اللي بعده", "التالي", "قلب", "انزل", "اسحب لتحت"
        )
        if (nextVideo.any { norm == it }) {
            performVisualSwipe("up") {
                report("التالي", "")
                finishTask(gen)
            }
            return true
        }

        val prevVideo = listOf("الفيديو اللي قبله", "اللي قبله", "السابق", "اطلع", "اسحب لفوق")
        if (prevVideo.any { norm == it }) {
            performVisualSwipe("down") {
                report("السابق", "")
                finishTask(gen)
            }
            return true
        }

        val likeOnly = listOf("سوي اعجاب", "اعجاب", "حط اعجاب", "لايك", "حط لايك", "سوي لايك")
        if (likeOnly.any { norm == it }) {
            val pkg = currentForegroundPackage()
            if (pkg.contains("musically") || pkg.contains("trill") || pkg.contains("tiktok")) {
                val (w, h) = getRealScreenSize()
                VyronCursorOverlay.moveAndTap(this, w * 0.5f, h * 0.48f) {
                    dispatchDoubleTap(w * 0.5f, h * 0.48f) {
                        report("تم الإعجاب", "إعجاب")
                        finishTask(gen)
                    }
                }
                return true
            }
            return false
        }

        val words = norm.split(Regex("\\s+"))
        if (words.size in 2..3) {
            val openPrefixes = listOf("افتح لي ", "افتح ", "شغل ", "روح ")
            for (prefix in openPrefixes) {
                if (norm.startsWith(prefix)) {
                    val candidate = stripOriginalPrefix(original, prefix)
                    val app = resolveInstalledAppInfo(candidate)
                    if (app != null && isExactAppMatch(candidate, app)) {
                        openAppHumanWay(gen, candidate, fastFinish = true) { finishTask(gen, fast = true) }
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun isExactAppMatch(candidate: String, app: InstalledAppInfo): Boolean {
        val c = normalizeArabic(candidate)
        val lbl = normalizeArabic(app.displayLabel)
        if (c == lbl) return true
        return appAliases[c] != null
    }

    private fun captureAnnotatedScreenshot(
        gen: Int,
        somNodes: Map<Int, CompressedNode>,
        screenW: Int,
        screenH: Int,
        retryCount: Int = 0,
        onCaptured: (base64Jpeg: String?) -> Unit
    ) {
        if (gen != taskGeneration.get()) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onCaptured(null)
            return
        }

        val elapsedSinceLast = System.currentTimeMillis() - lastScreenshotAtMs
        val waitNeeded = (1060L - elapsedSinceLast).coerceAtLeast(0L)
        if (waitNeeded > 0L) {
            mainHandler.postDelayed({
                captureAnnotatedScreenshot(gen, somNodes, screenW, screenH, retryCount, onCaptured)
            }, waitNeeded)
            return
        }

        VyronCursorOverlay.setHiddenForCapture(true)
        VyronEventBus.setOverlayHiddenForCapture(true)

        mainHandler.postDelayed({
            if (gen != taskGeneration.get()) {
                VyronCursorOverlay.setHiddenForCapture(false)
                VyronEventBus.setOverlayHiddenForCapture(false)
                return@postDelayed
            }
            lastScreenshotAtMs = System.currentTimeMillis()
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            VyronCursorOverlay.setHiddenForCapture(false)
                            VyronEventBus.setOverlayHiddenForCapture(false)
                            aiExecutor.execute {
                                val b64 = encodeWithSetOfMarks(screenshot, somNodes, screenW, screenH)
                                mainHandler.post {
                                    if (gen == taskGeneration.get()) onCaptured(b64)
                                }
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            VyronCursorOverlay.setHiddenForCapture(false)
                            VyronEventBus.setOverlayHiddenForCapture(false)
                            if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retryCount < 2) {
                                lastScreenshotAtMs = System.currentTimeMillis()
                                mainHandler.postDelayed({
                                    captureAnnotatedScreenshot(gen, somNodes, screenW, screenH, retryCount + 1, onCaptured)
                                }, 650L)
                            } else {
                                onCaptured(null)
                            }
                        }
                    }
                )
            } catch (_: Exception) {
                VyronCursorOverlay.setHiddenForCapture(false)
                VyronEventBus.setOverlayHiddenForCapture(false)
                onCaptured(null)
            }
        }, 45L)
    }

    private fun encodeWithSetOfMarks(
        screenshot: ScreenshotResult,
        somNodes: Map<Int, CompressedNode>,
        screenW: Int,
        screenH: Int
    ): String? {
        val hwBuffer = screenshot.hardwareBuffer
        return try {
            val hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace) ?: return null
            val softBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, true)
            hwBmp.recycle()
            if (softBmp == null) return null

            val maxSide = 720
            val w = softBmp.width
            val h = softBmp.height
            val scale = if (maxOf(w, h) > maxSide) maxSide.toFloat() / maxOf(w, h).toFloat() else 1f

            val finalBmp = if (scale < 0.99f) {
                val scaled = Bitmap.createScaledBitmap(
                    softBmp,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true
                )
                softBmp.recycle()
                scaled
            } else {
                softBmp
            }

            VyronScreenCompressor.drawSetOfMarks(finalBmp, somNodes, screenW, screenH)

            val out = ByteArrayOutputStream(38 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 74, out)
            finalBmp.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        } finally {
            try {
                hwBuffer.close()
            } catch (_: Exception) {
            }
        }
    }

    /** حلقة الرؤية الدقيقة مع حارس خروج المستخدم وكاسر الحلقات */
    private fun runVisionStep(
        gen: Int,
        goal: String,
        stepIndex: Int,
        history: MutableList<String>,
        remainingPlan: String
    ) {
        if (gen != taskGeneration.get()) return
        if (stepIndex >= VyronEventBus.maxSteps) {
            report("انتهى الحد الأقصى للخطوات (${VyronEventBus.maxSteps})", "انتهى الحد")
            finishTask(gen)
            return
        }

        // حارس خروج المستخدم: إذا غادر المستخدم التطبيق يدوياً لشاشة أخرى، نوقف المهمة فوراً ولا نسحبه للخلف
        val curPkg = currentForegroundPackage()
        if (stepIndex > 0 &&
            expectedWorkPackage.isNotEmpty() &&
            !isSystemShellPackage(expectedWorkPackage) &&
            curPkg.isNotEmpty() &&
            curPkg != expectedWorkPackage
        ) {
            report("توقّفت لأنك انتقلت لشاشة أخرى", "توقّفت")
            finishTask(gen)
            return
        }

        val (sw, sh) = getRealScreenSize()
        val (statusBarH, _) = getSystemBarInsets()
        val imeTop = getImeTop(sh)
        val isLandscape = sw > sh
        val snapshot = VyronScreenCompressor.capture(
            root = findBestActiveRoot(),
            screenWidth = sw,
            screenHeight = sh,
            statusBarHeight = statusBarH,
            imeTop = imeTop
        )

        captureAnnotatedScreenshot(gen, snapshot.nodes, sw, sh) { annotatedB64 ->
            if (gen != taskGeneration.get()) return@captureAnnotatedScreenshot
            aiExecutor.execute {
                if (gen != taskGeneration.get()) return@execute
                val decision = VyronAiPlanner.planNextStepWithVision(
                    context = this,
                    goal = goal,
                    annotatedScreenshotBase64 = annotatedB64,
                    currentApp = snapshot.appShortName,
                    elementsLegend = snapshot.compactText,
                    recentHistory = history,
                    remainingPlan = remainingPlan,
                    isLandscape = isLandscape
                )

                mainHandler.post {
                    if (gen != taskGeneration.get()) return@post
                    executeVisionDecision(gen, goal, stepIndex, history, snapshot, decision)
                }
            }
        }
    }

    private fun executeVisionDecision(
        gen: Int,
        goal: String,
        stepIndex: Int,
        history: MutableList<String>,
        snapshot: ScreenSnapshot,
        decision: VyronAiDecision
    ) {
        if (decision.action == "error") {
            report(decision.summary, "حدث خطأ")
            finishTask(gen)
            return
        }

        val nextPlan = decision.remainingPlan
        if (decision.summary.isNotEmpty()) {
            VyronEventBus.emit(
                type = "ai_step",
                message = decision.summary,
                tokens = decision.tokensUsed,
                model = decision.modelUsed
            )
        }

        val (sw, sh) = getRealScreenSize()
        val (statusBarH, navBarH) = getSystemBarInsets()
        val actionFp = "${decision.action}:${decision.targetId}:${decision.x}:${decision.y}:${decision.text}"

        // كاسر الحلقات: منع تكرار نفس الخطوة الفاشلة مرتين
        if (actionFp == lastActionFingerprint && consecutiveNoChange >= 1 && decision.action != "swipe") {
            report("توقّفت لتجنّب تكرار النقرة بدون استجابة", "توقّفت")
            finishTask(gen)
            return
        }
        lastActionFingerprint = actionFp

        when (decision.action) {
            "done" -> {
                speakBrief(decision.summary.ifEmpty { "تم" })
                finishTask(gen)
            }

            "wait" -> {
                history.add("wait")
                mainHandler.postDelayed({
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }, 900L)
            }

            "back" -> {
                expectedWorkPackage = ""
                performGlobalAction(GLOBAL_ACTION_BACK)
                history.add("back")
                waitForScreenChange(gen, snapshot.signature, 850L) {
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "home" -> {
                expectedWorkPackage = ""
                performGlobalAction(GLOBAL_ACTION_HOME)
                history.add("home")
                waitForScreenChange(gen, snapshot.signature, 850L) {
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "open" -> {
                val appName = decision.text.trim()
                val targetInfo = resolveInstalledAppInfo(appName)
                expectedWorkPackage = ""
                consecutiveNoChange = 0
                history.add("open:$appName")
                openAppHumanWay(gen, appName, fastFinish = false) {
                    expectedWorkPackage = targetInfo?.packageName?.lowercase(Locale.ROOT)
                        ?: currentForegroundPackage()
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "swipe" -> {
                expectedWorkPackage = currentForegroundPackage()
                history.add("swipe:${decision.direction}")
                performVisualSwipe(decision.direction) {
                    waitForScreenChange(gen, snapshot.signature, 650L) { changed ->
                        consecutiveNoChange = if (changed) 0 else consecutiveNoChange + 1
                        if (consecutiveNoChange >= 2) {
                            report("توقّفت لعدم تغيّر الشاشة", "توقّفت")
                            finishTask(gen)
                        } else {
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }
                    }
                }
            }

            "dtap" -> {
                expectedWorkPackage = currentForegroundPackage()
                val px = sw * ((if (decision.x >= 0) decision.x else 500) / 1000f)
                val py = (sh * ((if (decision.y >= 0) decision.y else 500) / 1000f))
                    .coerceIn(statusBarH + 24f, sh - navBarH - 24f)
                history.add("dtap")
                VyronCursorOverlay.moveAndTap(this, px, py) {
                    dispatchDoubleTap(px, py) {
                        mainHandler.postDelayed({
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }, 500L)
                    }
                }
            }

            "tap" -> {
                val matchedNode = snapshot.nodes[decision.targetId]
                val px: Float
                val py: Float
                val labelForRisk: String

                if (matchedNode != null) {
                    px = matchedNode.rect.exactCenterX()
                    py = matchedNode.rect.exactCenterY()
                    labelForRisk = matchedNode.label
                } else if (decision.x >= 0 && decision.y >= 0) {
                    val rawX = sw * (decision.x / 1000f)
                    val rawY = sh * (decision.y / 1000f)
                    // رفض أي إحداثية خام تقع داخل شريط الحالة أو شريط التنقل
                    if (rawY <= statusBarH + 10f || rawY >= sh - navBarH - 10f) {
                        consecutiveNoChange++
                        history.add("NO_CHANGE:rejected_system_bar_tap")
                        if (consecutiveNoChange >= 2) {
                            report("توقّفت لتجنّب نقر غير دقيق", "توقّفت")
                            finishTask(gen)
                        } else {
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }
                        return
                    }
                    px = rawX
                    py = rawY
                    labelForRisk = labelAtPoint(px.toInt(), py.toInt())
                } else {
                    consecutiveNoChange++
                    history.add("NO_CHANGE:invalid_id_${decision.targetId}")
                    if (consecutiveNoChange >= 2) {
                        report("توقّفت لعدم العثور على الزر المطلوب", "توقّفت")
                        finishTask(gen)
                    } else {
                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                    return
                }

                if (VyronEventBus.riskGateEnabled && (decision.isRisk || isSensitiveLabel(labelForRisk))) {
                    val riskName = labelForRisk.ifBlank { decision.summary.ifBlank { "إجراء حساس" } }
                    VyronEventBus.pendingSensitiveTarget = riskName
                    pendingRiskX = px
                    pendingRiskY = py
                    pendingRiskGoal = goal
                    pendingRiskPlan = nextPlan
                    pendingRiskHistory = history.toMutableList()
                    VyronCursorOverlay.moveAndTap(this, px, py, isRiskWarning = true) {
                        report("درع الأمان: هل تؤكد «$riskName»؟ قل (تأكيد) أو (إلغاء)", "تأكيد $riskName؟")
                        VyronEventBus.setExecuting(false)
                    }
                    return
                }

                expectedWorkPackage = currentForegroundPackage()
                VyronCursorOverlay.moveAndTap(this, px, py) {
                    dispatchPhysicalTap(px, py)
                    waitForScreenChange(gen, snapshot.signature, 900L) { changed ->
                        if (!changed && matchedNode != null) {
                            val clickedBackup = tryAccessibilityClickAt(matchedNode.rect)
                            if (clickedBackup) {
                                waitForScreenChange(gen, snapshot.signature, 600L) { changed2 ->
                                    if (changed2) {
                                        consecutiveNoChange = 0
                                        expectedWorkPackage = currentForegroundPackage()
                                        history.add("tap#${decision.targetId}:${matchedNode.label.take(16)}")
                                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                                    } else {
                                        consecutiveNoChange++
                                        history.add("NO_CHANGE:tap#${decision.targetId}")
                                        if (consecutiveNoChange >= 2) {
                                            report("توقّفت لعدم استجابة العنصر", "توقّفت")
                                            finishTask(gen)
                                        } else {
                                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                                        }
                                    }
                                }
                                return@waitForScreenChange
                            }
                        }

                        if (changed) {
                            consecutiveNoChange = 0
                            expectedWorkPackage = currentForegroundPackage()
                            history.add("tap#${decision.targetId}:${decision.summary}")
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        } else {
                            consecutiveNoChange++
                            history.add("NO_CHANGE:tap#${decision.targetId}")
                            if (consecutiveNoChange >= 2) {
                                report("توقّفت لعدم استجابة الشاشة", "توقّفت")
                                finishTask(gen)
                            } else {
                                runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                            }
                        }
                    }
                }
            }

            "type" -> {
                val matchedNode = snapshot.nodes[decision.targetId]
                val targetPoint: Pair<Float, Float>? = when {
                    matchedNode != null -> matchedNode.rect.exactCenterX() to matchedNode.rect.exactCenterY()
                    decision.x >= 0 && decision.y >= 0 -> (sw * (decision.x / 1000f)) to (sh * (decision.y / 1000f))
                    else -> findEditableNode(findBestActiveRoot())?.let {
                        val r = Rect()
                        it.getBoundsInScreen(r)
                        r.exactCenterX() to r.exactCenterY()
                    }
                }

                if (targetPoint == null) {
                    consecutiveNoChange++
                    history.add("NO_CHANGE:no_input_box")
                    if (consecutiveNoChange >= 2) {
                        report("لم أجد خانة كتابة على الشاشة", "توقّفت")
                        finishTask(gen)
                    } else {
                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                    return
                }

                expectedWorkPackage = currentForegroundPackage()
                consecutiveNoChange = 0
                history.add("type:${decision.text.take(22)}")
                typeVisuallyAtPoint(gen, targetPoint.first, targetPoint.second, decision.text, decision.submit) {
                    waitForScreenChange(gen, snapshot.signature, if (decision.submit) 1100L else 600L) {
                        expectedWorkPackage = currentForegroundPackage()
                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            else -> finishTask(gen)
        }
    }

    private fun openAppHumanWay(
        gen: Int,
        rawAppName: String,
        fastFinish: Boolean,
        onDone: () -> Unit
    ) {
        if (gen != taskGeneration.get()) return
        val appInfo = resolveInstalledAppInfo(rawAppName)
        val searchQueries = buildAppQueries(rawAppName).toMutableList().apply {
            if (appInfo != null) add(0, appInfo.displayLabel)
        }.distinct()

        val activePkg = currentForegroundPackage()
        if (appInfo != null && activePkg == appInfo.packageName.lowercase(Locale.ROOT)) {
            onDone()
            return
        }

        if (!VyronEventBus.humanAppLaunch) {
            launchByPackageFallback(appInfo, rawAppName)
            waitForAppReady(gen, appInfo?.packageName, null, rawAppName, fastFinish, onDone)
            return
        }

        val currentRoot = findBestActiveRoot()
        if (currentRoot != null && tapClickableAppIconAsync(currentRoot, searchQueries, 0) {
                report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                waitForAppReady(gen, appInfo?.packageName, appInfo, rawAppName, fastFinish, onDone)
            }
        ) {
            return
        }

        val beforeHome = currentSignature()
        performGlobalAction(GLOBAL_ACTION_HOME)

        waitForScreenChange(gen, beforeHome, 700L) {
            if (gen != taskGeneration.get()) return@waitForScreenChange
            val homeRoot = findBestActiveRoot()
            if (homeRoot != null && tapClickableAppIconAsync(homeRoot, searchQueries, 0) {
                    report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                    waitForAppReady(gen, appInfo?.packageName, appInfo, rawAppName, fastFinish, onDone)
                }
            ) {
                return@waitForScreenChange
            }

            val beforeDrawer = currentSignature()
            performVisualSwipe("up") {
                waitForScreenChange(gen, beforeDrawer, 700L) {
                    if (gen != taskGeneration.get()) return@waitForScreenChange
                    val drawerRoot = findBestActiveRoot()
                    if (drawerRoot != null && tapClickableAppIconAsync(drawerRoot, searchQueries, 0) {
                            report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                            waitForAppReady(gen, appInfo?.packageName, appInfo, rawAppName, fastFinish, onDone)
                        }
                    ) {
                        return@waitForScreenChange
                    }

                    val searchNode = drawerRoot?.let { findLauncherSearchNode(it) }
                    val typeLabel = appInfo?.displayLabel ?: rawAppName
                    if (searchNode != null) {
                        val r = Rect()
                        searchNode.getBoundsInScreen(r)
                        typeVisuallyAtPoint(gen, r.exactCenterX(), r.exactCenterY(), typeLabel, submit = false) {
                            mainHandler.postDelayed({
                                if (gen != taskGeneration.get()) return@postDelayed
                                val resultsRoot = findBestActiveRoot()
                                val found = resultsRoot != null &&
                                    tapClickableAppIconAsync(resultsRoot, searchQueries, r.bottom + 8) {
                                        report("فتحت $typeLabel", "فتحت $rawAppName")
                                        waitForAppReady(gen, appInfo?.packageName, appInfo, rawAppName, fastFinish, onDone)
                                    }
                                if (!found) {
                                    launchByPackageFallback(appInfo, rawAppName)
                                    waitForAppReady(gen, appInfo?.packageName, null, rawAppName, fastFinish, onDone)
                                }
                            }, 480L)
                        }
                    } else {
                        launchByPackageFallback(appInfo, rawAppName)
                        waitForAppReady(gen, appInfo?.packageName, null, rawAppName, fastFinish, onDone)
                    }
                }
            }
        }
    }

    private fun tapClickableAppIconAsync(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        minTopY: Int,
        onTapped: () -> Unit
    ): Boolean {
        val targetRect = findBestClickableAppIconRect(root, queries, minTopY) ?: return false
        VyronCursorOverlay.moveAndTap(this, targetRect.exactCenterX(), targetRect.exactCenterY()) {
            dispatchPhysicalTap(targetRect.exactCenterX(), targetRect.exactCenterY())
            onTapped()
        }
        return true
    }

    /** اختيار أيقونة التطبيق القابلة للنقر في البطاقة العلوية فقط (تجاهل عناوين الاختصارات غير القابلة للنقر) */
    private fun findBestClickableAppIconRect(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        minTopY: Int
    ): Rect? {
        val (sw, sh) = getRealScreenSize()
        val normQueries = queries.map { normalizeArabic(it) }.filter { it.isNotEmpty() }

        data class IconCandidate(
            val rect: Rect,
            val isExact: Boolean,
            val isIconSized: Boolean
        )

        val candidates = mutableListOf<IconCandidate>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && !node.isEditable) {
                val t = normalizeArabic(node.text?.toString() ?: "")
                val d = normalizeArabic(node.contentDescription?.toString() ?: "")
                val isExact = normQueries.any { q -> t == q || d == q }
                val isPartial = !isExact && normQueries.any { q ->
                    (t.isNotEmpty() && (t.contains(q) || q.contains(t))) ||
                        (d.isNotEmpty() && d.contains(q))
                }

                if (isExact || isPartial) {
                    val clickHost = findClickableHost(node, sw, sh)
                    if (clickHost != null) {
                        val r = Rect()
                        clickHost.getBoundsInScreen(r)
                        if (!r.isEmpty && r.top >= minTopY && r.bottom <= sh) {
                            val iconSized = r.width() <= sw * 0.45f && r.height() >= 70
                            candidates.add(IconCandidate(r, isExact, iconSized))
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        if (candidates.isEmpty()) return null

        return candidates.sortedWith(
            compareByDescending<IconCandidate> { it.isIconSized }
                .thenBy { it.rect.top / 90 }
                .thenByDescending { it.isExact }
                .thenBy { it.rect.top }
        ).first().rect
    }

    private fun findClickableHost(node: AccessibilityNodeInfo, sw: Int, sh: Int): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth <= 3) {
            if (cur.isClickable) {
                val r = Rect()
                cur.getBoundsInScreen(r)
                val tooBig = r.width() > sw * 0.85f && r.height() > sh * 0.25f
                if (!tooBig && !r.isEmpty) return cur
            }
            cur = cur.parent
            depth++
        }
        return null
    }

    private fun waitForAppReady(
        gen: Int,
        expectedPkg: String?,
        fallbackApp: InstalledAppInfo?,
        rawAppName: String,
        fastFinish: Boolean,
        onDone: () -> Unit
    ) {
        val target = expectedPkg?.lowercase(Locale.ROOT) ?: ""
        val startMs = System.currentTimeMillis()
        var fallbackUsed = false

        fun check() {
            if (gen != taskGeneration.get()) return
            val elapsed = System.currentTimeMillis() - startMs
            val curPkg = currentForegroundPackage()
            val appInFront = target.isNotEmpty() && curPkg == target

            if (appInFront) {
                // إذا كان الأمر فتح تطبيق فقط، نعود للاستماع فوراً حتى يكمل المستخدم كلامه بلا انتظار
                val settleMs = if (fastFinish) 220L else 580L
                mainHandler.postDelayed({
                    if (gen == taskGeneration.get()) onDone()
                }, settleMs)
            } else if (!fallbackUsed && fallbackApp != null && elapsed >= 1050L) {
                fallbackUsed = true
                launchByPackageFallback(fallbackApp, rawAppName)
                mainHandler.postDelayed({ check() }, 300L)
            } else if (elapsed >= 3000L) {
                onDone()
            } else {
                mainHandler.postDelayed({ check() }, 180L)
            }
        }
        mainHandler.postDelayed({ check() }, 300L)
    }

    private fun waitForScreenChange(
        gen: Int,
        previousSignature: String,
        maxWaitMs: Long,
        onSettled: (changed: Boolean) -> Unit
    ) {
        val startMs = System.currentTimeMillis()
        fun poll() {
            if (gen != taskGeneration.get()) return
            val elapsed = System.currentTimeMillis() - startMs
            val nowSig = currentSignature()
            if (nowSig != previousSignature && nowSig != "empty") {
                mainHandler.postDelayed({
                    if (gen == taskGeneration.get()) onSettled(true)
                }, 220L)
            } else if (elapsed >= maxWaitMs) {
                onSettled(false)
            } else {
                mainHandler.postDelayed({ poll() }, 180L)
            }
        }
        mainHandler.postDelayed({ poll() }, 220L)
    }

    private fun currentSignature(): String {
        val (sw, sh) = getRealScreenSize()
        val (statusBarH, _) = getSystemBarInsets()
        return VyronScreenCompressor.capture(
            root = findBestActiveRoot(),
            screenWidth = sw,
            screenHeight = sh,
            statusBarHeight = statusBarH,
            imeTop = getImeTop(sh)
        ).signature
    }

    private fun typeVisuallyAtPoint(
        gen: Int,
        px: Float,
        py: Float,
        text: String,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        if (gen != taskGeneration.get()) return
        VyronCursorOverlay.moveAndTap(this, px, py) {
            dispatchPhysicalTap(px, py)
            fun waitForInput(attempt: Int) {
                if (gen != taskGeneration.get()) return
                val field = findEditableNode(findBestActiveRoot())
                if (field != null || attempt >= 5) {
                    typeSmoothChunks(gen, text, 1, submit, onDone)
                } else {
                    mainHandler.postDelayed({ waitForInput(attempt + 1) }, 130L)
                }
            }
            mainHandler.postDelayed({ waitForInput(0) }, 200L)
        }
    }

    private fun typeSmoothChunks(
        gen: Int,
        fullText: String,
        charIndex: Int,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        if (gen != taskGeneration.get()) return
        val field = findEditableNode(findBestActiveRoot())
        if (field == null) {
            onDone()
            return
        }

        val chunk = when (VyronEventBus.typingSpeed) {
            "ultra" -> 4
            "normal" -> 1
            else -> 2
        }
        val endIdx = charIndex.coerceAtMost(fullText.length)
        val slice = fullText.substring(0, endIdx)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, slice)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (endIdx < fullText.length) {
            val delay = when (VyronEventBus.typingSpeed) {
                "ultra" -> 14L
                "normal" -> 40L
                else -> 20L
            }
            mainHandler.postDelayed({
                typeSmoothChunks(gen, fullText, endIdx + chunk, submit, onDone)
            }, delay)
        } else {
            if (submit) {
                val inputRect = Rect()
                field.getBoundsInScreen(inputRect)
                val beforeSubmitSig = currentSignature()

                mainHandler.postDelayed({
                    if (gen != taskGeneration.get()) return@postDelayed

                    // أولاً: إذا كان هناك زر «بحث» صريح في نفس صف خانة البحث (مثل تيك توك) اضغطه مباشرة بدقة
                    val inlineSearchBtn = findInlineSearchButtonRect(inputRect)
                    if (inlineSearchBtn != null) {
                        VyronCursorOverlay.moveAndTap(
                            this,
                            inlineSearchBtn.exactCenterX(),
                            inlineSearchBtn.exactCenterY()
                        ) {
                            dispatchPhysicalTap(inlineSearchBtn.exactCenterX(), inlineSearchBtn.exactCenterY())
                            onDone()
                        }
                        return@postDelayed
                    }

                    // ثانياً: تجربة ACTION_IME_ENTER
                    var imeAccepted = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        imeAccepted = field.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                        )
                    }

                    // ثالثاً: التحقق الفعلي — إن لم يتنفذ البحث بسبب كيبورد مخصص، اضغط أول اقتراح مطابق
                    mainHandler.postDelayed({
                        if (gen != taskGeneration.get()) return@postDelayed
                        val stillEditing = findEditableNode(findBestActiveRoot())
                        val stillSameText = stillEditing != null &&
                            normalizeArabic(stillEditing.text?.toString() ?: "") == normalizeArabic(fullText)
                        val unchanged = !imeAccepted || (stillSameText && currentSignature() == beforeSubmitSig)

                        if (unchanged) {
                            val suggestionRect = findMatchingSearchSuggestionRect(fullText, inputRect.bottom)
                            if (suggestionRect != null) {
                                VyronCursorOverlay.moveAndTap(
                                    this,
                                    suggestionRect.exactCenterX(),
                                    suggestionRect.exactCenterY()
                                ) {
                                    dispatchPhysicalTap(
                                        suggestionRect.exactCenterX(),
                                        suggestionRect.exactCenterY()
                                    )
                                    onDone()
                                }
                                return@postDelayed
                            }
                        }
                        onDone()
                    }, 340L)
                }, 160L)
            } else {
                onDone()
            }
        }
    }

    /** إيجاد زر «بحث» / «Search» الصريح بجانب خانة البحث على نفس السطر (مثل زر تيك توك الأحمر) */
    private fun findInlineSearchButtonRect(inputRect: Rect): Rect? {
        val root = findBestActiveRoot() ?: return null
        val (sw, sh) = getRealScreenSize()
        val searchBtnLabels = setOf("بحث", "ابحث", "search", "go")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && !node.isEditable) {
                val t = normalizeArabic(node.text?.toString() ?: "")
                val d = normalizeArabic(node.contentDescription?.toString() ?: "")
                if (t in searchBtnLabels || d in searchBtnLabels) {
                    val host = findClickableHost(node, sw, sh)
                    if (host != null) {
                        val r = Rect()
                        host.getBoundsInScreen(r)
                        val sameRow = abs(r.centerY() - inputRect.centerY()) < 90
                        val notOverlappingInput = !Rect.intersects(r, inputRect) || r.width() < inputRect.width() / 2
                        if (!r.isEmpty && sameRow && notOverlappingInput && r.width() < sw * 0.35f) {
                            return r
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun findMatchingSearchSuggestionRect(typedText: String, belowY: Int): Rect? {
        val root = findBestActiveRoot() ?: return null
        val (sw, sh) = getRealScreenSize()
        val imeTop = getImeTop(sh)
        val targetNorm = normalizeArabic(typedText)
        if (targetNorm.isEmpty()) return null

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var bestRect: Rect? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && !node.isEditable) {
                val t = normalizeArabic(node.text?.toString() ?: "")
                if (t == targetNorm || (t.startsWith(targetNorm) && t.length <= targetNorm.length + 6)) {
                    val host = findClickableHost(node, sw, sh)
                    if (host != null) {
                        val r = Rect()
                        host.getBoundsInScreen(r)
                        if (!r.isEmpty && r.top >= belowY - 6 && r.bottom < imeTop) {
                            if (bestRect == null || r.top < bestRect.top) bestRect = r
                        }
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return bestRect
    }

    private fun tryAccessibilityClickAt(targetRect: Rect): Boolean {
        val root = findBestActiveRoot() ?: return false
        val cx = targetRect.centerX()
        val cy = targetRect.centerY()
        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = Int.MAX_VALUE

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && node.isClickable) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.contains(cx, cy)) {
                    val area = r.width() * r.height()
                    if (area < bestArea) {
                        bestArea = area
                        bestNode = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return bestNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun performVisualSwipe(direction: String, onDone: () -> Unit) {
        val (sw, sh) = getRealScreenSize()
        val w = sw.toFloat()
        val h = sh.toFloat()
        val (sx, sy, ex, ey) = when (direction) {
            "up" -> floatArrayOf(w * 0.5f, h * 0.74f, w * 0.5f, h * 0.22f)
            "down" -> floatArrayOf(w * 0.5f, h * 0.26f, w * 0.5f, h * 0.76f)
            "right" -> floatArrayOf(w * 0.18f, h * 0.5f, w * 0.82f, h * 0.5f)
            else -> floatArrayOf(w * 0.82f, h * 0.5f, w * 0.18f, h * 0.5f)
        }
        VyronCursorOverlay.animateSwipe(this, sx, sy, ex, ey)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 250L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        mainHandler.postDelayed(onDone, 290L)
    }

    private fun dispatchPhysicalTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchDoubleTap(x: Float, y: Float, onDone: () -> Unit) {
        dispatchPhysicalTap(x, y)
        mainHandler.postDelayed({
            dispatchPhysicalTap(x, y)
            onDone()
        }, 95L)
    }

    private fun finishTask(gen: Int, fast: Boolean = false) {
        if (gen != taskGeneration.get()) return
        resetLoopGuards()
        VyronCursorOverlay.scheduleHide(if (fast) 350L else 550L)
        mainHandler.postDelayed({
            if (gen == taskGeneration.get()) {
                VyronEventBus.setExecuting(false)
            }
        }, if (fast) 100L else 220L)
    }

    private fun clearPendingRisk() {
        VyronEventBus.pendingSensitiveTarget = null
        pendingRiskGoal = null
        pendingRiskPlan = ""
        pendingRiskHistory.clear()
    }

    private fun labelAtPoint(x: Int, y: Int): String {
        val root = findBestActiveRoot() ?: return ""
        var best = ""
        var bestArea = Int.MAX_VALUE
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isVisibleToUser) {
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.contains(x, y)) {
                    val txt = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
                    val area = r.width() * r.height()
                    if (txt.isNotEmpty() && area < bestArea) {
                        bestArea = area
                        best = txt
                    }
                }
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.add(it) }
            }
        }
        return best
    }

    private fun isSensitiveLabel(label: String): Boolean {
        if (label.isBlank()) return false
        val norm = normalizeArabic(label)
        return sensitiveKeywords.any { norm.contains(normalizeArabic(it)) }
    }

    private fun findBestActiveRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString() ?: ""
        if (active != null && activePkg != "com.vyron.vyron" && activePkg != "com.android.systemui") {
            return active
        }
        val allWindows = windows ?: return active
        for (win in allWindows.sortedByDescending { it.layer }) {
            if (win.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                val root = win.root ?: continue
                if ((root.packageName?.toString() ?: "") != "com.vyron.vyron") return root
            }
        }
        return active
    }

    private fun findLauncherSearchNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val (_, sh) = getRealScreenSize()
        val searchHints = listOf("بحث", "البحث", "search", "finder", "app_search", "search_src_text", "search_bar")
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallbackEditable: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (!r.isEmpty && r.top < sh * 0.45f) {
                    val t = normalizeArabic(node.text?.toString() ?: "")
                    val d = normalizeArabic(node.contentDescription?.toString() ?: "")
                    val id = (node.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                    if (searchHints.any { h -> t.contains(h) || d.contains(h) || id.contains(h) }) {
                        return node
                    }
                    if (node.isEditable && fallbackEditable == null) fallbackEditable = node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return fallbackEditable
    }

    private fun launchByPackageFallback(appInfo: InstalledAppInfo?, rawAppName: String): Boolean {
        if (appInfo != null) {
            val launch = packageManager.getLaunchIntentForPackage(appInfo.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                report("فتحت ${appInfo.displayLabel}", "فتحت $rawAppName")
                return true
            }
        }
        report("لم أجد تطبيقاً باسم «$rawAppName»", "لم أجده")
        return false
    }

    private fun buildAppQueries(raw: String): List<String> {
        val norm = normalizeArabic(raw)
        val list = mutableListOf(norm, raw.lowercase(Locale.ROOT))
        appAliases[norm]?.let { list.addAll(it) }
        return list.distinct()
    }

    private fun resolveInstalledAppInfo(rawQuery: String): InstalledAppInfo? {
        val query = normalizeArabic(rawQuery)
        if (query.isEmpty()) return null
        val aliasTerms = buildAppQueries(rawQuery)

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (info in apps) {
            val rawLabel = info.loadLabel(pm).toString().trim()
            val label = normalizeArabic(rawLabel)
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            if (label == query || aliasTerms.any { term ->
                    val nt = normalizeArabic(term)
                    label == nt || label.contains(nt) || pkg.contains(nt)
                }
            ) {
                return InstalledAppInfo(info.activityInfo.packageName, rawLabel)
            }
        }
        return null
    }

    private fun findEditableNode(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable && focused.isVisibleToUser) return focused

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun stripOriginalPrefix(original: String, normalizedPrefix: String): String {
        val dropCount = normalizedPrefix.trim().split(" ").size
        val parts = original.trim().split(Regex("\\s+"))
        return if (parts.size > dropCount) parts.drop(dropCount).joinToString(" ").trim() else ""
    }

    private fun normalizeArabic(input: String): String {
        return input
            .lowercase(Locale.ROOT)
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")
            .replace("ڤ", "ف")
            .replace(Regex("[\\u064B-\\u065F]"), "")
            .trim()
    }

    private fun report(logMessage: String, spokenBrief: String) {
        VyronEventBus.emit("action", logMessage)
        speakBrief(spokenBrief)
    }
}
