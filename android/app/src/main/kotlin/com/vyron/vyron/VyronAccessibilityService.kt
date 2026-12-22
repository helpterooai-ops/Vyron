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
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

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
        VyronEventBus.emit("status", "محرك الرؤية البصرية متصل وجاهز")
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

    fun currentForegroundPackage(): String {
        return findBestActiveRoot()?.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
    }

    /** أبعاد الشاشة الفعلية بدقة تامة في الوضع العمودي والعرضي معاً */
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

    private fun speakBrief(text: String) {
        if (VyronEventBus.whisperModeEnabled && ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vyron_tts")
        }
    }

    fun executeCommand(rawCommand: String) {
        val original = expandRoutineIfMatched(rawCommand.trim())
        val norm = normalizeArabic(original)
        if (norm.isEmpty()) return

        // 1. الإيقاف الفوري
        if (norm == "توقف" || norm == "وقف" || norm == "الغاء المهمه") {
            taskGeneration.incrementAndGet()
            clearPendingRisk()
            VyronCursorOverlay.scheduleHide(180L)
            VyronEventBus.setExecuting(false)
            report("تم إيقاف المهمة فوراً", "تم الإيقاف")
            return
        }

        // 2. تأكيد أو إلغاء درع الأمان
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
                    VyronEventBus.setExecuting(true)
                    VyronCursorOverlay.moveAndTap(this, tx, ty) {
                        dispatchPhysicalTap(tx, ty)
                        report("تم التأكيد: $label", "تم")
                        if (resumeGoal != null) {
                            resumeHistory.add("confirmed:$label")
                            mainHandler.postDelayed({
                                runVisionStep(gen, resumeGoal, 1, resumeHistory, resumePlan)
                            }, 850L)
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
        VyronEventBus.setExecuting(true)

        // 3. الأوامر الفردية الصرفة فقط (0 توكن) — أي مهمة مركّبة تذهب مباشرة لمحرك الرؤية
        if (VyronEventBus.aiMode != "ai_only" && tryPureSingleLocalCommand(gen, original, norm)) {
            return
        }

        // 4. حلقة الرؤية الحقيقية متعددة الخطوات (Skydive Vision Loop)
        if (VyronEventBus.aiMode != "local_only" && VyronEventBus.geminiApiKey.isNotBlank()) {
            VyronEventBus.emit("ai_start", "يرى الشاشة وينفّذ: «$original»")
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

    /** ينفّذ فقط الأوامر الفردية القصيرة جداً (1-3 كلمات) بدون أي مهام تابعة */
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
            // في غير تيك توك نتركها للرؤية البصرية لتضغط زر الإعجاب الصحيح
            return false
        }

        // فتح تطبيق منفرد فقط إذا لم توجد أي كلمة إضافية بعد اسم التطبيق
        val words = norm.split(Regex("\\s+"))
        if (words.size in 2..3) {
            val openPrefixes = listOf("افتح لي ", "افتح ", "شغل ", "روح ")
            for (prefix in openPrefixes) {
                if (norm.startsWith(prefix)) {
                    val candidate = stripOriginalPrefix(original, prefix)
                    val app = resolveInstalledAppInfo(candidate)
                    if (app != null && isExactAppMatch(candidate, app)) {
                        openAppHumanWay(gen, candidate) { finishTask(gen) }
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

    /** التقاط لقطة شاشة حقيقية صامتة (API 30+) مع إخفاء المؤشر والزر العائم مؤقتاً واحترام مهلة أندرويد 1 ثانية */
    private fun captureRealScreenshot(
        gen: Int,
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
                captureRealScreenshot(gen, retryCount, onCaptured)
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
                                val b64 = encodeScreenshotToJpegBase64(screenshot)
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
                                    captureRealScreenshot(gen, retryCount + 1, onCaptured)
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

    private fun encodeScreenshotToJpegBase64(screenshot: ScreenshotResult): String? {
        val hwBuffer = screenshot.hardwareBuffer
        return try {
            val hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace) ?: return null
            val softBmp = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
            hwBmp.recycle()
            if (softBmp == null) return null

            val maxSide = 640
            val w = softBmp.width
            val h = softBmp.height
            val scale = if (maxOf(w, h) > maxSide) {
                maxSide.toFloat() / maxOf(w, h).toFloat()
            } else {
                1f
            }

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

            val out = ByteArrayOutputStream(32 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 68, out)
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

    /** حلقة الرؤية الحقيقية: لقطة شاشة -> قرار بصري دقيق -> لمس/كتابة -> تحقق ومتابعة */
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

        val (sw, sh) = getRealScreenSize()
        val isLandscape = sw > sh
        val textSnap = VyronScreenCompressor.capture(findBestActiveRoot(), sw, sh)

        captureRealScreenshot(gen) { screenshotB64 ->
            if (gen != taskGeneration.get()) return@captureRealScreenshot
            aiExecutor.execute {
                if (gen != taskGeneration.get()) return@execute
                val decision = VyronAiPlanner.planNextStepWithVision(
                    context = this,
                    goal = goal,
                    screenshotBase64 = screenshotB64,
                    currentApp = textSnap.appShortName,
                    fallbackTextSnapshot = if (screenshotB64 == null) textSnap.compactText else "",
                    recentHistory = history,
                    remainingPlan = remainingPlan,
                    isLandscape = isLandscape
                )

                mainHandler.post {
                    if (gen != taskGeneration.get()) return@post
                    executeVisionDecision(gen, goal, stepIndex, history, textSnap.signature, decision)
                }
            }
        }
    }

    private fun executeVisionDecision(
        gen: Int,
        goal: String,
        stepIndex: Int,
        history: MutableList<String>,
        beforeSig: String,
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

        when (decision.action) {
            "done" -> {
                speakBrief(decision.summary.ifEmpty { "تم" })
                finishTask(gen)
            }

            "wait" -> {
                history.add("wait")
                mainHandler.postDelayed({
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }, 950L)
            }

            "back" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                history.add("back")
                waitForScreenChange(gen, beforeSig, 900L) {
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "home" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                history.add("home")
                waitForScreenChange(gen, beforeSig, 900L) {
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "open" -> {
                val appName = decision.text.trim()
                history.add("open:$appName")
                openAppHumanWay(gen, appName) {
                    // الاستمرار المؤكّد إلى الخطوة الثانية داخل التطبيق بعد اكتمال فتحه
                    runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "swipe" -> {
                history.add("swipe:${decision.direction}")
                if (decision.x2 >= 0 && decision.y2 >= 0) {
                    val sx = sw * (decision.x / 1000f)
                    val sy = sh * (decision.y / 1000f)
                    val ex = sw * (decision.x2 / 1000f)
                    val ey = sh * (decision.y2 / 1000f)
                    performCustomSwipe(sx, sy, ex, ey) {
                        waitForScreenChange(gen, beforeSig, 700L) {
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }
                    }
                } else {
                    performVisualSwipe(decision.direction) {
                        waitForScreenChange(gen, beforeSig, 700L) {
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }
                    }
                }
            }

            "dtap" -> {
                val px = sw * (decision.x / 1000f)
                val py = sh * (decision.y / 1000f)
                history.add("dtap(${decision.x},${decision.y})")
                VyronCursorOverlay.moveAndTap(this, px, py) {
                    dispatchDoubleTap(px, py) {
                        mainHandler.postDelayed({
                            runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }, 550L)
                    }
                }
            }

            "tap" -> {
                val px = sw * (decision.x / 1000f)
                val py = sh * (decision.y / 1000f)
                val localLabel = labelAtPoint(px.toInt(), py.toInt())

                if (VyronEventBus.riskGateEnabled && (decision.isRisk || isSensitiveLabel(localLabel))) {
                    val riskName = localLabel.ifBlank { decision.summary.ifBlank { "إجراء حساس" } }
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

                VyronCursorOverlay.moveAndTap(this, px, py) {
                    dispatchPhysicalTap(px, py)
                    waitForScreenChange(gen, beforeSig, 950L) { changed ->
                        history.add(
                            if (changed) "tap(${decision.x},${decision.y}:${decision.summary})"
                            else "NO_CHANGE:tap(${decision.x},${decision.y})"
                        )
                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            "type" -> {
                val px = sw * (decision.x / 1000f)
                val py = sh * (decision.y / 1000f)
                history.add("type:${decision.text.take(22)}")
                typeVisuallyAtPoint(gen, px, py, decision.text, decision.submit) {
                    waitForScreenChange(gen, beforeSig, if (decision.submit) 1200L else 700L) {
                        runVisionStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            else -> finishTask(gen)
        }
    }

    /**
     * فتح التطبيق بأسلوب بشري مضمون:
     * ينتظر تنفيذ اللمسة فعلياً قبل بدء مهلة الانتظار، ثم ينتظر حتى 3.2 ثانية لاكتمال تحميل التطبيق
     * قبل تسليم التحكم للخطوة الثانية.
     */
    private fun openAppHumanWay(gen: Int, rawAppName: String, onDone: () -> Unit) {
        if (gen != taskGeneration.get()) return
        val appInfo = resolveInstalledAppInfo(rawAppName)
        val searchQueries = buildAppQueries(rawAppName).toMutableList().apply {
            if (appInfo != null) add(0, appInfo.displayLabel)
        }.distinct()

        // إذا كان التطبيق مفتوحاً بالفعل في الواجهة ننتقل مباشرة للخطوة التالية
        val activePkg = currentForegroundPackage()
        if (appInfo != null && activePkg == appInfo.packageName.lowercase(Locale.ROOT)) {
            onDone()
            return
        }

        if (!VyronEventBus.humanAppLaunch) {
            launchByPackageFallback(appInfo, rawAppName)
            waitForAppReady(gen, appInfo?.packageName, onDone)
            return
        }

        // 1) هل الأيقونة ظاهرة الآن على الشاشة؟
        val currentRoot = findBestActiveRoot()
        if (currentRoot != null && tapAppIconAsync(currentRoot, searchQueries, 0) {
                report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                waitForAppReady(gen, appInfo?.packageName, onDone)
            }
        ) {
            return
        }

        // 2) الخروج للشاشة الرئيسية
        val beforeHome = currentSignature()
        performGlobalAction(GLOBAL_ACTION_HOME)

        waitForScreenChange(gen, beforeHome, 750L) {
            if (gen != taskGeneration.get()) return@waitForScreenChange
            val homeRoot = findBestActiveRoot()
            if (homeRoot != null && tapAppIconAsync(homeRoot, searchQueries, 0) {
                    report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                    waitForAppReady(gen, appInfo?.packageName, onDone)
                }
            ) {
                return@waitForScreenChange
            }

            // 3) فتح قائمة التطبيقات
            val beforeDrawer = currentSignature()
            performVisualSwipe("up") {
                waitForScreenChange(gen, beforeDrawer, 750L) {
                    if (gen != taskGeneration.get()) return@waitForScreenChange
                    val drawerRoot = findBestActiveRoot()
                    if (drawerRoot != null && tapAppIconAsync(drawerRoot, searchQueries, 0) {
                            report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                            waitForAppReady(gen, appInfo?.packageName, onDone)
                        }
                    ) {
                        return@waitForScreenChange
                    }

                    // 4) البحث في شريط درج التطبيقات
                    val searchNode = drawerRoot?.let { findLauncherSearchNode(it) }
                    val typeLabel = appInfo?.displayLabel ?: rawAppName
                    if (searchNode != null) {
                        val r = Rect()
                        searchNode.getBoundsInScreen(r)
                        typeVisuallyAtPoint(gen, r.exactCenterX(), r.exactCenterY(), typeLabel, submit = false) {
                            mainHandler.postDelayed({
                                if (gen != taskGeneration.get()) return@postDelayed
                                val resultsRoot = findBestActiveRoot()
                                val found = resultsRoot != null && tapAppIconAsync(resultsRoot, searchQueries, r.bottom) {
                                    report("فتحت $typeLabel", "فتحت $rawAppName")
                                    waitForAppReady(gen, appInfo?.packageName, onDone)
                                }
                                if (!found) {
                                    launchByPackageFallback(appInfo, rawAppName)
                                    waitForAppReady(gen, appInfo?.packageName, onDone)
                                }
                            }, 550L)
                        }
                    } else {
                        launchByPackageFallback(appInfo, rawAppName)
                        waitForAppReady(gen, appInfo?.packageName, onDone)
                    }
                }
            }
        }
    }

    private fun tapAppIconAsync(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        minTopY: Int,
        onTapped: () -> Unit
    ): Boolean {
        val node = findBestNodeByQueries(root, queries, excludeEditable = true, minTopY = minTopY)
            ?: return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return false

        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
            onTapped()
        }
        return true
    }

    /** انتظار اكتمال فتح التطبيق وتحميل واجهته الأولى قبل المتابعة للخطوة التالية */
    private fun waitForAppReady(gen: Int, expectedPkg: String?, onDone: () -> Unit) {
        val target = expectedPkg?.lowercase(Locale.ROOT) ?: ""
        val startMs = System.currentTimeMillis()
        fun check() {
            if (gen != taskGeneration.get()) return
            val elapsed = System.currentTimeMillis() - startMs
            val curPkg = currentForegroundPackage()
            val appInFront = target.isNotEmpty() && curPkg == target
            if (appInFront || elapsed >= 3200L) {
                // مهلة قصيرة لاستقرار أول إطار بعد ظهور حزمة التطبيق
                mainHandler.postDelayed({
                    if (gen == taskGeneration.get()) onDone()
                }, 700L)
            } else {
                mainHandler.postDelayed({ check() }, 200L)
            }
        }
        mainHandler.postDelayed({ check() }, 350L)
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
                }, 260L)
            } else if (elapsed >= maxWaitMs) {
                onSettled(false)
            } else {
                mainHandler.postDelayed({ poll() }, 200L)
            }
        }
        mainHandler.postDelayed({ poll() }, 260L)
    }

    private fun currentSignature(): String {
        val (sw, sh) = getRealScreenSize()
        return VyronScreenCompressor.capture(findBestActiveRoot(), sw, sh).signature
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
                    mainHandler.postDelayed({ waitForInput(attempt + 1) }, 140L)
                }
            }
            mainHandler.postDelayed({ waitForInput(0) }, 220L)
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
                "normal" -> 42L
                else -> 22L
            }
            mainHandler.postDelayed({
                typeSmoothChunks(gen, fullText, endIdx + chunk, submit, onDone)
            }, delay)
        } else {
            if (submit) {
                mainHandler.postDelayed({
                    if (gen != taskGeneration.get()) return@postDelayed
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                    }
                    onDone()
                }, 200L)
            } else {
                onDone()
            }
        }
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
        performCustomSwipe(sx, sy, ex, ey, onDone)
    }

    private fun performCustomSwipe(sx: Float, sy: Float, ex: Float, ey: Float, onDone: () -> Unit) {
        VyronCursorOverlay.animateSwipe(this, sx, sy, ex, ey)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        mainHandler.postDelayed(onDone, 310L)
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

    private fun finishTask(gen: Int) {
        if (gen != taskGeneration.get()) return
        VyronCursorOverlay.scheduleHide(600L)
        mainHandler.postDelayed({
            if (gen == taskGeneration.get()) {
                VyronEventBus.setExecuting(false)
            }
        }, 300L)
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

    private fun findBestNodeByQueries(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        excludeEditable: Boolean = false,
        minTopY: Int = 0
    ): AccessibilityNodeInfo? {
        val normQueries = queries.map { normalizeArabic(it) }.filter { it.isNotEmpty() }
        var partial: AccessibilityNodeInfo? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && (!excludeEditable || !node.isEditable)) {
                val t = normalizeArabic(node.text?.toString() ?: "")
                val d = normalizeArabic(node.contentDescription?.toString() ?: "")
                val r = Rect()
                node.getBoundsInScreen(r)
                if (!r.isEmpty && r.centerY() >= minTopY) {
                    if (normQueries.any { q -> t == q || d == q }) return node
                    if (partial == null && normQueries.any { q -> t.contains(q) || d.contains(q) }) {
                        partial = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return partial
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
