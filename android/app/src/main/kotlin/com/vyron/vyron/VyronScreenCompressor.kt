package com.vyron.vyron

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale
import kotlin.math.abs

data class CompressedNode(
    val id: Int,
    val type: String, // I = input, B = clickable button/card, B* = selected clickable
    val xPct: Int,
    val yPct: Int,
    val label: String,
    val rect: Rect,
    val isEditable: Boolean,
    val isClickable: Boolean
)

data class ScreenSnapshot(
    val packageName: String,
    val appShortName: String,
    val compactText: String,
    val signature: String,
    val nodes: Map<Int, CompressedNode>
)

object VyronScreenCompressor {

    private const val MAX_SOM_ELEMENTS = 40
    private const val MAX_LABEL_LEN = 58
    private const val MAX_DEPTH = 28

    /** استخراج العناصر الظاهرة القابلة للنقر والكتابة فقط مع استبعاد شريط الحالة وما خلف الكيبورد */
    fun capture(
        root: AccessibilityNodeInfo?,
        screenWidth: Int = 1080,
        screenHeight: Int = 2200,
        statusBarHeight: Int = 0,
        imeTop: Int = Int.MAX_VALUE
    ): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot("unknown", "unknown", "App:unknown\nEMPTY", "empty", emptyMap())
        }

        val pkg = root.packageName?.toString() ?: "unknown"
        val appShort = shortAppName(pkg)
        val safeW = screenWidth.coerceAtLeast(1)
        val safeH = screenHeight.coerceAtLeast(1)
        val visibleBottomLimit = imeTop.coerceAtMost(safeH)

        val interactive = mutableListOf<CompressedNode>()
        val seenCenters = mutableListOf<Pair<Int, Int>>()

        fun isDuplicateCenter(cx: Int, cy: Int): Boolean {
            for ((ex, ey) in seenCenters) {
                if (abs(cx - ex) < 26 && abs(cy - ey) < 26) return true
            }
            return false
        }

        fun directLabel(node: AccessibilityNodeInfo): String {
            val text = node.text?.toString()?.trim()?.replace("\n", " ") ?: ""
            val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ") ?: ""
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim()?.replace("\n", " ") ?: ""
            } else {
                ""
            }
            val resHint = extractResourceHint(node.viewIdResourceName)

            if (node.isEditable) {
                return when {
                    text.isNotEmpty() && hint.isNotEmpty() && text != hint -> "[$text] ($hint)"
                    text.isNotEmpty() -> "[$text]"
                    hint.isNotEmpty() -> hint
                    desc.isNotEmpty() -> desc
                    resHint.isNotEmpty() -> resHint
                    else -> "حقل كتابة"
                }
            }

            return when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                resHint.isNotEmpty() -> resHint
                else -> ""
            }
        }

        fun collectCardTexts(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
            if (depth > 5 || out.size >= 3) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (!child.isVisibleToUser) continue
                if (child.isClickable || child.isEditable) continue

                val t = child.text?.toString()?.trim()?.replace("\n", " ") ?: ""
                val d = child.contentDescription?.toString()?.trim()?.replace("\n", " ") ?: ""
                val piece = if (t.isNotEmpty()) t else d
                if (piece.isNotEmpty() && out.none { it.equals(piece, ignoreCase = true) }) {
                    out.add(piece.take(32))
                }
                if (out.size < 3) collectCardTexts(child, out, depth + 1)
            }
        }

        fun addCandidate(type: String, label: String, rect: Rect, isEdit: Boolean) {
            if (interactive.size >= MAX_SOM_ELEMENTS) return
            val clamped = Rect(
                rect.left.coerceIn(0, safeW),
                rect.top.coerceIn(0, safeH),
                rect.right.coerceIn(0, safeW),
                rect.bottom.coerceIn(0, safeH)
            )
            if (clamped.width() < 20 || clamped.height() < 20) return
            // استبعاد شريط الحالة العلوي والعناصر المغطاة بلوحة المفاتيح
            if (clamped.centerY() <= statusBarHeight + 4) return
            if (clamped.centerY() >= visibleBottomLimit - 6) return
            // تجاهل الحاويات الخلفية الضخمة التي تغطي معظم الشاشة
            if (!isEdit && clamped.width() > safeW * 0.94f && clamped.height() > safeH * 0.56f) return

            val cx = clamped.centerX()
            val cy = clamped.centerY()
            if (isDuplicateCenter(cx, cy)) return
            seenCenters.add(cx to cy)

            val clean = label.replace(Regex("\\s+"), " ").trim()
            val shortLabel = if (clean.length > MAX_LABEL_LEN) {
                clean.substring(0, MAX_LABEL_LEN).trim()
            } else {
                clean.ifEmpty { if (isEdit) "حقل كتابة" else "زر" }
            }

            val xPct = ((cx * 100f) / safeW).toInt().coerceIn(0, 100)
            val yPct = ((cy * 100f) / safeH).toInt().coerceIn(0, 100)

            interactive.add(
                CompressedNode(
                    id = 0,
                    type = type,
                    xPct = xPct,
                    yPct = yPct,
                    label = shortLabel,
                    rect = clamped,
                    isEditable = isEdit,
                    isClickable = true
                )
            )
        }

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > MAX_DEPTH || interactive.size >= MAX_SOM_ELEMENTS) return
            if (!node.isVisibleToUser) return

            val nodePkg = node.packageName?.toString() ?: ""
            if (nodePkg == "com.vyron.vyron") return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val onScreen = !rect.isEmpty &&
                rect.bottom > statusBarHeight &&
                rect.top < visibleBottomLimit &&
                rect.right > 0 &&
                rect.left < safeW
            if (!onScreen) return

            if (node.isEditable) {
                addCandidate("I", directLabel(node), rect, isEdit = true)
                return
            }

            if (node.isClickable || node.isCheckable) {
                val own = directLabel(node)
                val aggregated = mutableListOf<String>()
                if (own.isNotEmpty()) aggregated.add(own)
                collectCardTexts(node, aggregated, 0)

                val fullLabel = aggregated.joinToString(" · ")
                val isReasonableIconButton = rect.width() <= safeW * 0.30f && rect.height() <= safeH * 0.14f
                if (fullLabel.isNotEmpty() || isReasonableIconButton) {
                    val tag = if (node.isSelected || node.isChecked) "B*" else "B"
                    addCandidate(tag, fullLabel, rect, isEdit = false)
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { walk(it, depth + 1) }
            }
        }

        walk(root, 0)

        val sorted = interactive.sortedWith(compareBy({ it.rect.top / 40 }, { it.rect.left }))
        val map = LinkedHashMap<Int, CompressedNode>(sorted.size)
        val sb = StringBuilder(720)
        val sigBuilder = StringBuilder(256)
        sb.append("App:").append(appShort).append('\n')
        sigBuilder.append(pkg).append('#')

        var nextId = 1
        for (raw in sorted) {
            val numbered = raw.copy(id = nextId++)
            map[numbered.id] = numbered
            sb.append(numbered.id)
                .append('|')
                .append(numbered.type)
                .append('|')
                .append(numbered.label)
                .append('\n')

            if (numbered.id <= 16) {
                sigBuilder.append(numbered.type)
                    .append(':')
                    .append(numbered.label.take(14))
                    .append('@')
                    .append(numbered.yPct / 5)
                    .append(';')
            }
        }

        return ScreenSnapshot(
            packageName = pkg,
            appShortName = appShort,
            compactText = sb.toString().trim(),
            signature = sigBuilder.toString(),
            nodes = map
        )
    }

    /** رسم أرقام Set-of-Mark بدقة فوق نسخة لقطة الشاشة ليختار Gemini الرقم الدقيق بدون تخمين */
    fun drawSetOfMarks(
        mutableBitmap: Bitmap,
        nodes: Map<Int, CompressedNode>,
        screenWidth: Int,
        screenHeight: Int
    ) {
        if (nodes.isEmpty()) return
        val canvas = Canvas(mutableBitmap)
        val sx = mutableBitmap.width.toFloat() / screenWidth.coerceAtLeast(1).toFloat()
        val sy = mutableBitmap.height.toFloat() / screenHeight.coerceAtLeast(1).toFloat()

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.8f
        }
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 1.2f
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        val bmpW = mutableBitmap.width.toFloat()
        val bmpH = mutableBitmap.height.toFloat()

        for ((id, node) in nodes) {
            val left = (node.rect.left * sx).coerceIn(1f, bmpW - 2f)
            val top = (node.rect.top * sy).coerceIn(1f, bmpH - 2f)
            val right = (node.rect.right * sx).coerceIn(left + 4f, bmpW - 1f)
            val bottom = (node.rect.bottom * sy).coerceIn(top + 4f, bmpH - 1f)

            val color = if (node.isEditable) Color.parseColor("#059669") else Color.parseColor("#DC2626")
            boxPaint.color = Color.argb(180, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawRoundRect(RectF(left, top, right, bottom), 5f, 5f, boxPaint)

            val label = id.toString()
            val badgeW = maxOf(20f, textPaint.measureText(label) + 10f)
            val badgeH = 19f
            val bx = left.coerceIn(1f, (bmpW - badgeW - 1f).coerceAtLeast(1f))
            val by = top.coerceIn(1f, (bmpH - badgeH - 1f).coerceAtLeast(1f))
            val badgeRect = RectF(bx, by, bx + badgeW, by + badgeH)

            badgeBgPaint.color = color
            canvas.drawRoundRect(badgeRect, 5f, 5f, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, 5f, 5f, badgeBorderPaint)

            val textY = badgeRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, badgeRect.centerX(), textY, textPaint)
        }
    }

    private fun extractResourceHint(resId: String?): String {
        if (resId.isNullOrBlank()) return ""
        val part = resId.substringAfterLast('/', "").trim()
        if (part.length < 3 || part.all { it.isDigit() }) return ""
        val lower = part.lowercase(Locale.ROOT)
        return when {
            lower.contains("fullscreen") -> "تكبير الشاشة"
            lower.contains("player_view") || lower.contains("watch_player") -> "مشغل الفيديو"
            lower.contains("search_edit") || lower.contains("url_bar") || lower.contains("search_box") -> "خانة البحث"
            lower.contains("search") -> "بحث"
            lower.contains("clear") || lower.contains("close") -> "إغلاق"
            lower.contains("comment") -> "تعليقات"
            lower.contains("digg") || lower.contains("like") -> "إعجاب"
            lower.contains("share") -> "مشاركة"
            lower.contains("send") || lower.contains("post") -> "إرسال"
            lower.contains("inbox") || lower.contains("message") -> "الرسائل"
            lower.contains("profile") -> "الملف الشخصي"
            lower.contains("follow") || lower.contains("subscribe") -> "اشتراك"
            lower.contains("dialpad") -> "لوحة الأرقام"
            lower.contains("call_button") || lower.contains("dial_button") -> "اتصال"
            lower.contains("entry") -> "حقل كتابة"
            else -> ""
        }
    }

    private fun shortAppName(pkg: String): String {
        val lower = pkg.lowercase(Locale.ROOT)
        return when {
            lower.contains("musically") || lower.contains("trill") || lower.contains("tiktok") -> "tiktok"
            lower.contains("chrome") -> "chrome"
            lower.contains("youtube") -> "youtube"
            lower.contains("whatsapp") -> "whatsapp"
            lower.contains("instagram") -> "instagram"
            lower.contains("telegram") -> "telegram"
            lower.contains("dialer") || lower.contains("telecom") || lower.contains("incallui") -> "phone"
            lower.contains("contacts") -> "contacts"
            lower.contains("settings") -> "settings"
            lower.contains("finder") -> "samsung_finder"
            lower.contains("launcher") || lower.contains("trebuchet") -> "home_launcher"
            else -> pkg.substringAfterLast('.')
        }
    }
}
