package com.vyron.vyron.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.vyron.vyron.grounding.DisplayGeometry
import java.util.Locale

data class PrunedNode(
    val index: Int,
    val className: String,
    val role: String,
    val text: String,
    val contentDescription: String,
    val hintText: String,
    val resourceId: String,
    val packageName: String,
    val bounds: Rect,
    val visibleBounds: Rect,
    val visibleRatio: Float,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isFocused: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isSelected: Boolean,
    val isScrollable: Boolean,
    val isEnabled: Boolean,
    val windowLayer: Int,
    val windowType: Int
) {
    val displayLabel: String
        get() = when {
            text.isNotEmpty() -> text
            contentDescription.isNotEmpty() -> contentDescription
            hintText.isNotEmpty() -> hintText
            resourceId.isNotEmpty() -> resourceId.substringAfterLast('/')
            else -> ""
        }

    fun compactDescriptor(): String {
        val stateFlags = buildString {
            if (isEditable) append("E")
            if (isClickable) append("C")
            if (isFocused) append("F")
            if (isChecked || isSelected) append("S")
            if (!isEnabled) append("D")
        }
        val lbl = displayLabel.replace("\n", " ").take(48)
        return "$role[$stateFlags]@(${visibleBounds.centerX()},${visibleBounds.centerY()}):$lbl"
    }
}

data class PrunedScreenTree(
    val foregroundPackage: String,
    val nodes: List<PrunedNode>,
    val editableNodes: List<PrunedNode>,
    val imeVisible: Boolean,
    val imeBounds: Rect?,
    val structuralFingerprintInput: String
)

object OcclusionPruner {

    private const val MIN_VISIBLE_RATIO = 0.30f
    private const val MAX_TRAVERSAL_DEPTH = 32
    private const val MAX_COLLECTED_NODES = 120
    private const val OWN_PACKAGE = "com.vyron.vyron"

