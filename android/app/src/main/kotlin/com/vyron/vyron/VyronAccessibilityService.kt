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

    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val sensitiveKeywords = listOf(
        "إرسال", "ارسال", "حذف", "مسح", "إزالة", "ازالة",
        "دفع", "شراء", "تأكيد الطلب", "اتصال", "مكالمة", "نشر",
        "send", "delete", "remove", "pay", "buy", "call", "post"
    )

    private val appAliases = mapOf(
        "واتساب" to listOf("whatsapp", "واتس"),
        "واتس" to listOf("whatsapp", "واتس"),
        "يوتيوب" to listOf("youtube", "يوتيوب"),
        "تليجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "تلجرام" to listOf("telegram", "تليجرام", "تيليجرام"),
        "انستقرام" to listOf("instagram", "انستا"),
        "انستا" to listOf("instagram", "انستا"),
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
        "تيك توك" to listOf("tiktok", "تيك توك"),
        "سناب" to listOf("snapchat", "سناب"),
        "فيسبوك" to listOf("facebook", "فيسبوك"),
        "المتجر" to listOf("play store", "vending", "متجر")
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        tts = TextToSpeech(this, this)
        VyronEventBus.emit("status", "محرك التحكم متصل وجاهز")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("ar"))
            ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                res != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // المراقبة النشطة تُستخدم لحظة تنفيذ الأمر للحفاظ على البطارية والسرعة
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        instance = null
        super.onDestroy()
    }

    private fun speakBrief(text: String) {
        if (VyronEventBus.whisperModeEnabled && ttsReady) {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vyron_tts")
        }
    }

    fun executeCommand(rawCommand: String, bypassRisk: Boolean = false) {
        val cmd = normalizeArabic(rawCommand.trim())
        if (cmd.isEmpty()) return

        // معالجة تأكيد أو إلغاء درع الأمان
        if (VyronEventBus.pendingSensitiveCommand != null) {
            when {
                cmd == "تاكيد" || cmd == "نعم" || cmd == "تم" || cmd == "موافق" || cmd == "نفذ" -> {
                    val pending = VyronEventBus.pendingSensitiveCommand
                    VyronEventBus.pendingSensitiveCommand = null
                    if (pending != null) {
                        executeCommand(pending, bypassRisk = true)
                    }
                    return
                }
                cmd == "الغاء" || cmd == "لا" || cmd == "توقف" -> {
                    VyronEventBus.pendingSensitiveCommand = null
                    report("تم إلغاء الإجراء الحساس", "تم الإلغاء")
                    return
                }
            }
        }

        // دعم الأوامر المركّبة مثل: "افتح يوتيوب وابحث عن الهلال"
        val compoundSplit = splitCompoundCommand(rawCommand.trim())
        if (compoundSplit != null) {
            executeCommand(compoundSplit.first, bypassRisk)
            mainHandler.postDelayed({
                executeCommand(compoundSplit.second, bypassRisk)
            }, 1500L)
            return
        }

        // أوامر التنقل في النظام
        when {
            cmd == "رجوع" || cmd == "ارجع" || cmd == "العوده" -> {
                performGlobalAction(GLOBAL_ACTION_BACK)
                report("تم الرجوع", "رجوع")
                return
            }
            cmd == "الرئيسيه" || cmd == "الهوم" || cmd == "الشاشه الرئيسيه" -> {
                performGlobalAction(GLOBAL_ACTION_HOME)
                report("العودة للشاشة الرئيسية", "الرئيسية")
                return
            }
            cmd == "التطبيقات الاخيره" || cmd == "الاخيره" -> {
                performGlobalAction(GLOBAL_ACTION_RECENTS)
                report("عرض التطبيقات الأخيرة", "الأخيرة")
                return
            }
            cmd == "الاشعارات" || cmd == "افتح الاشعارات" -> {
                performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                report("فتح الإشعارات", "الإشعارات")
                return
            }
            cmd.contains("انزل") || cmd.contains("اسحب لتحت") || cmd == "تحت" -> {
                performSwipe(up = true)
                report("التمرير للأسفل", "للأسفل")
                return
            }
            cmd.contains("اطلع") || cmd.contains("اسحب لفوق") || cmd == "فوق" -> {
                performSwipe(up = false)
                report("التمرير للأعلى", "للأعلى")
                return
            }
        }

        // أمر فتح تطبيق
        val openPrefixes = listOf("افتح ", "شغل ", "ادخل على ", "ادخل ")
        for (prefix in openPrefixes) {
            if (cmd.startsWith(prefix)) {
                val appQuery = rawCommand.trim().substring(prefix.length).trim()
                if (openAppByName(appQuery)) {
                    report("تم فتح $appQuery", "فتحت $appQuery")
                    return
                }
                // إذا لم يكن تطبيقاً، جرّب النقر عليه كعنصر داخل الشاشة
                if (clickNodeByText(appQuery, bypassRisk)) return
                report("لم أجد تطبيق أو زر باسم «$appQuery»", "لم أجده")
                return
            }
        }

        // أمر البحث
        val searchPrefixes = listOf("ابحث عن ", "بحث عن ", "ابحث ", "دور على ")
        for (prefix in searchPrefixes) {
            if (cmd.startsWith(prefix)) {
                val query = rawCommand.trim().substring(prefix.length).trim()
                performSearch(query)
                return
            }
        }

        // أمر الكتابة
        val typePrefixes = listOf("اكتب ", "سجل ", "ادخل نص ")
        for (prefix in typePrefixes) {
            if (cmd.startsWith(prefix)) {
                val text = rawCommand.trim().substring(prefix.length).trim()
                if (typeTextInActiveField(text, submit = false)) {
                    report("تمت كتابة: $text", "كتبت النص")
                } else {
                    report("لم أجد خانة كتابة نشطة على الشاشة", "لا توجد خانة")
                }
                return
            }
        }

        // أمر النقر الصريح
        val clickPrefixes = listOf("اضغط على ", "اضغط ", "انقر على ", "انقر ", "دوس على ", "دوس ")
        for (prefix in clickPrefixes) {
            if (cmd.startsWith(prefix)) {
                val target = rawCommand.trim().substring(prefix.length).trim()
                if (!clickNodeByText(target, bypassRisk)) {
                    report("لم أجد العنصر «$target» على الشاشة", "لم أجد الزر")
                }
                return
            }
        }

        // محاولة ذكية مباشرة: النقر على نص مطابق على الشاشة أو فتح تطبيق بنفس الاسم
        if (clickNodeByText(rawCommand.trim(), bypassRisk)) return
        if (openAppByName(rawCommand.trim())) {
            report("تم فتح ${rawCommand.trim()}", "فتحت ${rawCommand.trim()}")
            return
        }

        report("لم أفهم الأمر: «${rawCommand.trim()}»", "أعد المحاولة")
    }

    private fun splitCompoundCommand(input: String): Pair<String, String>? {
        val separators = listOf(" وابحث عن ", " وابحث ", " واكتب ", " واضغط على ", " واضغط ")
        for (sep in separators) {
            val idx = input.indexOf(sep)
            if (idx > 2) {
                val first = input.substring(0, idx).trim()
                val second = input.substring(idx + 2).trim() // يزيل المسافة وحرف الواو
                return Pair(first, second)
            }
        }
        return null
    }

    private fun openAppByName(rawQuery: String): Boolean {
        val query = normalizeArabic(rawQuery)
        if (query.isEmpty()) return false

        val aliasTerms = appAliases[query] ?: listOf(query, rawQuery.lowercase(Locale.ROOT))

        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)

        var bestPackage: String? = null
        for (info in apps) {
            val label = normalizeArabic(info.loadLabel(pm).toString())
            val pkg = info.activityInfo.packageName.lowercase(Locale.ROOT)
            if (label == query || aliasTerms.any { term ->
                    val normTerm = normalizeArabic(term)
                    label.contains(normTerm) || pkg.contains(normTerm)
                }
            ) {
                bestPackage = info.activityInfo.packageName
                break
            }
        }

        if (bestPackage != null) {
            val launch = pm.getLaunchIntentForPackage(bestPackage) ?: return false
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launch)
            return true
        }
        return false
    }

    private fun performSearch(query: String) {
        if (query.isEmpty()) return
        if (typeTextInActiveField(query, submit = true)) {
            report("جاري البحث عن: $query", "أبحث عن $query")
            return
        }

        // محاولة الضغط على أيقونة البحث أولاً ثم الكتابة
        val searchWords = listOf("بحث", "ابحث", "search")
        val root = rootInActiveWindow
        if (root != null) {
            val searchNode = findNodeMatchingAny(root, searchWords)
            if (searchNode != null) {
                triggerNodeClick(searchNode)
                mainHandler.postDelayed({
                    if (typeTextInActiveField(query, submit = true)) {
                        report("جاري البحث عن: $query", "أبحث الآن")
                    } else {
                        report("فتحت البحث، أعد قول النص للكتابة", "فتحت البحث")
                    }
                }, 650L)
                return
            }
        }
        report("لم أجد خانة بحث على هذه الشاشة", "لا يوجد بحث")
    }

    private fun typeTextInActiveField(text: String, submit: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = findEditableNode(root) ?: return false

        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val typed = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (typed && submit) {
            mainHandler.postDelayed({
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }, 250L)
        }
        return typed
    }

    private fun clickNodeByText(rawTarget: String, bypassRisk: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val normalized = normalizeArabic(rawTarget)
        if (normalized.isEmpty()) return false

        // فحص درع الأمان قبل النقر على الأزرار الحساسة
        if (VyronEventBus.riskGateEnabled && !bypassRisk) {
            val isSensitive = sensitiveKeywords.any { kw ->
                normalized.contains(normalizeArabic(kw))
            }
            if (isSensitive) {
                VyronEventBus.pendingSensitiveCommand = "اضغط $rawTarget"
                report(
                    "درع الأمان: هل تؤكد الضغط على «$rawTarget»؟ افتح الشريط وقل (تأكيد)",
                    "تأكيد $rawTarget؟"
                )
                return true
            }
        }

        val node = findNodeMatchingAny(root, listOf(normalized, rawTarget.lowercase(Locale.ROOT)))
            ?: return false

        val clicked = triggerNodeClick(node)
        if (clicked) {
            report("تم الضغط على: $rawTarget", "ضغطت $rawTarget")
        }
        return clicked
    }

    private fun triggerNodeClick(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
            return dispatchTap(rect.exactCenterX(), rect.exactCenterY())
        }
        return false
    }

    private fun dispatchTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 80L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun performSwipe(up: Boolean) {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val startY = if (up) dm.heightPixels * 0.72f else dm.heightPixels * 0.28f
        val endY = if (up) dm.heightPixels * 0.25f else dm.heightPixels * 0.75f
        val path = Path().apply {
            moveTo(cx, startY)
            lineTo(cx, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 320L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun findEditableNode(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused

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

    private fun findNodeMatchingAny(
        root: AccessibilityNodeInfo,
        queries: List<String>
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isVisibleToUser) {
                val text = normalizeArabic(node.text?.toString() ?: "")
                val desc = normalizeArabic(node.contentDescription?.toString() ?: "")
                if (queries.any { q ->
                        val nq = normalizeArabic(q)
                        nq.isNotEmpty() && (text.contains(nq) || desc.contains(nq))
                    }
                ) {
                    return node
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun normalizeArabic(input: String): String {
        return input
            .lowercase(Locale.ROOT)
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")
            .replace(Regex("[\\u064B-\\u065F]"), "")
            .trim()
    }

    private fun report(logMessage: String, spokenBrief: String) {
        VyronEventBus.emit("action", logMessage)
        speakBrief(spokenBrief)
    }
}
