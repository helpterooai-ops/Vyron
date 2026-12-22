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
            VyronCursorOverlay.scheduleHide(200L)
            VyronEventBus.setExecuting(false)
            report("تم إيقاف المهمة فوراً", "تم الإيقاف")
            return
        }

        // 2. تأكيد أو إلغاء درع الأمان
        if (VyronEventBus.pendingSensitiveTarget != null) {
            when {
                norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" || norm == "نفذ" -> {
                    val rect = pendingRiskRect
                    val label = VyronEventBus.pendingSensitiveTarget ?: "العنصر"
                    val resumeGoal = pendingRiskGoal
                    val resumePlan = pendingRiskPlan
                    val resumeHistory = pendingRiskHistory.toMutableList()
                    clearPendingRisk()

                    if (rect != null) {
                        val gen = taskGeneration.incrementAndGet()
                        VyronEventBus.setExecuting(true)
                        val beforeSig = captureSnapshot().signature
                        VyronCursorOverlay.moveAndTap(this, rect.exactCenterX(), rect.exactCenterY()) {
                            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                            report("تم التأكيد والضغط على: $label", "تم")
                            if (resumeGoal != null) {
                                resumeHistory.add("confirmed:$label")
                                waitForScreenSettle(gen, beforeSig, maxWaitMs = 900L) {
                                    runAiStep(gen, resumeGoal, 1, resumeHistory, resumePlan)
                                }
                            } else {
                                finishTask(gen)
                            }
                        }
                    }
                    return
                }
                norm == "الغاء" || norm == "لا" -> {
                    clearPendingRisk()
                    VyronCursorOverlay.scheduleHide(200L)
                    report("تم إلغاء الإجراء الحساس", "تم الإلغاء")
                    return
                }
            }
        }

        val gen = taskGeneration.incrementAndGet()
        clearPendingRisk()
        VyronEventBus.setExecuting(true)

        // 3. الأوامر الفردية المباشرة فقط (0 توكن) — أي مهمة مركّبة تذهب فوراً للعقل الهجين
        if (VyronEventBus.aiMode != "ai_only" && tryLocalZeroTokenCommand(gen, original, norm)) {
            return
        }

        // 4. حلقة العقل الهجين السريعة متعددة الخطوات (Skydive-grade Loop)
        if (VyronEventBus.aiMode != "local_only" && VyronEventBus.geminiApiKey.isNotBlank()) {
            VyronEventBus.emit("ai_start", "ينفّذ: «$original»")
            runAiStep(gen, original, 0, mutableListOf(), "")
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

        // أوامر تيك توك والفيديوهات الفردية (0 توكن)
        val nextVideoMatches = listOf(
            "انكش", "انكش الفيديو", "انكش الفيديو اللي بعده", "الفيديو اللي بعده",
            "اللي بعده", "التالي", "قلب", "مرر لتحت", "انزل", "اسحب لتحت", "تحت"
        )
        if (nextVideoMatches.any { norm == it } && !isCompoundTask(norm)) {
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

        // فتح تطبيق منفرد فقط (بدون مهام إضافية)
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
            " و", " ثم ", " بعدين ", " وبعدين ", " ابحث ", " اكتب ", " علق ",
            " تعليق ", " رد ", " ارسل ", " اتصل ", " قناه ", " فيديو ", " كبر ", " عرضي "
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
            runAiStep(gen, "سوي إعجاب", 0, mutableListOf(), "")
        } else {
            report("لم أجد زر إعجاب على هذه الشاشة", "")
            finishTask(gen)
        }
    }

    private fun captureSnapshot(): ScreenSnapshot {
        val dm = resources.displayMetrics
        return VyronScreenCompressor.capture(findBestActiveRoot(), dm.widthPixels, dm.heightPixels)
    }

    /** انتظار تكيّفي سريع: يفحص الشاشة كل 200ms ويتقدم فور تغيّرها واستقرارها */
    private fun waitForScreenSettle(
        gen: Int,
        previousSignature: String,
        maxWaitMs: Long,
        onSettled: (changed: Boolean) -> Unit
    ) {
        val startMs = System.currentTimeMillis()
        fun poll() {
            if (gen != taskGeneration.get()) return
            val elapsed = System.currentTimeMillis() - startMs
            val currentSig = captureSnapshot().signature
            if (currentSig != previousSignature && currentSig != "empty") {
                // مهلة استقرار قصيرة جداً لاكتمال رسم العناصر بعد الانتقال
                mainHandler.postDelayed({
                    if (gen == taskGeneration.get()) onSettled(true)
                }, 220L)
            } else if (elapsed >= maxWaitMs) {
                onSettled(false)
            } else {
                mainHandler.postDelayed({ poll() }, 200L)
            }
        }
        mainHandler.postDelayed({ poll() }, 260L)
    }

    /** حلقة العقل الهجين السريعة والدقيقة */
    private fun runAiStep(
        gen: Int,
        goal: String,
        stepIndex: Int,
        history: MutableList<String>,
        planNote: String
    ) {
        if (gen != taskGeneration.get()) return
        if (stepIndex >= VyronEventBus.maxSteps) {
            report("انتهت خطوات المهمة (${VyronEventBus.maxSteps})", "انتهى الحد")
            finishTask(gen)
            return
        }

        val snapshot = captureSnapshot()

        aiExecutor.execute {
            if (gen != taskGeneration.get()) return@execute
            val decision = VyronAiPlanner.planNextStep(this, goal, snapshot, history, planNote)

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

        val nextPlan = decision.planNote.ifBlank { "" }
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
                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                }, 750L)
            }

            "back" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                history.add("back")
                waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 800L) {
                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "home" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                history.add("home")
                waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 800L) {
                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                }
            }

            "open" -> {
                val appName = decision.text.trim()
                history.add("open:$appName")
                openAppHumanWay(gen, appName) {
                    waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 1100L) {
                        runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            "swipe" -> {
                history.add("swipe:${decision.direction}")
                performVisualSwipe(decision.direction) {
                    waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 700L) {
                        runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            "tapxy" -> {
                val dm = resources.displayMetrics
                val x = dm.widthPixels * (decision.xPercent / 100f)
                val y = dm.heightPixels * (decision.yPercent / 100f)
                history.add("tapxy:${decision.xPercent},${decision.yPercent}")
                VyronCursorOverlay.moveAndTap(this, x, y) {
                    dispatchPhysicalTap(x, y)
                    waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 800L) {
                        runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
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
                            runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                        }, 450L)
                    }
                }
            }

            "tap" -> {
                val node = snapshot.nodes[decision.targetId]
                if (node == null) {
                    history.add("NO_CHANGE:invalid_id_${decision.targetId}")
                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    return
                }

                if (VyronEventBus.riskGateEnabled && isSensitiveLabel(node.label)) {
                    VyronEventBus.pendingSensitiveTarget = node.label
                    pendingRiskRect = node.rect
                    pendingRiskGoal = goal
                    pendingRiskPlan = nextPlan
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

                val targetX = node.rect.exactCenterX()
                val targetY = node.rect.exactCenterY()
                VyronCursorOverlay.moveAndTap(this, targetX, targetY) {
                    dispatchPhysicalTap(targetX, targetY)
                    waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 850L) { changed ->
                        if (!changed) {
                            // محاولة نقر برمجية احتياطية على نفس العنصر إذا لم يستجب اللمس
                            val clickedBackup = tryAccessibilityClickAt(node.rect)
                            if (clickedBackup) {
                                waitForScreenSettle(gen, snapshot.signature, maxWaitMs = 600L) { changed2 ->
                                    history.add(
                                        if (changed2) "tap:${node.label.take(16)}"
                                        else "NO_CHANGE:tap_${decision.targetId}"
                                    )
                                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                                }
                                return@waitForScreenSettle
                            }
                            history.add("NO_CHANGE:tap_${decision.targetId}")
                        } else {
                            history.add("tap:${node.label.take(16)}")
                        }
                        runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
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
                    history.add("NO_CHANGE:no_input_box")
                    runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    return
                }

                history.add("type:${decision.text.take(20)}")
                typeVisuallyAtRect(gen, targetRect, decision.text, decision.submit) {
                    waitForScreenSettle(
                        gen,
                        snapshot.signature,
                        maxWaitMs = if (decision.submit) 1150L else 650L
                    ) {
                        runAiStep(gen, goal, stepIndex + 1, history, nextPlan)
                    }
                }
            }

            else -> finishTask(gen)
        }
    }

    /** فتح التطبيق بأسلوب بشري سريع ودقيق (بدون إضاعة ثوانٍ في انتظارات ثابتة) */
    private fun openAppHumanWay(gen: Int, rawAppName: String, onDone: () -> Unit) {
        if (gen != taskGeneration.get()) return
        val appInfo = resolveInstalledAppInfo(rawAppName)
        val searchQueries = buildAppQueries(rawAppName).toMutableList().apply {
            if (appInfo != null) add(0, appInfo.displayLabel)
        }.distinct()

        // إذا كان التطبيق مفتوحاً بالفعل، انتقل مباشرة للخطوة التالية
        val activePkg = currentForegroundPackage()
        if (appInfo != null && activePkg == appInfo.packageName.lowercase(Locale.ROOT)) {
            onDone()
            return
        }

        // 1) هل أيقونة التطبيق ظاهرة على الشاشة الحالية؟
        val currentRoot = findBestActiveRoot()
        if (currentRoot != null && tapAppIconIfVisible(currentRoot, searchQueries, minTopY = 0)) {
            report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
            waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1100L, onDone = onDone)
            return
        }

        if (!VyronEventBus.humanAppLaunch) {
            if (launchByPackageFallback(appInfo, rawAppName)) {
                waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1100L, onDone = onDone)
            } else {
                onDone()
            }
            return
        }

        // 2) الخروج للشاشة الرئيسية
        val beforeHomeSig = captureSnapshot().signature
        performGlobalAction(GLOBAL_ACTION_HOME)

        waitForScreenSettle(gen, beforeHomeSig, maxWaitMs = 650L) {
            if (gen != taskGeneration.get()) return@waitForScreenSettle
            val homeRoot = findBestActiveRoot()
            if (homeRoot != null && tapAppIconIfVisible(homeRoot, searchQueries, minTopY = 0)) {
                report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1100L, onDone = onDone)
                return@waitForScreenSettle
            }

            // 3) فتح درج التطبيقات بسرعة
            val beforeDrawerSig = captureSnapshot().signature
            performVisualSwipe("up") {
                waitForScreenSettle(gen, beforeDrawerSig, maxWaitMs = 650L) {
                    if (gen != taskGeneration.get()) return@waitForScreenSettle
                    val drawerRoot = findBestActiveRoot()
                    if (drawerRoot != null && tapAppIconIfVisible(drawerRoot, searchQueries, minTopY = 0)) {
                        report("فتحت ${appInfo?.displayLabel ?: rawAppName}", "فتحت $rawAppName")
                        waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1100L, onDone = onDone)
                        return@waitForScreenSettle
                    }

                    // 4) البحث السريع داخل درج التطبيقات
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
                                    report("فتحت $typeLabel", "فتحت $rawAppName")
                                    waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1100L, onDone = onDone)
                                } else {
                                    launchByPackageFallback(appInfo, rawAppName)
                                    waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1000L, onDone = onDone)
                                }
                            }, 550L)
                        }
                    } else {
                        launchByPackageFallback(appInfo, rawAppName)
                        waitForAppOpened(gen, appInfo?.packageName, maxWaitMs = 1000L, onDone = onDone)
                    }
                }
            }
        }
    }

    private fun waitForAppOpened(
        gen: Int,
        expectedPackage: String?,
        maxWaitMs: Long,
        onDone: () -> Unit
    ) {
        if (expectedPackage.isNullOrBlank()) {
            mainHandler.postDelayed({ if (gen == taskGeneration.get()) onDone() }, 550L)
            return
        }
        val start = System.currentTimeMillis()
        fun check() {
            if (gen != taskGeneration.get()) return
            val cur = currentForegroundPackage()
            if (cur == expectedPackage.lowercase(Locale.ROOT) ||
                System.currentTimeMillis() - start >= maxWaitMs
            ) {
                mainHandler.postDelayed({ if (gen == taskGeneration.get()) onDone() }, 250L)
            } else {
                mainHandler.postDelayed({ check() }, 180L)
            }
        }
        mainHandler.postDelayed({ check() }, 250L)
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

    /** كتابة بشرية مرئية وسريعة بدون تأخير زائد ولا نقرات عشوائية على الكيبورد */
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

            // انتظار ذكي قصير حتى يصبح حقل الكتابة جاهزاً (يفحص كل 120ms)
            fun waitForInput(attempt: Int) {
                if (gen != taskGeneration.get()) return
                val field = findEditableNode(findBestActiveRoot())
                if (field != null || attempt >= 4) {
                    typeSmoothChunks(gen, text, 1, submit, onDone)
                } else {
                    mainHandler.postDelayed({ waitForInput(attempt + 1) }, 120L)
                }
            }
            mainHandler.postDelayed({ waitForInput(0) }, 180L)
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
                "normal" -> 44L
                else -> 22L
            }
            mainHandler.postDelayed({
                typeSmoothChunks(gen, fullText, endIdx + chunk, submit, onDone)
            }, delay)
        } else {
            if (submit) {
                mainHandler.postDelayed({
                    if (gen != taskGeneration.get()) return@postDelayed
                    submitFocusedField(field, fullText, onDone)
                }, 180L)
            } else {
                onDone()
            }
        }
    }

    /** إرسال/تنفيذ البحث بدقة عبر IME_ENTER أو مطابقة أول اقتراح مطابق بدون النقر العشوائي على زاوية الشاشة */
    private fun submitFocusedField(
        field: AccessibilityNodeInfo,
        typedText: String,
        onDone: () -> Unit
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val entered = field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            if (entered) {
                onDone()
                return
            }
        }

        // خطة بديلة ذكية: البحث عن زر إرسال/بحث صريح أو اقتراح مطابق تماماً للنص المكتوب
        val root = findBestActiveRoot()
        if (root != null) {
            val exactSuggestion = findBestNodeByQueries(
                root,
                listOf(typedText, "بحث", "إرسال", "send"),
                excludeEditable = true
            )
            if (exactSuggestion != null) {
                val r = Rect()
                exactSuggestion.getBoundsInScreen(r)
                if (!r.isEmpty) {
                    VyronCursorOverlay.moveAndTap(this, r.exactCenterX(), r.exactCenterY()) {
                        dispatchPhysicalTap(r.exactCenterX(), r.exactCenterY())
                        onDone()
                    }
                    return
                }
            }
        }
        onDone()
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
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        mainHandler.postDelayed(onDone, 300L)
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
        VyronCursorOverlay.scheduleHide(650L)
        mainHandler.postDelayed({
            if (gen == taskGeneration.get()) {
                VyronEventBus.setExecuting(false)
            }
        }, 280L)
    }

    private fun clearPendingRisk() {
        VyronEventBus.pendingSensitiveTarget = null
        pendingRiskRect = null
        pendingRiskGoal = null
        pendingRiskPlan = ""
        pendingRiskHistory.clear()
    }

    private fun isSensitiveLabel(label: String): Boolean {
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
