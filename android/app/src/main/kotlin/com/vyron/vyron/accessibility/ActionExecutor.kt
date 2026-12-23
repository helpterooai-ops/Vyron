package com.vyron.vyron.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume

data class TextInputResult(
    val success: Boolean,
    val methodUsed: String // SET_TEXT | CLIPBOARD_PASTE | FAILED
)

class ActionExecutor(
    private val service: AccessibilityService,
    private val setAppOverlaysHidden: (Boolean) -> Unit
) {
    companion object {
        const val OVERLAY_HIDE_SETTLE_MS = 50L
    }

    /**
     * بروتوكول عزل الـ Overlay قبل أي إيماءة أو لقطة شاشة:
     * يخفي المؤشر والزر العائم قبل 50ms ثم يعيدهما في finally حتى عند الإلغاء.
     */
    suspend fun <T> withOverlaysHidden(block: suspend () -> T): T {
        withContext(Dispatchers.Main.immediate) {
            VyronCursorOverlay.setHiddenImmediate(true)
            setAppOverlaysHidden(true)
        }
        delay(OVERLAY_HIDE_SETTLE_MS)
        return try {
            block()
        } finally {
            withContext(Dispatchers.Main.immediate) {
                VyronCursorOverlay.setHiddenImmediate(false)
                setAppOverlaysHidden(false)
            }
        }
    }

    suspend fun tap(x: Float, y: Float, showCursor: Boolean = true): Boolean {
        if (showCursor) {
            VyronCursorOverlay.glideToPoint(service, x, y, isRiskWarning = false)
        }
        return withOverlaysHidden {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
            dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
        }
    }

    suspend fun doubleTap(x: Float, y: Float): Boolean {
        VyronCursorOverlay.glideToPoint(service, x, y, isRiskWarning = false)
        return withOverlaysHidden {
            val p1 = Path().apply { moveTo(x, y) }
            val s1 = GestureDescription.StrokeDescription(p1, 0L, 55L)
            val ok1 = dispatchGestureSuspend(GestureDescription.Builder().addStroke(s1).build())
            delay(85L)
            val p2 = Path().apply { moveTo(x, y) }
            val s2 = GestureDescription.StrokeDescription(p2, 0L, 55L)
            val ok2 = dispatchGestureSuspend(GestureDescription.Builder().addStroke(s2).build())
            ok1 && ok2
        }
    }

    suspend fun longPress(x: Float, y: Float, durationMs: Long = 650L): Boolean {
        VyronCursorOverlay.glideToPoint(service, x, y, isRiskWarning = false)
        return withOverlaysHidden {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(450L, 1500L))
            dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
        }
    }

    suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L
    ): Boolean {
        VyronCursorOverlay.showSwipePreview(service, startX, startY, endX, endY)
        return withOverlaysHidden {
            val path = Path().apply {
                moveTo(startX, startY)
                lineTo(endX, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(150L, 800L))
            dispatchGestureSuspend(GestureDescription.Builder().addStroke(stroke).build())
        }
    }

    fun performBack(): Boolean = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)

    fun performHome(): Boolean = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

    fun performRecents(): Boolean = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)

    fun performNotifications(): Boolean = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)

    /** فتح تطبيق مثبت بالاسم أو الحزمة بطريقة عامة وموثوقة */
    fun launchInstalledApp(query: String): Boolean {
        val target = normalizeArabic(query)
        if (target.isEmpty()) return false

        val pm = service.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(launcherIntent, 0)

        var bestPkg: String? = null
        for (info in apps) {
            val label = normalizeArabic(info.loadLabel(pm).toString())
            val pkg = info.activityInfo.packageName
            if (label == target || pkg.equals(query.trim(), ignoreCase = true)) {
                bestPkg = pkg
                break
            }
            if (bestPkg == null && (label.contains(target) || pkg.lowercase(Locale.ROOT).contains(target))) {
                bestPkg = pkg
            }
        }

        val resolvedPkg = bestPkg ?: return false
        val intent = pm.getLaunchIntentForPackage(resolvedPkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            service.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * إدخال النص العربي/الإنجليزي بدون ADB Keyboard:
     * 1) نقر الحقل للتركيز عليه.
     * 2) محاولة ACTION_SET_TEXT والتحقق الفعلي من تغيّر النص.
     * 3) إذا فشل أو لم يتغير النص: خطة بديلة تلقائية عبر ClipboardManager + ACTION_PASTE
     *    مع حفظ محتوى الحافظة الأصلي للمستخدم واستعادته فوراً بعد اللصق.
     */
    suspend fun typeText(
        targetX: Float,
        targetY: Float,
        text: String,
        submit: Boolean = false
    ): TextInputResult {
        tap(targetX, targetY, showCursor = true)

        // انتظار تكيّفي قصير حتى يستقر التركيز على حقل الكتابة
        var editable: AccessibilityNodeInfo? = null
        for (attempt in 0 until 5) {
            delay(if (attempt == 0) 200L else 120L)
            editable = findTargetEditableNode(targetX.toInt(), targetY.toInt())
            if (editable != null) break
        }

        if (editable == null) {
            return TextInputResult(success = false, methodUsed = "FAILED")
        }

        try {
            if (!editable.isFocused) {
                editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                delay(80L)
            }

            // المسار الأول: ACTION_SET_TEXT
            val setArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setAccepted = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
            delay(160L)
            editable.refresh()

            val currentAfterSet = editable.text?.toString().orEmpty()
            val setVerified = setAccepted && textMatchesAfterInput(currentAfterSet, text)

            if (setVerified) {
                if (submit) submitImeEnter(editable)
                return TextInputResult(success = true, methodUsed = "SET_TEXT")
            }

            // المسار الثاني (Fallback): ClipboardManager + ACTION_PASTE مع حفظ واستعادة الحافظة
            val pasteSuccess = pasteViaClipboardWithRestore(editable, text)
            if (pasteSuccess) {
                if (submit) submitImeEnter(editable)
                return TextInputResult(success = true, methodUsed = "CLIPBOARD_PASTE")
            }

            return TextInputResult(success = false, methodUsed = "FAILED")
        } finally {
            OcclusionPruner.safeRecycle(editable)
        }
    }

    private suspend fun pasteViaClipboardWithRestore(
        editable: AccessibilityNodeInfo,
        text: String
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val savedClip = cloneClipData(cm.primaryClip)

        try {
            // تحديد النص القديم بالكامل لاستبداله عند اللصق إن وُجد
            val existingLen = editable.text?.length ?: 0
            if (existingLen > 0) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
                }
                editable.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                delay(60L)
            }

            cm.setPrimaryClip(ClipData.newPlainText("vyron_paste", text))
            delay(50L)

            val pasted = editable.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            delay(180L)
            editable.refresh()
            val afterPaste = editable.text?.toString().orEmpty()
            pasted || textMatchesAfterInput(afterPaste, text)
        } catch (_: Exception) {
            false
        } finally {
            // استعادة محتوى الحافظة الأصلي للمستخدم دائماً
            try {
                if (savedClip != null) {
                    cm.setPrimaryClip(savedClip)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun cloneClipData(clip: ClipData?): ClipData? {
        if (clip == null || clip.itemCount == 0) return null
        val mimeTypes = Array(clip.description.mimeTypeCount) { idx ->
            clip.description.getMimeType(idx)
        }
        val descCopy = ClipDescription(clip.description.label ?: "", mimeTypes)
        val first = clip.getItemAt(0)
        val cloned = ClipData(descCopy, ClipData.Item(first.text, first.htmlText, first.intent, first.uri))
        for (i in 1 until clip.itemCount) {
            val item = clip.getItemAt(i)
            cloned.addItem(ClipData.Item(item.text, item.htmlText, item.intent, item.uri))
        }
        return cloned
    }

    private suspend fun submitImeEnter(editable: AccessibilityNodeInfo) {
        delay(120L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
    }

    private fun textMatchesAfterInput(actual: String, expected: String): Boolean {
        if (expected.isEmpty()) return actual.isEmpty()
        val a = actual.trim()
        val e = expected.trim()
        return a == e || a.contains(e) || normalizeArabic(a) == normalizeArabic(e)
    }

    private fun findTargetEditableNode(targetX: Int, targetY: Int): AccessibilityNodeInfo? {
        val root = try {
            service.rootInActiveWindow
        } catch (_: Exception) {
            null
        } ?: return null

        try {
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null) {
                if (focused.isEditable && focused.isVisibleToUser) {
                    return focused
                }
                OcclusionPruner.safeRecycle(focused)
            }

            // البحث عن أصغر عقدة isEditable تحتوي نقطة النقر
            var best: AccessibilityNodeInfo? = null
            var bestArea = Long.MAX_VALUE
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(AccessibilityNodeInfo.obtain(root))

            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                var keepNode = false
                if (n.isEditable && n.isVisibleToUser && n.isEnabled) {
                    val r = Rect()
                    n.getBoundsInScreen(r)
                    if (r.contains(targetX, targetY)) {
                        val area = r.width().toLong() * r.height().toLong()
                        if (area < bestArea) {
                            OcclusionPruner.safeRecycle(best)
                            best = n
                            bestArea = area
                            keepNode = true
                        }
                    }
                }
                for (i in 0 until n.childCount) {
                    n.getChild(i)?.let { queue.add(it) }
                }
                if (!keepNode) OcclusionPruner.safeRecycle(n)
            }
            return best
        } finally {
            OcclusionPruner.safeRecycle(root)
        }
    }

    private suspend fun dispatchGestureSuspend(gesture: GestureDescription): Boolean =
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { cont ->
                val dispatched = service.dispatchGesture(
                    gesture,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!dispatched && cont.isActive) {
                    cont.resume(false)
                }
            }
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
}
