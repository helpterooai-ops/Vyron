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
import android.view.accessibility.AccessibilityWindowInfo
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
        "فايرفوكس" to listOf("firefox", "فايرفوكس"),
        "فايروفس" to listOf("firefox", "فايرفوكس"),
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

    fun currentForegroundPackage(): String {
        return findBestActiveRoot()?.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""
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

        // 3. طبقة السرعة المحلية (0 توكن) للأوامر المباشرة الفورية (مع الفتح البشري للتطبيقات)
        if (VyronEventBus.aiMode != "ai_only" && tryLocalZeroTokenCommand(gen, original, norm)) {
            return
        }

        // 4. طبقة العقل الهجين متعدد الخطوات (Gemini / Vertex AI)
        if (VyronEventBus.aiMode != "local_only" && VyronEventBus.geminiApiKey.isNotBlank()) {
            VyronEventBus.emit("ai_start", "العقل الهجين ينفّذ: «$original»")
            runAiStep(gen, original, 0, mutableListOf())
            return
        }

        // 5. احتياطي محلي عند عدم وجود مفتاح
        runLocalFallback(gen, original, norm)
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

    private fun tryLocalZeroTokenCommand(gen: Int, original: String, norm: String): Boolean {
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

        // أوامر تيك توك والفيديوهات الفورية (0 توكن)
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

        val likeMatches = listOf("سوي اعجاب", "اعجاب", "حط اعجاب", "لايك", "حط لايك", "سوي لايك")
        if (likeMatches.any { norm == it }) {
            performInstantLike(gen)
            return true
        }

        // فتح تطبيق منفرد (ينفّذ التسلسل البشري الكامل: خروج -> درج التطبيقات -> بحث -> ضغط)
        if (!isCompoundTask(norm)) {
            val openPrefixes = listOf("افتح لي ", "افتح ", "شغل ", "روح تطبيق ", "روح على ", "روح ")
            for (prefix in openPrefixes) {
                if (norm.startsWith(prefix)) {
                    val appName = stripOriginalPrefix(original, prefix)
                    if (appName.isNotEmpty() && resolveInstalledAppInfo(appName) != null) {
                        openAppHumanWay(gen, appName) {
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
        val root = findBestActiveRoot()
        val pkg = root?.packageName?.toString()?.lowercase(Locale.ROOT) ?: ""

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

        if (VyronEventBus.geminiApiKey.isNotBlank() && VyronEventBus.aiMode != "local_only") {
            runAiStep(gen, "سوي إعجاب", 0, mutableListOf())
        } else {
            report("لم أجد زر إعجاب على هذه الشاشة", "")
            finishTask(gen)
        }
    }

    /** حلقة العقل الهجين متعددة الخطوات (Observe -> Plan -> Act) */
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

        val root = findBestActiveRoot()
        val snapshot = VyronScreenCompressor.capture(root, resources.displayMetrics.heightPixels)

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
                }, 1150L)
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
                }, 850L)
            }

            "open" -> {
                val appName = decision.text.trim()
                history.add("open:$appName")
                openAppHumanWay(gen, appName) {
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, 1450L)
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
                val targetRect = node?.rect ?: findEditableNode(findBestActiveRoot())?.let {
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
                typeVisuallyAtRect(gen, targetRect, decision.text, decision.submit) {
                    mainHandler.postDelayed({
                        runAiStep(gen, goal, stepIndex + 1, history)
                    }, if (decision.submit) 1400L else 900L)
                }
            }

            else -> finishTask(gen)
        }
    }

    /**
     * فتح التطبيقات بأسلوب بشري كامل (زي Skydive):
     * 1) يبحث عن الأيقونة على الشاشة الحالية
     * 2) يخرج للشاشة الرئيسية (Home) ويبحث عنها
     * 3) يسحب للأعلى لفتح قائمة التطبيقات (App Drawer)
     * 4) يضغط شريط البحث ويكتب اسم التطبيق الفعلي حرفاً بحرف ويضغط الأيقونة
     */
    private fun openAppHumanWay(gen: Int, rawAppName: String, onDone: () -> Unit) {
        if (gen != taskGeneration.get()) return
        val appInfo = resolveInstalledAppInfo(rawAppName)
        val searchQueries = buildAppQueries(rawAppName).toMutableList().apply {
            if (appInfo != null) add(0, appInfo.displayLabel)
        }.distinct()

        // إذا كان المستخدم داخل التطبيق المطلوب بالفعل، نكمل مباشرة
        val activePkg = currentForegroundPackage()
        if (appInfo != null && activePkg == appInfo.packageName.lowercase(Locale.ROOT)) {
            onDone()
            return
        }

        // خطوة 1: هل الأيقونة ظاهرة الآن على الشاشة؟
        val currentRoot = findBestActiveRoot()
        if (currentRoot != null && tapAppIconIfVisible(currentRoot, searchQueries, minTopY = 0)) {
            report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
            mainHandler.postDelayed(onDone, 900L)
            return
        }

        // إذا اختار المستخدم وضع الفتح المباشر السريع من الإعدادات
        if (!VyronEventBus.humanAppLaunch) {
            if (launchByPackageFallback(appInfo, rawAppName)) {
                mainHandler.postDelayed(onDone, 900L)
            } else {
                onDone()
            }
            return
        }

        // خطوة 2: الخروج من التطبيق الحالي للشاشة الرئيسية
        VyronEventBus.emit("action", "الخروج للبحث عن «${appInfo?.displayLabel ?: rawAppName}»")
        performGlobalAction(GLOBAL_ACTION_HOME)

        mainHandler.postDelayed({
            if (gen != taskGeneration.get()) return@postDelayed
            val homeRoot = findBestActiveRoot()
            if (homeRoot != null && tapAppIconIfVisible(homeRoot, searchQueries, minTopY = 0)) {
                report("فتحت ${appInfo?.displayLabel ?: rawAppName} من الرئيسية", "فتحت $rawAppName")
                mainHandler.postDelayed(onDone, 900L)
                return@postDelayed
            }

            // خطوة 3: السحب للأعلى لفتح درج التطبيقات (App Drawer)
            performVisualSwipe("up") {
                mainHandler.postDelayed({
                    if (gen != taskGeneration.get()) return@postDelayed
                    val drawerRoot = findBestActiveRoot()
                    if (drawerRoot != null && tapAppIconIfVisible(drawerRoot, searchQueries, minTopY = 0)) {
                        report("فتحت ${appInfo?.displayLabel ?: rawAppName} من قائمة التطبيقات", "فتحت $rawAppName")
                        mainHandler.postDelayed(onDone, 900L)
                        return@postDelayed
                    }

                    // خطوة 4: الضغط على شريط بحث التطبيقات وكتابة الاسم الفعلي للتطبيق
                    val searchNode = drawerRoot?.let { findLauncherSearchNode(it) }
                    val typeLabel = appInfo?.displayLabel ?: rawAppName

                    if (searchNode != null) {
                        val searchRect = Rect()
                        searchNode.getBoundsInScreen(searchRect)
                        typeVisuallyAtRect(gen, searchRect, typeLabel, submit = false) {
                            mainHandler.postDelayed({
                                if (gen != taskGeneration.get()) return@postDelayed
                                val resultsRoot = findBestActiveRoot()
                                val tapped = resultsRoot != null &&
                                    tapAppIconIfVisible(resultsRoot, searchQueries, minTopY = searchRect.bottom)
                                if (tapped) {
                                    report("فتحت $typeLabel عبر البحث", "فتحت $rawAppName")
                                    mainHandler.postDelayed(onDone, 950L)
                                } else {
                                    // ملاذ أخير فقط إذا أخفى اللانشر نتائج البحث عن شجرة الوصول
                                    launchByPackageFallback(appInfo, rawAppName)
                                    mainHandler.postDelayed(onDone, 900L)
                                }
                            }, 850L)
                        }
                    } else {
                        launchByPackageFallback(appInfo, rawAppName)
                        mainHandler.postDelayed(onDone, 900L)
                    }
                }, 650L)
            }
        }, 700L)
    }

    private fun tapAppIconIfVisible(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        minTopY: Int
    ): Boolean {
        val node = findBestNodeByQueries(root, queries, excludeEditable = true, minTopY = minTopY)
            ?: return false
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) return false

        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
        }
        return true
    }

    private fun findLauncherSearchNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val searchHints = listOf(
            "بحث", "البحث", "search", "finder", "app_search", "search_src_text", "search_bar"
        )
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var fallbackEditable: AccessibilityNodeInfo? = null

        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val r = Rect()
                node.getBoundsInScreen(r)
                // شريط بحث التطبيقات يكون عادة في النصف العلوي من الشاشة
                if (!r.isEmpty && r.top < resources.displayMetrics.heightPixels * 0.45f) {
                    val t = normalizeArabic(node.text?.toString() ?: "")
                    val d = normalizeArabic(node.contentDescription?.toString() ?: "")
                    val id = (node.viewIdResourceName ?: "").lowercase(Locale.ROOT)
                    if (searchHints.any { h -> t.contains(h) || d.contains(h) || id.contains(h) }) {
                        return node
                    }
                    if (node.isEditable && fallbackEditable == null) {
                        fallbackEditable = node
                    }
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

    private fun runLocalFallback(gen: Int, original: String, norm: String) {
        val root = findBestActiveRoot()
        val writePrefixes = listOf("اكتب له ", "اكتب تعليق ", "اكتب ", "سجل ")
        for (p in writePrefixes) {
            if (norm.startsWith(p)) {
                val txt = stripOriginalPrefix(original, p)
                val editable = findEditableNode(root)
                if (editable != null) {
                    val r = Rect()
                    editable.getBoundsInScreen(r)
                    typeVisuallyAtRect(gen, r, txt, submit = false) { finishTask(gen) }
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

        report("أضف مفتاح الذكاء واختبره في الإعدادات لتنفيذ: «$original»", "أضف مفتاح الذكاء")
        finishTask(gen)
    }

    private fun typeVisuallyAtRect(
        gen: Int,
        rect: Rect,
        text: String,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        if (gen != taskGeneration.get()) return
        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
            mainHandler.postDelayed({
                if (gen != taskGeneration.get()) return@postDelayed
                typeCharacterByCharacter(gen, text, 1, submit, onDone)
            }, 430L)
        }
    }

    private fun typeCharacterByCharacter(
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

        val slice = fullText.substring(0, charIndex.coerceAtMost(fullText.length))
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, slice)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (charIndex < fullText.length) {
            val inc = if (fullText.length > 30) 2 else 1
            mainHandler.postDelayed({
                typeCharacterByCharacter(gen, fullText, charIndex + inc, submit, onDone)
            }, VyronEventBus.typingDelayMs())
        } else {
            if (submit) {
                mainHandler.postDelayed({
                    if (gen != taskGeneration.get()) return@postDelayed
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
        }, 420L)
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

    /** إيجاد النافذة النشطة الحقيقية مع تجاهل نوافذ ڤايرون والنظام */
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
                val pkg = root.packageName?.toString() ?: ""
                if (pkg != "com.vyron.vyron") return root
            }
        }
        return active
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
