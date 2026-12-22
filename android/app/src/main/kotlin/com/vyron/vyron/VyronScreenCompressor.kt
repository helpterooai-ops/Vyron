package com.vyron.vyron

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

data class CompressedNode(
    val id: Int,
    val type: String, // I = input, B = clickable button/card, B* = selected clickable, T = header/context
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

    private const val MAX_INTERACTIVE = 46
    private const val MAX_TEXT_CONTEXT = 6
    private const val MAX_LABEL_LEN = 72
    private const val MAX_DEPTH = 28

    fun capture(
        root: AccessibilityNodeInfo?,
        screenWidth: Int = 1080,
        screenHeight: Int = 2200
    ): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot("unknown", "unknown", "App:unknown\nEMPTY", "empty", emptyMap())
        }

        val pkg = root.packageName?.toString() ?: "unknown"
        val appShort = shortAppName(pkg)
        val safeW = screenWidth.coerceAtLeast(1)
        val safeH = screenHeight.coerceAtLeast(1)

        val interactive = mutableListOf<CompressedNode>()
        val contextTexts = mutableListOf<CompressedNode>()
        val seenKeys = HashSet<String>()

        fun addNode(
            type: String,
            label: String,
            rect: Rect,
            isEdit: Boolean,
            isClick: Boolean,
            isContext: Boolean
        ) {
            val clean = label.replace(Regex("\\s+"), " ").trim()
            if (clean.isEmpty()) return
            val shortLabel = if (clean.length > MAX_LABEL_LEN) {
                clean.substring(0, MAX_LABEL_LEN).trim()
            } else {
                clean
            }

            val cx = rect.centerX().coerceIn(0, safeW)
            val cy = rect.centerY().coerceIn(0, safeH)
            val xPct = ((cx * 100f) / safeW).toInt().coerceIn(0, 100)
            val yPct = ((cy * 100f) / safeH).toInt().coerceIn(0, 100)

            val dedupKey = "${type}_${shortLabel}_${xPct / 4}_${yPct / 3}"
            if (!seenKeys.add(dedupKey)) return

            if (isContext) {
                if (contextTexts.size < MAX_TEXT_CONTEXT && shortLabel.length >= 2) {
                    contextTexts.add(
                        CompressedNode(0, "T", xPct, yPct, shortLabel, Rect(rect), false, false)
                    )
                }
            } else if (interactive.size < MAX_INTERACTIVE) {
                interactive.add(
                    CompressedNode(0, type, xPct, yPct, shortLabel, Rect(rect), isEdit, isClick)
                )
            }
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
                text.isNotEmpty() && desc.isNotEmpty() &&
                    !desc.contains(text, ignoreCase = true) &&
                    !text.contains(desc, ignoreCase = true) &&
                    text.length < 24 -> "$text ($desc)"
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                (node.isClickable || node.isCheckable) && resHint.isNotEmpty() -> resHint
                else -> ""
            }
        }

        /** تجميع النصوص غير القابلة للنقر داخل البطاقة القابلة للنقر (مثل عنوان فيديو + اسم قناة + وقت) */
        fun collectCardTexts(node: AccessibilityNodeInfo, out: MutableList<String>, depth: Int) {
            if (depth > 6 || out.size >= 3) return
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (!child.isVisibleToUser) continue
                if (child.isClickable || child.isEditable) continue

                val t = child.text?.toString()?.trim()?.replace("\n", " ") ?: ""
                val d = child.contentDescription?.toString()?.trim()?.replace("\n", " ") ?: ""
                val piece = when {
                    t.isNotEmpty() -> t
                    d.isNotEmpty() -> d
                    else -> ""
                }
                if (piece.isNotEmpty() && out.none { it.equals(piece, ignoreCase = true) }) {
                    out.add(piece.take(36))
                }
                if (out.size < 3) {
                    collectCardTexts(child, out, depth + 1)
                }
            }
        }

        fun walk(node: AccessibilityNodeInfo, depth: Int, insideClickableCard: Boolean) {
            if (depth > MAX_DEPTH) return
            if (interactive.size >= MAX_INTERACTIVE && contextTexts.size >= MAX_TEXT_CONTEXT) return
            if (!node.isVisibleToUser) return

            val nodePkg = node.packageName?.toString() ?: ""
            if (nodePkg == "com.vyron.vyron") return

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val onScreen = !rect.isEmpty &&
                rect.width() >= 14 &&
                rect.height() >= 14 &&
                rect.bottom > 0 &&
                rect.top < safeH &&
                rect.right > 0 &&
                rect.left < safeW

            if (!onScreen) return

            val isEdit = node.isEditable
            val isClick = node.isClickable || node.isCheckable

            if (isEdit) {
                val lbl = directLabel(node)
                addNode("I", lbl, rect, isEdit = true, isClick = true, isContext = false)
                return
            }

            if (isClick) {
                val own = directLabel(node)
                val aggregated = mutableListOf<String>()
                if (own.isNotEmpty()) aggregated.add(own)
                collectCardTexts(node, aggregated, 0)

                val fullLabel = aggregated.joinToString(" · ")
                // تجاهل الحاويات الضخمة الفارغة التي تغطي كامل الشاشة
                val coversWholeScreen = rect.width() > safeW * 0.94 && rect.height() > safeH * 0.82
                if (fullLabel.isNotEmpty() && !coversWholeScreen) {
                    val tag = if (node.isSelected || node.isChecked) "B*" else "B"
                    addNode(tag, fullLabel, rect, isEdit = false, isClick = true, isContext = false)
                } else if (coversWholeScreen) {
                    // قد يكون مشغّل فيديو بملء الشاشة
                    val hint = extractResourceHint(node.viewIdResourceName)
                    if (hint.isNotEmpty()) {
                        addNode("B", hint, rect, isEdit = false, isClick = true, isContext = false)
                    }
                }

                // متابعة العناصر الفرعية القابلة للنقر فقط (مثل زر الاشتراك أو القائمة داخل بطاقة القناة)
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    walk(child, depth + 1, insideClickableCard = true)
                }
                return
            }

            // نص غير قابل للنقر خارج البطاقات — يفيد كعنوان شاشة وسياق
            if (!insideClickableCard) {
                val txt = node.text?.toString()?.trim()?.replace("\n", " ") ?: ""
                if (txt.length in 2..48 && rect.top < safeH * 0.35f) {
                    addNode("T", txt, rect, isEdit = false, isClick = false, isContext = true)
                }
            }

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, depth + 1, insideClickableCard)
            }
        }

        walk(root, 0, insideClickableCard = false)

        // ترتيب العناصر بصرياً من الأعلى إلى الأسفل لتسهيل فهم الشاشة على الذكاء
        val sortedInteractive = interactive.sortedWith(compareBy({ it.yPct / 4 }, { it.xPct }))
        val allRaw = sortedInteractive + contextTexts

        val map = LinkedHashMap<Int, CompressedNode>(allRaw.size)
        val sb = StringBuilder(900)
        val sigBuilder = StringBuilder(256)
        sb.append("App:").append(appShort).append('\n')
        sigBuilder.append(pkg).append('#')

        var nextId = 1
        for (raw in allRaw) {
            val numbered = raw.copy(id = nextId++)
            map[numbered.id] = numbered
            sb.append(numbered.id)
                .append('|')
                .append(numbered.type)
                .append('|')
                .append(numbered.xPct)
                .append(',')
                .append(numbered.yPct)
                .append('|')
                .append(numbered.label)
                .append('\n')

            if (numbered.id <= 14) {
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
            lower.contains("launcher") || lower.contains("trebuchet") -> "home_launcher"
            else -> pkg.substringAfterLast('.')
        }
    }
}
