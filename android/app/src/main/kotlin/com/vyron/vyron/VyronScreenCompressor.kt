package com.vyron.vyron

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

data class CompressedNode(
    val id: Int,
    val type: String, // I = input, B = clickable button/item, T = context text
    val label: String,
    val rect: Rect,
    val isEditable: Boolean,
    val isClickable: Boolean
)

data class ScreenSnapshot(
    val packageName: String,
    val compactText: String,
    val nodes: Map<Int, CompressedNode>
)

object VyronScreenCompressor {

    private const val MAX_INTERACTIVE = 32
    private const val MAX_TEXT_CONTEXT = 8
    private const val MAX_LABEL_LEN = 42

    fun capture(root: AccessibilityNodeInfo?): ScreenSnapshot {
        if (root == null) {
            return ScreenSnapshot("unknown", "App:unknown\nEMPTY", emptyMap())
        }

        val pkg = root.packageName?.toString() ?: "unknown"
        val interactive = mutableListOf<CompressedNode>()
        val contextTexts = mutableListOf<CompressedNode>()
        val seenKeys = HashSet<String>()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var nextId = 1

        while (queue.isNotEmpty() && (interactive.size < MAX_INTERACTIVE || contextTexts.size < MAX_TEXT_CONTEXT)) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue

            // تجاهل نوافذ ڤايرون نفسها
            val nodePkg = node.packageName?.toString() ?: ""
            if (nodePkg == "com.vyron.vyron") continue

            val rect = Rect()
            node.getBoundsInScreen(rect)
            val validBounds = !rect.isEmpty && rect.width() >= 14 && rect.height() >= 14

            val text = node.text?.toString()?.trim()?.replace("\n", " ") ?: ""
            val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ") ?: ""
            val hint = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim()?.replace("\n", " ") ?: ""
            } else {
                ""
            }
            val resHint = extractResourceHint(node.viewIdResourceName)

            val rawLabel = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> hint
                (node.isClickable || node.isEditable) && resHint.isNotEmpty() -> resHint
                else -> ""
            }

            if (validBounds && rawLabel.isNotEmpty()) {
                val shortLabel = if (rawLabel.length > MAX_LABEL_LEN) {
                    rawLabel.substring(0, MAX_LABEL_LEN).trim()
                } else {
                    rawLabel
                }

                val dedupKey = "${shortLabel}_${rect.centerX() / 32}_${rect.centerY() / 32}"
                if (seenKeys.add(dedupKey)) {
                    val isEdit = node.isEditable
                    val isClick = node.isClickable || isParentClickable(node)

                    if ((isEdit || isClick) && interactive.size < MAX_INTERACTIVE) {
                        val type = if (isEdit) "I" else "B"
                        interactive.add(
                            CompressedNode(
                                id = nextId++,
                                type = type,
                                label = shortLabel,
                                rect = rect,
                                isEditable = isEdit,
                                isClickable = isClick
                            )
                        )
                    } else if (!isEdit && !isClick && contextTexts.size < MAX_TEXT_CONTEXT && shortLabel.length >= 2) {
                        contextTexts.add(
                            CompressedNode(
                                id = nextId++,
                                type = "T",
                                label = shortLabel,
                                rect = rect,
                                isEditable = false,
                                isClickable = false
                            )
                        )
                    }
                }
            }

            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }

        val all = interactive + contextTexts
        val map = LinkedHashMap<Int, CompressedNode>(all.size)
        val sb = StringBuilder(512)
        sb.append("App:").append(shortAppName(pkg)).append('\n')

        for (item in all) {
            map[item.id] = item
            sb.append(item.id)
                .append('|')
                .append(item.type)
                .append('|')
                .append(item.label)
                .append('\n')
        }

        return ScreenSnapshot(
            packageName = pkg,
            compactText = sb.toString().trim(),
            nodes = map
        )
    }

    private fun isParentClickable(node: AccessibilityNodeInfo): Boolean {
        val p = node.parent ?: return false
        return p.isClickable
    }

    private fun extractResourceHint(resId: String?): String {
        if (resId.isNullOrBlank()) return ""
        val part = resId.substringAfterLast('/', "").trim()
        if (part.length < 3 || part.all { it.isDigit() }) return ""
        val lower = part.lowercase()
        return when {
            lower.contains("comment") -> "تعليقات"
            lower.contains("digg") || lower.contains("like") -> "إعجاب"
            lower.contains("share") -> "مشاركة"
            lower.contains("search") || lower.contains("url_bar") -> "بحث"
            lower.contains("send") || lower.contains("post") -> "إرسال"
            lower.contains("inbox") || lower.contains("message") -> "الرسائل"
            lower.contains("profile") -> "الملف الشخصي"
            lower.contains("follow") -> "متابعة"
            else -> part.take(18)
        }
    }

    private fun shortAppName(pkg: String): String {
        val lower = pkg.lowercase()
        return when {
            lower.contains("musically") || lower.contains("trill") || lower.contains("tiktok") -> "tiktok"
            lower.contains("chrome") -> "chrome"
            lower.contains("youtube") -> "youtube"
            lower.contains("whatsapp") -> "whatsapp"
            lower.contains("instagram") -> "instagram"
            lower.contains("telegram") -> "telegram"
            lower.contains("settings") -> "settings"
            else -> pkg.substringAfterLast('.')
        }
    }
}
