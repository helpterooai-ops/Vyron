package com.vyron.vyron

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class VyronAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var instance: VyronAccessibilityService? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private val taskGeneration = AtomicInteger(0)

    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var pendingRiskRect: Rect? = null
    private var pendingRiskGoal: String? = null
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
        "تيك توك" to listOf("tiktok", "musically", "trill", "تيك توك", "تيكتوك"),
        "تيكتوك" to listOf("tiktok", "musically", "trill", "تيك توك", "تيكتوك"),
        "جوجل كروم" to listOf("chrome", "كروم", "جوجل كروم"),
        "قوقل كروم" to listOf("chrome", "كروم", "جوجل كروم"),
        "كروم" to listOf("chrome", "كروم"),
        "تليجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "تلجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "انستقرام" to listOf("instagram", "انستقرام", "انستا"),
        "انستا" to listOf("instagram", "انستقرام", "انستا"),
        "الاعدادات" to listOf("settings", "الإعدادات", "الضبط"),
        "الضبط" to listOf("settings", "الإعدادات", "الضبط"),
        "الكاميرا" to listOf("camera", "الكاميرا"),
        "الخرائط" to listOf("maps", "خرائط"),
        "الهاتف" to listOf("phone", "dialer", "الهاتف"),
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
        VyronEventBus.emit("status", "محرك ڤايرون الهجين متصل وجاهز")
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

    private fun speakBrief(text: String) {
        if (VyronEventBus.whisperModeEnabled && ttsReady && text.isNotBlank()) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vyron_tts")
        }
    }

    fun executeCommand(rawCommand: String) {
        val original = expandRoutineIfMatched(rawCommand.trim())
        val norm = normalizeArabic(original)
        if (norm.isEmpty()) return

        // 1. أمر الإيقاف الفوري
        if (norm == "توقف" || norm == "وقف" || norm == "الغاء المهمه") {
            taskGeneration.incrementAndGet()
            clearPendingRisk()
            VyronCursorOverlay.scheduleHide(250L)
            VyronEventBus.setExecuting(false)
            report("تم إيقاف المهمة فوراً", "تم الإيقاف")
            return
        }

        // 2. معالجة تأكيد أو إلغاء درع الأمان
        if (VyronEventBus.pendingSensitiveTarget != null) {
            when {
                norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" || norm == "نفذ" -> {
                    val rect = pendingRiskRect
                    val label = VyronEventBus.pendingSensitiveTarget ?: "العنصر"
                    val resumeGoal = pendingRiskGoal
                    val resumeHistory = pendingRiskHistory.toMutableList()
                    clearPendingRisk()

                    if (rect != null) {
                        val gen = taskGeneration.incrementAndGet()
                        VyronEventBus.setExecuting(true)
                        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
                            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                            report("تم التأكيد والضغط على: $label", "تم التنفيذ")
                            if (resumeGoal != null) {
                                resumeHistory.add("confirmed:$label")
                                mainHandler.postDelayed({
                                    runAiStep(gen, resumeGoal, 1, resumeHistory)
                                }, 950L)
                            } else {
                                finishTask(gen)
                            }
                        }
                    }
                    return
                }
                norm == "الغاء" || norm == "لا" -> {
                    clearPendingRisk()
                    VyronCursorOverlay.scheduleHide(250L)
                    report("تم إلغاء الإجراء الحساس", "تم الإلغاء")
                    return
                }
            }
        }

        val gen = taskGeneration.incrementAndGet()
        clearPendingRisk()
        VyronEventBus.setExecuting(true)

        // 3. طبقة السرعة المحلية (0 توكن) للأوامر المباشرة الفورية في الوضع الهجين والمحلي
        if (VyronEventBus.aiMode != "ai_only" && tryLocalZeroTokenCommand(gen, original, norm)) {
            return
        }

        // 4. طبقة العقل الهجين (Gemini Multi-Step Loop بمستوى Skydive)
        if (VyronEventBus.aiMode != "local_only" && VyronEventBus.geminiApiKey.isNotBlank()) {
            VyronEventBus.emit("ai_start", "العقل الهجين يحلّل الشاشة لـ: «$original»")
            runAiStep(gen, original, 0, mutableListOf())
            return
        }

        // 5. احتياطي محلي عند عدم إدخال مفتاح API
        runLocalFallback(gen, original, norm)
    }

    /** استبدال عبارة الاختصار الصوتي بالمهمة الكاملة المحفوظة */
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

    /** أوامر فورية بدون أي استهلاك توكن (التمرير، تيك توك، الإعجاب، فتح تطبيق منفرد، التنقل) */
    private fun tryLocalZeroTokenCommand(gen: Int, original: String, norm: String): Boolean {
        // تنقل النظام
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
                report("فتح الإشعارات", "الإشعارات")
                finishTask(gen)
                return true
            }
            "التطبيقات الاخيره", "الاخيره" -> {
                performGlobalAction(GLOBAL_ACTION_RECENTS)
                report("التطبيقات الأخيرة", "الأخيرة")
                finishTask(gen)
                return true
            }
        }

        // أوامر تيك توك والفيديوهات السريعة (0 توكن)
        val nextVideoMatches = listOf(
            "انكش", "انكش الفيديو", "انكش الفيديو اللي بعده", "الفيديو اللي بعده",
            "اللي بعده", "التالي", "قلب", "مرر لتحت", "انزل", "اسحب لتحت", "تحت"
        )
        if (nextVideoMatches.any { norm == it || norm.startsWith("$it ") } && !isCompoundTask(norm)) {
            performVisualSwipe("up") {
                report("الفيديو التالي", "")
                finishTask(gen)
            }
            return true
        }

        val prevVideoMatches = listOf(
            "الفيديو اللي قبله", "اللي قبله", "السابق", "ارجع للفيديو", "اطلع", "اسحب لفوق", "فوق"
        )
        if (prevVideoMatches.any { norm == it } && !isCompoundTask(norm)) {
            performVisualSwipe("down") {
                report("الفيديو السابق", "")
                finishTask(gen)
            }
            return true
        }

        // أمر الإعجاب السريع (0 توكن)
        val likeMatches = listOf("سوي اعجاب", "اعجاب", "حط اعجاب", "لايك", "حط لايك", "سوي لايك")
        if (likeMatches.any { norm == it }) {
            performInstantLike(gen)
            return true
        }

        // فتح تطبيق منفرد فقط (بدون مهام إضافية مركّبة بعده)
        if (!isCompoundTask(norm)) {
            val openPrefixes = listOf("افتح لي ", "افتح ", "شغل ")
            for (prefix in openPrefixes) {
                if (norm.startsWith(prefix)) {
                    val appName = stripOriginalPrefix(original, prefix)
                    if (appName.isNotEmpty() && findPackageForApp(appName) != null) {
                        openAppVisually(appName) {
                            finishTask(gen)
                        }
                        return true
                    }
                }
            }
        }

        return false
    }

    private fun isCompoundTask(norm: String): Boolean {
        val multiMarkers = listOf(
            " و", " ثم ", " بعدين ", " وبعدين ", " ابحث ", " اكتب ", " علق ", " تعليق ", " رد ", " ارسل "
        )
        return multiMarkers.any { norm.contains(it) }
    }

    private fun performInstantLike(gen: Int) {
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""

        // في تيك توك وريلز: نقرتان سريعتان في منتصف الشاشة بالمؤشر الدائري
        if (pkg.contains("musically") || pkg.contains("trill") || pkg.contains("tiktok")) {
            val dm = resources.displayMetrics
            val cx = dm.widthPixels * 0.5f
            val cy = dm.heightPixels * 0.48f
            VyronCursorOverlay.moveAndTap(this, cx, cy) {
                dispatchDoubleTap(cx, cy) {
                    report("تم تسجيل الإعجاب", "إعجاب")
                    finishTask(gen)
                }
            }
            return
        }

        // في باقي التطبيقات: البحث عن زر الإعجاب والضغط عليه
        if (root != null) {
            val likeNode = findBestNodeByQueries(root, listOf("اعجاب", "إعجاب", "like", "digg"))
            if (likeNode != null) {
                val rect = Rect()
                likeNode.getBoundsInScreen(rect)
                VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
                    dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                    report("تم تسجيل الإعجاب", "إعجاب")
                    finishTask(gen)
                }
                return
            }
        }

        // إذا لم يوجد زر واضح، نمرّرها للذكاء الهجين إن وُجد مفتاح
        if (VyronEventBus.geminiApiKey.isNotBlank() && VyronEventBus.aiMode != "local_only") {
            runAiStep(gen, "سوي إعجاب", 0, mutableListOf())
        } else {
            report("لم أجد زر إعجاب على هذه الشاشة", "")
            finishTask(gen)
        }
    }

    /** حلقة الذكاء الهجين متعددة الخطوات (Skydive-style Observe -> Plan -> Act) */
    private fun runAiStep(
        gen: Int,
        goal: String,
        stepIndex: Int,
        history: MutableList<String>
    ) {
        if (gen != taskGeneration.get()) return
        if (stepIndex >= VyronEventBus.maxSteps) {
            report("وصلت للحد الأقصى للخطوات (${VyronEventBus.maxSteps})", "انتهى الحد")
            finishTask(gen)
            return
        }

        val snapshot = VyronScreenCompressor.capture(rootInActiveWindow)

        aiExecutor.execute {
            if (gen != taskGeneration.get()) return@execute
            val decision = VyronAiPlanner.planNextStep(this, goal, snapshot, history)

            mainHandler.post {
                if (gen != taskGeneration.get()) return@post
                executeAiDecision(gen, goal, stepIndex, history, snapshot, decision)
            }
        }
    }

    private fun executeAiDecision(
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

        if (decision.summary.isNotEmpty()) {
            VyronEventBus.emit(
                type = "ai_step",
                message = decision.summary,
                tokens = decision.tokensUsed,
                model = decision.modelUsed
            )
        }

        when (decision.action) {
            "done" -> {
                speakBrief(decision.summary.ifEmpty { "تم" })
                finishTask(gen)
            }

            "wait" -> {
                history.add("wait")
                mainHandler.postDelayed({
                    runAiStep(gen, goal, stepIndex + 1, history)
                }, 1200L)
            }

            "back" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                history.add("back")
                mainHandler.postDelayed({
                    runAiStep(gen, goal, stepIndex + 1, history)
                }, 850L)
            }

            "home" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                history.add("home")
                mainHandler.postDelayed({
                    runAiStep(gen, goal, stepIndex + 1, history)
                }, 900L)
            }

            "open" -> {
                val appName = decision.text.trim()
                history.add("open:$appName")
                openAppVisually(appName) {
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 1500L)
                }
            }

            "swipe" -> {
                history.add("swipe:${decision.direction}")
                performVisualSwipe(decision.direction) {
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 900L)
                }
            }

            "dtap" -> {
                val dm = resources.displayMetrics
                val x = dm.widthPixels * (decision.xPercent / 100f)
                val y = dm.heightPixels * (decision.yPercent / 100f)
                history.add("dtap")
                VyronCursorOverlay.moveAndTap(this, x, y) {
                    dispatchDoubleTap(x, y) {
                        mainHandler.postDelayed({
                            runAiStep(gen, goal, stepIndex + 1, history)
                        }, 750L)
                    }
                }
            }

            "tap" -> {
                val node = snapshot.nodes[decision.targetId]
                if (node == null) {
                    history.add("miss:${decision.targetId}")
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 600L)
                    return
                }

                // فحص درع الأمان قبل الأزرار الحساسة
                if (VyronEventBus.riskGateEnabled && isSensitiveLabel(node.label)) {
                    VyronEventBus.pendingSensitiveTarget = node.label
                    pendingRiskRect = node.rect
                    pendingRiskGoal = goal
                    pendingRiskHistory = history.toMutableList()
                    VyronCursorOverlay.moveAndTap(
                        context = this,
                        x = node.rect.exactCenterX(),
                        y = node.rect.exactCenterY(),
                        isRiskWarning = true
                    ) {
                        report("درع الأمان: هل تؤكد «${node.label}»؟ قل (تأكيد) أو (إلغاء)", "تأكيد ${node.label}؟")
                        VyronEventBus.setExecuting(false)
                    }
                    return
                }

                history.add("tap:${node.label.take(16)}")
                VyronCursorOverlay.moveAndTap(this, node.rect.exactCenterX(), node.rect.exactCenterY()) {
                    dispatchPhysicalTap(node.rect.exactCenterX(), node.rect.exactCenterY())
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 1050L)
                }
            }

            "type" -> {
                val node = snapshot.nodes[decision.targetId]
                val targetRect = node?.rect ?: findEditableNode(rootInActiveWindow)?.let {
                    val r = Rect()
                    it.getBoundsInScreen(r)
                    r
                }

                if (targetRect == null) {
                    history.add("no_input")
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 700L)
                    return
                }

                history.add("type:${decision.text.take(18)}")
                typeVisuallyAtRect(targetRect, decision.text, decision.submit) {
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, if (decision.submit) 1400L else 900L)
                }
            }

            else -> {
                finishTask(gen)
            }
        }
    }

    /** مسار احتياطي محلي عند العمل بدون مفتاح Gemini */
    private fun runLocalFallback(gen: Int, original: String, norm: String) {
        val root = rootInActiveWindow
        val writePrefixes = listOf("اكتب له ", "اكتب تعليق ", "اكتب ", "سجل ")
        for (p in writePrefixes) {
            if (norm.startsWith(p)) {
                val txt = stripOriginalPrefix(original, p)
                val editable = findEditableNode(root)
                if (editable != null) {
                    val r = Rect()
                    editable.getBoundsInScreen(r)
                    typeVisuallyAtRect(r, txt, submit = false) { finishTask(gen) }
                    return
                }
            }
        }

        if (root != null) {
            val targetNode = findBestNodeByQueries(root, listOf(norm, original))
            if (targetNode != null) {
                val r = Rect()
                targetNode.getBoundsInScreen(r)
                VyronCursorOverlay.moveAndTap(this, r.exactCenterX(), r.exactCenterY()) {
                    dispatchPhysicalTap(r.exactCenterX(), r.exactCenterY())
                    report("ضغطت على: $original", "تم")
                    finishTask(gen)
                }
                return
            }
        }

        report("أضف مفتاح Gemini في الإعدادات لتنفيذ المهام المركّبة: «$original»", "أضف مفتاح الذكاء")
        finishTask(gen)
    }

    private fun openAppVisually(appName: String, onDone: () -> Unit) {
        val root = rootInActiveWindow
        val queries = buildAppQueries(appName)

        if (root != null) {
            val iconNode = findBestNodeByQueries(root, queries, excludeEditable = true)
            if (iconNode != null) {
                val rect = Rect()
                iconNode.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
                        dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                        report("فتحت $appName", "فتحت $appName")
                        onDone()
                    }
                    return
                }
            }
        }

        val pkg = findPackageForApp(appName)
        if (pkg != null) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launch)
                report("فتحت $appName", "فتحت $appName")
                onDone()
                return
            }
        }
        report("لم أجد تطبيقاً باسم «$appName»", "لم أجده")
        onDone()
    }

    private fun typeVisuallyAtRect(
        rect: Rect,
        text: String,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
            mainHandler.postDelayed({
                typeCharacterByCharacter(text, 1, submit, onDone)
            }, 430L)
        }
    }

    private fun typeCharacterByCharacter(
        fullText: String,
        charIndex: Int,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        val field = findEditableNode(rootInActiveWindow)
        if (field == null) {
            onDone()
            return
        }

        val slice = fullText.substring(0, charIndex.coerceAtMost(fullText.length))
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, slice)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (charIndex < fullText.length) {
            val inc = if (fullText.length > 30) 2 else 1
            mainHandler.postDelayed({
                typeCharacterByCharacter(fullText, charIndex + inc, submit, onDone)
            }, VyronEventBus.typingDelayMs())
        } else {
            if (submit) {
                mainHandler.postDelayed({
                    var submitted = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        submitted = field.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                        )
                    }
                    if (!submitted) {
                        val dm = resources.displayMetrics
                        val kbX = dm.widthPixels * 0.90f
                        val kbY = dm.heightPixels * 0.91f
                        VyronCursorOverlay.moveAndTap(this, kbX, kbY) {
                            dispatchPhysicalTap(kbX, kbY)
                            onDone()
                        }
                    } else {
                        onDone()
                    }
                }, 280L)
            } else {
                onDone()
            }
        }
    }

    private fun performVisualSwipe(direction: String, onDone: () -> Unit) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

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
        val stroke = GestureDescription.StrokeDescription(path, 0L, 300L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        mainHandler.postDelayed(onDone, 360L)
    }

    private fun dispatchPhysicalTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 70L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun dispatchDoubleTap(x: Float, y: Float, onDone: () -> Unit) {
        dispatchPhysicalTap(x, y)
        mainHandler.postDelayed({
            dispatchPhysicalTap(x, y)
            onDone()
        }, 105L)
    }

    private fun finishTask(gen: Int) {
        if (gen != taskGeneration.get()) return
        VyronCursorOverlay.scheduleHide(850L)
        mainHandler.postDelayed({
            if (gen == taskGeneration.get()) {
                VyronEventBus.setExecuting(false)
            }
        }, 450L)
    }

    private fun clearPendingRisk() {
        VyronEventBus.pendingSensitiveTarget = null
        pendingRiskRect = null
        pendingRiskGoal = null
        pendingRiskHistory.clear()
    }

    private fun isSensitiveLabel(label: String): Boolean {
        val norm = normalizeArabic(label)
        return sensitiveKeywords.any { norm.contains(normalizeArabic(it)) }
    }

    private fun buildAppQueries(raw: String): List<String> {
        val norm = normalizeArabic(raw)
        val list = mutableListOf(norm, raw.lowercase(Locale.ROOT))
        appAliases[norm]?.let { list.addAll(it) }
        return list.distinct()
    }

    private fun findPackageForApp(rawQuery: String): String? {
        val query = normalizeArabic(rawQuery)
        if (query.isEmpty()) return null
        val aliasTerms = buildAppQueries(rawQuery)

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (info in apps) {
            val label = normalizeArabic(info.loadLabel(pm).toString())
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            if (label == query || aliasTerms.any { term ->
                    val nt = normalizeArabic(term)
                    label == nt || label.contains(nt) || pkg.contains(nt)
                }
            ) {
                return info.activityInfo.packageName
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
        excludeEditable: Boolean = false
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
                if (!r.isEmpty) {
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