    fun prune(service: AccessibilityService, geometry: DisplayGeometry): PrunedScreenTree {
        val screenRect = Rect(0, 0, geometry.screenWidth, geometry.screenHeight)
        val rawWindows = try {
            service.windows?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

        // ترتيب النوافذ تنازلياً حسب window.layer (الأعلى ظهوراً أولاً)
        val sortedWindows = rawWindows.sortedByDescending { it.layer }

        val occludingRegion = Region()
        val collected = mutableListOf<PrunedNode>()
        var foregroundPackage = ""
        var imeVisible = false
        var imeBounds: Rect? = null

        if (sortedWindows.isEmpty()) {
            // خطة بديلة فقط إذا لم يعد النظام قائمة النوافذ
            val fallbackRoot = try {
                service.rootInActiveWindow
            } catch (_: Exception) {
                null
            }
            if (fallbackRoot != null) {
                try {
                    foregroundPackage = fallbackRoot.packageName?.toString().orEmpty()
                    traverseAndPrune(
                        node = fallbackRoot,
                        depth = 0,
                        screenRect = screenRect,
                        occludingRegion = occludingRegion,
                        windowLayer = 0,
                        windowType = AccessibilityWindowInfo.TYPE_APPLICATION,
                        out = collected
                    )
                } finally {
                    safeRecycle(fallbackRoot)
                }
            }
        } else {
            for (win in sortedWindows) {
                val winType = win.type
                val winRect = Rect()
                win.getBoundsInScreen(winRect)
                if (!winRect.intersect(screenRect) || winRect.isEmpty) continue

                val root = try {
                    win.root
                } catch (_: Exception) {
                    null
                } ?: continue

                val rootPkg = root.packageName?.toString().orEmpty()

                try {
                    // تجاهل نوافذ ڤايرون العائمة بالكامل حتى لا تحجب التطبيقات أسفلها
                    if (rootPkg == OWN_PACKAGE &&
                        winType == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    ) {
                        continue
                    }

                    // التقاط نافذة لوحة المفاتيح (IME) وحجب المساحة أسفلها
                    if (winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        imeVisible = true
                        imeBounds = Rect(winRect)
                        occludingRegion.op(winRect, Region.Op.UNION)
                        continue
                    }

                    // تجاهل نوافذ SystemUI الشفافة التي لا تمثل شريطاً أو قائمة فعالة
                    if (winType == AccessibilityWindowInfo.TYPE_SYSTEM &&
                        rootPkg == "com.android.systemui" &&
                        winRect.height() <= geometry.statusBarTop + 12
                    ) {
                        occludingRegion.op(winRect, Region.Op.UNION)
                        continue
                    }

                    if (foregroundPackage.isEmpty() &&
                        winType == AccessibilityWindowInfo.TYPE_APPLICATION &&
                        rootPkg.isNotEmpty() &&
                        rootPkg != OWN_PACKAGE
                    ) {
                        foregroundPackage = rootPkg
                    }

                    // فحص العقد في هذه النافذة مقابل الـ occludingRegion التراكمية
                    traverseAndPrune(
                        node = root,
                        depth = 0,
                        screenRect = screenRect,
                        occludingRegion = occludingRegion,
                        windowLayer = win.layer,
                        windowType = winType,
                        out = collected
                    )

                    // طرح مساحة النافذة العلوية المعتمة (Dialogs, BottomSheets, Popups, Apps)
                    // من النوافذ السفلية في طبقات Z-Order الأدنى
                    if (isOpaqueOccludingWindow(winType, root, winRect, screenRect)) {
                        val opaqueRegion = computeWindowOpaqueRegion(root, winRect, screenRect)
                        occludingRegion.op(opaqueRegion, Region.Op.UNION)
                    }
                } finally {
                    safeRecycle(root)
                }
            }
        }

        val indexedNodes = collected.mapIndexed { idx, node -> node.copy(index = idx + 1) }
        val editables = indexedNodes.filter { it.isEditable && it.isEnabled }
        val fpBuilder = StringBuilder(1024)
        fpBuilder.append("pkg=").append(foregroundPackage)
            .append("|ime=").append(imeVisible)
            .append("|n=").append(indexedNodes.size).append('\n')
        for (n in indexedNodes) {
            fpBuilder.append(n.compactDescriptor()).append('\n')
        }

        return PrunedScreenTree(
            foregroundPackage = foregroundPackage,
            nodes = indexedNodes,
            editableNodes = editables,
            imeVisible = imeVisible,
            imeBounds = imeBounds,
            structuralFingerprintInput = fpBuilder.toString()
        )
    }

    private fun traverseAndPrune(
        node: AccessibilityNodeInfo,
        depth: Int,
        screenRect: Rect,
        occludingRegion: Region,
        windowLayer: Int,
        windowType: Int,
        out: MutableList<PrunedNode>
    ) {
        if (depth > MAX_TRAVERSAL_DEPTH || out.size >= MAX_COLLECTED_NODES) return

        val rawBounds = Rect()
        node.getBoundsInScreen(rawBounds)

        // استبعاد فوري لأي عقدة خارج حدود الشاشة أو بدون أبعاد حقيقية
        if (rawBounds.isEmpty || rawBounds.width() < 8 || rawBounds.height() < 8) {
            // قد تكون الحاوية بلا حدود أحياناً بينما أبناؤها مرئيون
            recurseChildren(node, depth, screenRect, occludingRegion, windowLayer, windowType, out)
            return
        }

        val originalArea = rawBounds.width().toLong() * rawBounds.height().toLong()
        val clipped = Rect(rawBounds)
        if (!clipped.intersect(screenRect) || clipped.isEmpty) return

        // طرح النوافذ العلوية المعتمة باستخدام Region.Op.DIFFERENCE
        val visibleRegion = Region(clipped)
        if (!occludingRegion.isEmpty) {
            visibleRegion.op(occludingRegion, Region.Op.DIFFERENCE)
        }

        val remainingArea = computeRegionArea(visibleRegion)
        val visibleRatio = if (originalArea > 0L) {
            (remainingArea.toDouble() / originalArea.toDouble()).toFloat()
        } else {
            0f
        }

        // قاعدة التقليم الصارمة: تجاهل أي عقدة مساحتها المرئية المتبقية < 30%
        if (visibleRatio < MIN_VISIBLE_RATIO) {
            // نتابع الأبناء فقط إذا كانت الحاوية كبيرة وقد يظهر جزء من أبنائها خارج المنطقة المحجوبة
            if (remainingArea > 0L) {
                recurseChildren(node, depth, screenRect, occludingRegion, windowLayer, windowType, out)
            }
            return
        }

        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val resId = node.viewIdResourceName.orEmpty()
        val cls = node.className?.toString().orEmpty()

        val isMeaningful = node.isEditable ||
            node.isClickable ||
            node.isCheckable ||
            node.isLongClickable ||
            text.isNotEmpty() ||
            desc.isNotEmpty() ||
            hint.isNotEmpty()

        if (isMeaningful && node.isVisibleToUser) {
            val visBounds = visibleRegion.bounds
            if (!visBounds.isEmpty) {
                out.add(
                    PrunedNode(
                        index = 0,
                        className = cls,
                        role = classifyRole(node, cls),
                        text = text,
                        contentDescription = desc,
                        hintText = hint,
                        resourceId = resId,
                        packageName = node.packageName?.toString().orEmpty(),
                        bounds = Rect(rawBounds),
                        visibleBounds = Rect(visBounds),
                        visibleRatio = visibleRatio,
                        isClickable = node.isClickable,
                        isEditable = node.isEditable,
                        isFocused = node.isFocused,
                        isCheckable = node.isCheckable,
                        isChecked = node.isChecked,
                        isSelected = node.isSelected,
                        isScrollable = node.isScrollable,
                        isEnabled = node.isEnabled,
                        windowLayer = windowLayer,
                        windowType = windowType
                    )
                )
            }
        }

        recurseChildren(node, depth, screenRect, occludingRegion, windowLayer, windowType, out)
    }

    private fun recurseChildren(
        node: AccessibilityNodeInfo,
        depth: Int,
        screenRect: Rect,
        occludingRegion: Region,
        windowLayer: Int,
        windowType: Int,
        out: MutableList<PrunedNode>
    ) {
        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_COLLECTED_NODES) break
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            } ?: continue
            try {
                traverseAndPrune(child, depth + 1, screenRect, occludingRegion, windowLayer, windowType, out)
            } finally {
                safeRecycle(child)
            }
        }
    }

    private fun computeRegionArea(region: Region): Long {
        if (region.isEmpty) return 0L
        var total = 0L
        val iterator = RegionIterator(region)
        val rect = Rect()
        while (iterator.next(rect)) {
            total += rect.width().toLong() * rect.height().toLong()
        }
        return total
    }

    private fun isOpaqueOccludingWindow(
        winType: Int,
        root: AccessibilityNodeInfo,
        winRect: Rect,
        screenRect: Rect
    ): Boolean {
        if (winType == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true
        if (winType == AccessibilityWindowInfo.TYPE_APPLICATION) {
            // أي نافذة تطبيق أو Dialog أو BottomSheet تمنع التفاعل مع الطبقات خلفها
            return root.childCount > 0 && !winRect.isEmpty
        }
        if (winType == AccessibilityWindowInfo.TYPE_SYSTEM) {
            // شريط إشعارات أو قائمة نظام مفتوحة تغطي جزءاً كبيراً من الشاشة
            return winRect.height() > screenRect.height() * 0.20f && root.childCount > 0
        }
        return false
    }

    private fun computeWindowOpaqueRegion(
        root: AccessibilityNodeInfo,
        winRect: Rect,
        screenRect: Rect
    ): Region {
        val clipped = Rect(winRect)
        clipped.intersect(screenRect)
        // نافذة Dialog أو BottomSheet بمساحة أصغر من كامل الشاشة تحجب مساحتها بالضبط
        // أما النافذة كاملة الشاشة (مثل Modal Dialog أو تطبيق كامل) فتحجب كامل الشاشة أسفلها
        val region = Region(clipped)
        val rootBounds = Rect()
        root.getBoundsInScreen(rootBounds)
        if (!rootBounds.isEmpty && rootBounds.intersect(screenRect)) {
            region.op(rootBounds, Region.Op.UNION)
        }
        return region
    }

    private fun classifyRole(node: AccessibilityNodeInfo, cls: String): String {
        val lower = cls.lowercase(Locale.ROOT)
        return when {
            node.isEditable || lower.contains("edittext") || lower.contains("autocompletetextview") -> "INPUT"
            lower.contains("switch") || lower.contains("togglebutton") -> "SWITCH"
            lower.contains("checkbox") || lower.contains("radiobutton") -> "CHECKBOX"
            lower.contains("tab") -> "TAB"
            lower.contains("button") || lower.contains("imagebutton") -> "BUTTON"
            lower.contains("recyclerview") || lower.contains("listview") -> "LIST"
            lower.contains("imageview") -> if (node.isClickable) "ICON_BTN" else "IMAGE"
            lower.contains("textview") -> if (node.isClickable) "TEXT_BTN" else "TEXT"
            node.isClickable -> "CLICKABLE"
            else -> "VIEW"
        }
    }

    fun safeRecycle(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                @Suppress("DEPRECATION")
                node.recycle()
            } catch (_: Exception) {
            }
        }
    }
}
