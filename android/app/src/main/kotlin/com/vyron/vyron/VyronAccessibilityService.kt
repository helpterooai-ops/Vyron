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

class VyronAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var instance: VyronAccessibilityService? = null
    }

    private sealed class AgentStep {
        data class OpenApp(val appName: String) : AgentStep()
        data class OpenChannel(val channelName: String) : AgentStep()
        data class Search(val query: String) : AgentStep()
        data class TypeText(val text: String, val submit: Boolean = false) : AgentStep()
        data class TapTarget(val target: String, val bypassRisk: Boolean = false) : AgentStep()
        data class ReplyToPerson(val personName: String) : AgentStep()
        data class Swipe(val direction: String) : AgentStep()
        data class GlobalNav(val action: Int, val label: String) : AgentStep()
        data class Wait(val ms: Long) : AgentStep()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val stepQueue = ArrayDeque<AgentStep>()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val sensitiveKeywords = listOf(
        "إرسال", "ارسال", "حذف", "مسح", "إزالة", "ازالة",
        "دفع", "شراء", "تأكيد الطلب", "اتصال", "مكالمة", "نشر",
        "send", "delete", "remove", "pay", "buy", "call", "post"
    )

    // مرادفات ذكية لأزرار التطبيقات العربية والإنجليزية (تيك توك، يوتيوب، واتساب، إلخ)
    private val uiSynonyms = mapOf(
        "البريد الوارد" to listOf("البريد الوارد", "الوارد", "صندوق الوارد", "inbox", "الرسائل", "messages"),
        "الرسائل" to listOf("الرسائل", "البريد الوارد", "محادثات", "messages", "inbox", "chats"),
        "بحث" to listOf("بحث", "ابحث", "اكتشف", "search", "explore"),
        "الملف الشخصي" to listOf("الملف الشخصي", "ملفي", "انت", "profile", "me"),
        "ملفي" to listOf("الملف الشخصي", "ملفي", "profile"),
        "ارسال" to listOf("ارسال", "إرسال", "send"),
        "تعليقات" to listOf("تعليقات", "تعليق", "comments", "comment"),
        "الاشتراكات" to listOf("الاشتراكات", "subscriptions"),
        "الرئيسيه" to listOf("الرئيسية", "الصفحة الرئيسية", "home")
    )

    private val appAliases = mapOf(
        "واتساب" to listOf("whatsapp", "واتساب", "واتس"),
        "واتس" to listOf("whatsapp", "واتساب", "واتس"),
        "يوتيوب" to listOf("youtube", "يوتيوب"),
        "تيك توك" to listOf("tiktok", "تيك توك", "تيكتوك"),
        "تيكتوك" to listOf("tiktok", "تيك توك", "تيكتوك"),
        "تليجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "تلجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "انستقرام" to listOf("instagram", "انستقرام", "انستا"),
        "انستا" to listOf("instagram", "انستقرام", "انستا"),
        "كروم" to listOf("chrome", "كروم"),
        "الاعدادات" to listOf("settings", "الإعدادات", "الضبط"),
        "الإعدادات" to listOf("settings", "الإعدادات", "الضبط"),
        "الضبط" to listOf("settings", "الإعدادات", "الضبط"),
        "الكاميرا" to listOf("camera", "الكاميرا"),
        "كاميرا" to listOf("camera", "الكاميرا"),
        "الخرائط" to listOf("maps", "خرائط"),
        "خرائط" to listOf("maps", "خرائط"),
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
        tts = TextToSpeech(this, this)
        VyronEventBus.emit("status", "محرك التحكم البشري متصل وجاهز")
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
        stepQueue.clear()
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

    fun executeCommand(rawCommand: String, bypassRisk: Boolean = false) {
        val cleaned = rawCommand.trim()
        val norm = normalizeArabic(cleaned)
        if (norm.isEmpty()) return

        // التعامل مع تأكيد أو إلغاء درع الأمان
        if (VyronEventBus.pendingSensitiveTarget != null) {
            when {
                norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" || norm == "نفذ" -> {
                    val target = VyronEventBus.pendingSensitiveTarget!!
                    VyronEventBus.pendingSensitiveTarget = null
                    stepQueue.clear()
                    stepQueue.add(AgentStep.TapTarget(target, bypassRisk = true))
                    startQueueExecution()
                    return
                }
                norm == "الغاء" || norm == "لا" || norm == "توقف" -> {
                    VyronEventBus.pendingSensitiveTarget = null
                    VyronCursorOverlay.scheduleHide(300L)
                    report("تم إلغاء الإجراء الحساس", "تم الإلغاء")
                    return
                }
            }
        }

        val steps = parseIntoSteps(cleaned, bypassRisk)
        if (steps.isEmpty()) {
            report("لم أتعرف على خطوات الأمر: «$cleaned»", "")
            return
        }

        stepQueue.clear()
        stepQueue.addAll(steps)
        startQueueExecution()
    }

    /** تحليل الجملة العربية الطويلة إلى سلسلة خطوات متتابعة ينفذها المؤشر أمام المستخدم */
    private fun parseIntoSteps(rawInput: String, bypassRisk: Boolean): List<AgentStep> {
        val clauses = splitClauses(rawInput)
        val steps = mutableListOf<AgentStep>()

        for ((index, clauseRaw) in clauses.withIndex()) {
            val clause = clauseRaw.trim()
            val norm = normalizeArabic(clause)
            if (norm.isEmpty()) continue

            if (index > 0) {
                steps.add(AgentStep.Wait(900L))
            }

            when {
                norm == "رجوع" || norm == "ارجع" || norm == "العوده" ->
                    steps.add(AgentStep.GlobalNav(GLOBAL_ACTION_BACK, "رجوع"))

                norm == "الرئيسيه" || norm == "الهوم" || norm == "الشاشه الرئيسيه" ->
                    steps.add(AgentStep.GlobalNav(GLOBAL_ACTION_HOME, "الرئيسية"))

                norm == "التطبيقات الاخيره" || norm == "الاخيره" ->
                    steps.add(AgentStep.GlobalNav(GLOBAL_ACTION_RECENTS, "الأخيرة"))

                norm == "الاشعارات" || norm == "افتح الاشعارات" ->
                    steps.add(AgentStep.GlobalNav(GLOBAL_ACTION_NOTIFICATIONS, "الإشعارات"))

                norm.contains("انزل") || norm.contains("اسحب لتحت") || norm == "تحت" ->
                    steps.add(AgentStep.Swipe("down"))

                norm.contains("اطلع") || norm.contains("اسحب لفوق") || norm == "فوق" ->
                    steps.add(AgentStep.Swipe("up"))

                norm.contains("اسحب يمين") || norm == "يمين" ->
                    steps.add(AgentStep.Swipe("right"))

                norm.contains("اسحب يسار") || norm == "يسار" ->
                    steps.add(AgentStep.Swipe("left"))

                else -> {
                    val step = parseSingleClause(clause, norm, bypassRisk)
                    if (step != null) steps.add(step)
                }
            }
        }
        return steps
    }

    private fun splitClauses(input: String): List<String> {
        val markers = listOf(
            " وبعدين ", " بعدين ", " ثم ", " وبعدها ",
            " وابحث عن ", " وابحث ", " واكتب له ", " واكتب لها ", " واكتب ",
            " وادخل على ", " وادخل لي على ", " وادخل ",
            " ورد على ", " وافتح ", " واضغط على ", " واضغط ", " وارسل "
        )

        var working = input
        for (m in markers) {
            val replacement = if (m.trim().startsWith("و") &&
                !m.contains("بعدين") && !m.contains("بعدها")
            ) {
                " ||| " + m.trim().substring(1) + " "
            } else {
                " ||| "
            }
            working = working.replace(m, replacement)
        }
        return working.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseSingleClause(clause: String, norm: String, bypassRisk: Boolean): AgentStep? {
        // الدخول لقناة (مثلاً في يوتيوب أو تليجرام)
        val channelPrefixes = listOf(
            "ادخل لي على قناه ", "ادخل على قناه ", "افتح قناه ", "روح على قناه ", "قناه "
        )
        for (p in channelPrefixes) {
            if (norm.startsWith(p)) {
                val name = stripOriginalPrefix(clause, p)
                if (name.isNotEmpty()) return AgentStep.OpenChannel(name)
            }
        }

        // الرد على شخص أو فتح محادثته
        val replyPrefixes = listOf("رد على ", "كلم ", "راسل ", "افتح محادثه ")
        for (p in replyPrefixes) {
            if (norm.startsWith(p)) {
                val person = stripOriginalPrefix(clause, p)
                if (person.isNotEmpty()) return AgentStep.ReplyToPerson(person)
            }
        }

        // البحث
        val searchPrefixes = listOf("ابحث عن ", "بحث عن ", "ابحث ", "دور على ")
        for (p in searchPrefixes) {
            if (norm.startsWith(p)) {
                val q = stripOriginalPrefix(clause, p)
                if (q.isNotEmpty()) return AgentStep.Search(q)
            }
        }

        // الكتابة الحرفية أمام المستخدم مع فتح الكيبورد
        val writePrefixes = listOf("اكتب له رساله ", "اكتب لها رساله ", "اكتب رساله ", "اكتب له ", "اكتب لها ", "اكتب ", "سجل ")
        for (p in writePrefixes) {
            if (norm.startsWith(p)) {
                val text = stripOriginalPrefix(clause, p)
                if (text.isNotEmpty()) return AgentStep.TypeText(text, submit = false)
            }
        }

        // إرسال
        if (norm == "ارسل" || norm == "ارسلها" || norm == "ارسال" || norm == "ارسل الرساله") {
            return AgentStep.TapTarget("إرسال", bypassRisk = bypassRisk)
        }

        // فتح تطبيق أو الدخول لعنصر داخل الشاشة
        val openPrefixes = listOf("افتح لي ", "افتح ", "شغل ", "ادخل لي على ", "ادخل على ", "ادخل ", "روح على ", "روح ")
        for (p in openPrefixes) {
            if (norm.startsWith(p)) {
                val target = stripOriginalPrefix(clause, p)
                if (target.isEmpty()) return null
                // إذا كان الاسم مطابقاً لتطبيق معروف أو مثبت نعامله كفتح تطبيق (بالنقر على أيقونته إن وُجدت)
                if (findPackageForApp(target) != null && !isLikelyInAppSection(target)) {
                    return AgentStep.OpenApp(target)
                }
                return AgentStep.TapTarget(target, bypassRisk = bypassRisk)
            }
        }

        // نقر صريح
        val clickPrefixes = listOf("اضغط على ", "اضغط ", "انقر على ", "انقر ", "دوس على ", "دوس ")
        for (p in clickPrefixes) {
            if (norm.startsWith(p)) {
                val target = stripOriginalPrefix(clause, p)
                if (target.isNotEmpty()) return AgentStep.TapTarget(target, bypassRisk = bypassRisk)
            }
        }

        // افتراضي ذكي: نقر على عنصر ظاهر أو فتح تطبيق
        return if (findPackageForApp(clause) != null) {
            AgentStep.OpenApp(clause)
        } else {
            AgentStep.TapTarget(clause, bypassRisk = bypassRisk)
        }
    }

    private fun isLikelyInAppSection(target: String): Boolean {
        val n = normalizeArabic(target)
        return uiSynonyms.keys.any { n.contains(it) }
    }

    private fun stripOriginalPrefix(original: String, normalizedPrefix: String): String {
        val wordsToDrop = normalizedPrefix.trim().split(" ").size
        val parts = original.trim().split(Regex("\\s+"))
        return if (parts.size > wordsToDrop) {
            parts.drop(wordsToDrop).joinToString(" ").trim()
        } else {
            ""
        }
    }

    private fun startQueueExecution() {
        VyronEventBus.setExecuting(true)
        runNextStep()
    }

    private fun finishQueueExecution() {
        VyronCursorOverlay.scheduleHide(1500L)
        mainHandler.postDelayed({
            VyronEventBus.setExecuting(false)
        }, 600L)
    }

    private fun runNextStep() {
        if (stepQueue.isEmpty()) {
            finishQueueExecution()
            return
        }
        val step = stepQueue.removeFirst()

        when (step) {
            is AgentStep.Wait -> {
                mainHandler.postDelayed({ runNextStep() }, step.ms)
            }
            is AgentStep.GlobalNav -> {
                VyronCursorOverlay.showStatus(this, step.label)
                performGlobalAction(step.action)
                report("نفّذت: ${step.label}", step.label)
                mainHandler.postDelayed({ runNextStep() }, 650L)
            }
            is AgentStep.Swipe -> {
                performVisualSwipe(step.direction) {
                    mainHandler.postDelayed({ runNextStep() }, 550L)
                }
            }
            is AgentStep.OpenApp -> {
                openAppVisually(step.appName) {
                    mainHandler.postDelayed({ runNextStep() }, 1100L)
                }
            }
            is AgentStep.TapTarget -> {
                tapElementVisually(step.target, step.bypassRisk) {
                    mainHandler.postDelayed({ runNextStep() }, 700L)
                }
            }
            is AgentStep.ReplyToPerson -> {
                openPersonConversationVisually(step.personName) {
                    mainHandler.postDelayed({ runNextStep() }, 850L)
                }
            }
            is AgentStep.Search -> {
                performVisualSearch(step.query) {
                    mainHandler.postDelayed({ runNextStep() }, 1200L)
                }
            }
            is AgentStep.OpenChannel -> {
                // خطوة مركّبة: ابحث عن اسم القناة ثم انتظر النتائج واضغط عليها بالمؤشر
                performVisualSearch(step.channelName) {
                    VyronCursorOverlay.showStatus(this, "أبحث عن قناة ${step.channelName}...")
                    mainHandler.postDelayed({
                        tapSearchResultVisually(step.channelName) {
                            mainHandler.postDelayed({ runNextStep() }, 900L)
                        }
                    }, 1800L)
                }
            }
            is AgentStep.TypeText -> {
                typeVisuallyWithKeyboard(step.text, step.submit) {
                    mainHandler.postDelayed({ runNextStep() }, 500L)
                }
            }
        }
    }

    /** فتح التطبيق بالنقر على أيقونته إن كانت ظاهرة على الشاشة، وإلا تشغيله بحالة مؤشر واضحة */
    private fun openAppVisually(appName: String, onDone: () -> Unit) {
        val root = rootInActiveWindow
        val queries = buildExpandedQueries(appName)

        // أولاً: هل أيقونة التطبيق ظاهرة على الشاشة الحالية (الشاشة الرئيسية أو الدرج)؟
        if (root != null) {
            val iconNode = findBestNode(root, queries, excludeEditable = true)
            if (iconNode != null) {
                val rect = Rect()
                iconNode.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    VyronCursorOverlay.moveAndTap(
                        context = this,
                        x = rect.exactCenterX(),
                        y = rect.exactCenterY(),
                        targetRect = rect,
                        label = "أفتح $appName"
                    ) {
                        dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                        report("فتحت $appName بالنقر على أيقونته", "فتحت $appName")
                        onDone()
                    }
                    return
                }
            }
        }

        // ثانياً: لم تكن الأيقونة ظاهرة، نفتح التطبيق مع إظهار المؤشر وهو يستعد للتفاعل داخله
        val pkg = findPackageForApp(appName)
        if (pkg != null) {
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                VyronCursorOverlay.showStatus(this, "أفتح $appName...")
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

    /** البحث التفاعلي: المؤشر يضغط أيقونة البحث ← يضغط الخانة لفتح الكيبورد ← يكتب حرفاً بحرف ← ينفذ البحث */
    private fun performVisualSearch(query: String, onDone: () -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }

        // إذا كانت خانة الكتابة مفتوحة وظاهرة بالفعل
        val editable = findEditableNode(root)
        if (editable != null) {
            typeVisuallyWithKeyboard(query, submit = true, onDone = onDone)
            return
        }

        // البحث عن أيقونة البحث والضغط عليها فعلياً بالمؤشر
        val searchNode = findBestNode(root, listOf("بحث", "ابحث", "search", "اكتشف"), excludeEditable = false)
        if (searchNode != null) {
            val rect = Rect()
            searchNode.getBoundsInScreen(rect)
            VyronCursorOverlay.moveAndTap(
                context = this,
                x = rect.exactCenterX(),
                y = rect.exactCenterY(),
                targetRect = rect,
                label = "أضغط البحث"
            ) {
                dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                mainHandler.postDelayed({
                    typeVisuallyWithKeyboard(query, submit = true, onDone = onDone)
                }, 750L)
            }
            return
        }

        report("لم أجد زر بحث على هذه الشاشة", "لا يوجد بحث")
        onDone()
    }

    /** الدخول إلى نتيجة البحث المطابقة (مثل قناة يوتيوب أو حساب تيك توك) مع تجاهل خانة البحث نفسها */
    private fun tapSearchResultVisually(targetName: String, onDone: () -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }
        val queries = listOf(normalizeArabic(targetName), targetName.lowercase(Locale.ROOT))
        val resultNode = findBestNode(root, queries, excludeEditable = true)
        if (resultNode != null) {
            val rect = Rect()
            resultNode.getBoundsInScreen(rect)
            VyronCursorOverlay.moveAndTap(
                context = this,
                x = rect.exactCenterX(),
                y = rect.exactCenterY(),
                targetRect = rect,
                label = "أدخل على $targetName"
            ) {
                dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                report("دخلت على $targetName", "دخلت على $targetName")
                onDone()
            }
        } else {
            report("لم أجد نتيجة مطابقة لـ «$targetName»", "لم أجدها")
            onDone()
        }
    }

    /** إيجاد شخص في قائمة المحادثات والضغط عليه بالمؤشر (أو البحث عنه إن لم يظهر) */
    private fun openPersonConversationVisually(personName: String, onDone: () -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }
        val node = findBestNode(root, listOf(normalizeArabic(personName), personName), excludeEditable = true)
        if (node != null) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            VyronCursorOverlay.moveAndTap(
                context = this,
                x = rect.exactCenterX(),
                y = rect.exactCenterY(),
                targetRect = rect,
                label = "أفتح محادثة $personName"
            ) {
                dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
                report("فتحت محادثة $personName", "فتحت المحادثة")
                onDone()
            }
        } else {
            // إن لم يظهر الشخص، نبحث عنه ثم نضغط عليه
            performVisualSearch(personName) {
                mainHandler.postDelayed({
                    tapSearchResultVisually(personName, onDone)
                }, 1300L)
            }
        }
    }

    /** الكتابة البشرية: المؤشر يضغط خانة الكتابة ليفتح الكيبورد فعلياً ثم يكتب حرفاً بحرف أمام عينك */
    private fun typeVisuallyWithKeyboard(text: String, submit: Boolean, onDone: () -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }
        val editable = findEditableNode(root)
        if (editable == null) {
            report("لم أجد خانة كتابة على الشاشة", "لا توجد خانة")
            onDone()
            return
        }

        val rect = Rect()
        editable.getBoundsInScreen(rect)

        // 1. تحريك المؤشر إلى خانة الكتابة والضغط عليها بلمسة حقيقية ليفتح الكيبورد
        VyronCursorOverlay.moveAndTap(
            context = this,
            x = rect.exactCenterX(),
            y = rect.exactCenterY(),
            targetRect = rect,
            label = "أفتح الكيبورد..."
        ) {
            dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

            // 2. انتظار فتح الكيبورد ثم البدء بالكتابة حرفاً بحرف بسرعة بشرية
            mainHandler.postDelayed({
                typeCharacterByCharacter(text, 1, submit, onDone)
            }, 420L)
        }
    }

    private fun typeCharacterByCharacter(
        fullText: String,
        charIndex: Int,
        submit: Boolean,
        onDone: () -> Unit
    ) {
        val root = rootInActiveWindow
        val field = root?.let { findEditableNode(it) }
        if (field == null) {
            onDone()
            return
        }

        val currentSlice = fullText.substring(0, charIndex.coerceAtMost(fullText.length))
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, currentSlice)
        }
        field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        VyronCursorOverlay.updateTypingLabel("يكتب: $currentSlice")

        if (charIndex < fullText.length) {
            // سرعة كتابة بشرية سلسة وسريعة (55ms لكل حرف)
            val stepIncrement = if (fullText.length > 28) 2 else 1
            mainHandler.postDelayed({
                typeCharacterByCharacter(fullText, charIndex + stepIncrement, submit, onDone)
            }, 55L)
        } else {
            report("كتبت: $fullText", if (submit) "أبحث الآن" else "تمت الكتابة")
            if (submit) {
                mainHandler.postDelayed({
                    var submitted = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        submitted = field.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                        )
                    }
                    if (!submitted) {
                        // الضغط على زر البحث في الكيبورد (أسفل اليمين) كخطة بديلة
                        val dm = resources.displayMetrics
                        val kbEnterX = dm.widthPixels * 0.90f
                        val kbEnterY = dm.heightPixels * 0.91f
                        VyronCursorOverlay.moveAndTap(
                            context = this,
                            x = kbEnterX,
                            y = kbEnterY,
                            targetRect = null,
                            label = "تنفيذ البحث"
                        ) {
                            dispatchPhysicalTap(kbEnterX, kbEnterY)
                            onDone()
                        }
                    } else {
                        onDone()
                    }
                }, 300L)
            } else {
                onDone()
            }
        }
    }

    /** النقر البشري على أي زر على الشاشة مع دعم درع الأمان بالحلقة الكهرمانية */
    private fun tapElementVisually(rawTarget: String, bypassRisk: Boolean, onDone: () -> Unit) {
        val root = rootInActiveWindow
        if (root == null) {
            onDone()
            return
        }

        val queries = buildExpandedQueries(rawTarget)
        val node = findBestNode(root, queries, excludeEditable = false)
        if (node == null) {
            report("لم أجد «$rawTarget» على الشاشة الحالية", "لم أجده")
            onDone()
            return
        }

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.isEmpty) {
            onDone()
            return
        }

        // فحص درع الأمان قبل الضغط على الأزرار الحساسة
        val normalizedTarget = normalizeArabic(rawTarget)
        val isSensitive = sensitiveKeywords.any { normalizedTarget.contains(normalizeArabic(it)) }
        if (VyronEventBus.riskGateEnabled && !bypassRisk && isSensitive) {
            VyronEventBus.pendingSensitiveTarget = rawTarget
            stepQueue.clear()
            VyronCursorOverlay.moveAndTap(
                context = this,
                x = rect.exactCenterX(),
                y = rect.exactCenterY(),
                targetRect = rect,
                label = "درع الأمان: قل (تأكيد) أو (إلغاء)",
                isRiskWarning = true
            ) {
                report("توقّفت قبل «$rawTarget» — قل (تأكيد) للاستمرار", "تأكيد $rawTarget؟")
                VyronEventBus.setExecuting(false)
            }
            return
        }

        VyronCursorOverlay.moveAndTap(
            context = this,
            x = rect.exactCenterX(),
            y = rect.exactCenterY(),
            targetRect = rect,
            label = "أضغط $rawTarget"
        ) {
            val tapped = dispatchPhysicalTap(rect.exactCenterX(), rect.exactCenterY())
            if (!tapped) {
                fallbackAccessibilityClick(node)
            }
            report("ضغطت على: $rawTarget", "ضغطت $rawTarget")
            onDone()
        }
    }

    private fun performVisualSwipe(direction: String, onDone: () -> Unit) {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()

        val (sx, sy, ex, ey, label) = when (direction) {
            "down" -> SwipeSpec(w * 0.5f, h * 0.72f, w * 0.5f, h * 0.26f, "أمرّر للأسفل")
            "up" -> SwipeSpec(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.74f, "أمرّر للأعلى")
            "right" -> SwipeSpec(w * 0.2f, h * 0.5f, w * 0.82f, h * 0.5f, "أسحب لليمين")
            else -> SwipeSpec(w * 0.82f, h * 0.5f, w * 0.2f, h * 0.5f, "أسحب لليسار")
        }

        VyronCursorOverlay.animateSwipe(this, sx, sy, ex, ey, label)
        val path = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 340L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        report(label, "")
        onDone()
    }

    private data class SwipeSpec(
        val sx: Float,
        val sy: Float,
        val ex: Float,
        val ey: Float,
        val label: String
    )

    private fun dispatchPhysicalTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 75L)
        return dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun fallbackAccessibilityClick(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable) return cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            cur = cur.parent
        }
        return false
    }

    private fun buildExpandedQueries(raw: String): List<String> {
        val norm = normalizeArabic(raw)
        val list = mutableListOf(norm, raw.lowercase(Locale.ROOT))
        uiSynonyms[norm]?.let { list.addAll(it) }
        appAliases[norm]?.let { list.addAll(it) }
        return list.distinct()
    }

    private fun findPackageForApp(rawQuery: String): String? {
        val query = normalizeArabic(rawQuery)
        if (query.isEmpty()) return null
        val aliasTerms = appAliases[query] ?: listOf(query, rawQuery.lowercase(Locale.ROOT))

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

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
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

    private fun findBestNode(
        root: AccessibilityNodeInfo,
        queries: List<String>,
        excludeEditable: Boolean
    ): AccessibilityNodeInfo? {
        var exactMatch: AccessibilityNodeInfo? = null
        var partialMatch: AccessibilityNodeInfo? = null
        val normQueries = queries.map { normalizeArabic(it) }.filter { it.isNotEmpty() }

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser && (!excludeEditable || !node.isEditable)) {
                val text = normalizeArabic(node.text?.toString() ?: "")
                val desc = normalizeArabic(node.contentDescription?.toString() ?: "")
                val rect = Rect()
                node.getBoundsInScreen(rect)

                if (!rect.isEmpty) {
                    if (normQueries.any { q -> text == q || desc == q }) {
                        exactMatch = node
                        break
                    }
                    if (partialMatch == null && normQueries.any { q ->
                            text.contains(q) || desc.contains(q)
                        }
                    ) {
                        partialMatch = node
                    }
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return exactMatch ?: partialMatch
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
