package com.vyron.vyron.grounding

import android.graphics.Bitmap
import android.graphics.Rect
import com.vyron.vyron.accessibility.PrunedNode
import com.vyron.vyron.accessibility.PrunedScreenTree
import kotlin.math.roundToInt

enum class GroundingIntent {
    TAP,
    TYPE_TEXT,
    DOUBLE_TAP,
    LONG_PRESS,
    SWIPE
}

sealed class SanityCheckResult {
    data class Approved(
        val targetX: Float,
        val targetY: Float,
        val matchedNode: PrunedNode?
    ) : SanityCheckResult()

    data class Rejected(
        val reason: String,
        val nodeAtPoint: PrunedNode?,
        val zoomedCropWebP: EncodedScreenshot?,
        val cropRectInScreen: Rect?,
        val suggestedEditableNodes: List<PrunedNode>
    ) : SanityCheckResult()
}

object RoleSanityChecker {

    private const val CROP_OUTPUT_SIZE = 320

    fun validate(
        x: Float,
        y: Float,
        intent: GroundingIntent,
        tree: PrunedScreenTree,
        fullScreenshot: Bitmap?,
        geometry: DisplayGeometry
    ): SanityCheckResult {
        // 1) رفض أي إحداثية خارج الشاشة أو داخل شريط الحالة/التنقل
        if (x < 0f || y < 0f || x >= geometry.screenWidth || y >= geometry.screenHeight) {
            return SanityCheckResult.Rejected(
                reason = "OUT_OF_SCREEN_BOUNDS",
                nodeAtPoint = null,
                zoomedCropWebP = null,
                cropRectInScreen = null,
                suggestedEditableNodes = tree.editableNodes
            )
        }
        if (intent != GroundingIntent.SWIPE && CoordinateMapper.isInsideSystemChrome(x, y, geometry)) {
            return SanityCheckResult.Rejected(
                reason = "INSIDE_SYSTEM_BAR_OR_CUTOUT",
                nodeAtPoint = null,
                zoomedCropWebP = null,
                cropRectInScreen = null,
                suggestedEditableNodes = tree.editableNodes
            )
        }

        val ix = x.roundToInt()
        val iy = y.roundToInt()

        // جميع العقد المنظَّفة (غير المحجوبة) التي تحتوي نقطة النقر، مرتّبة من الأصغر مساحة (الأدق)
        val containing = tree.nodes
            .filter { it.visibleBounds.contains(ix, iy) }
            .sortedBy { it.visibleBounds.width().toLong() * it.visibleBounds.height().toLong() }

        val topNode = containing.firstOrNull()

        // 2) الفحص الصارم لنية الكتابة (TYPE_TEXT): يجب وجود عقدة isEditable فعلياً
        if (intent == GroundingIntent.TYPE_TEXT) {
            val editableHit = containing.firstOrNull { it.isEditable && it.isEnabled }
            if (editableHit != null) {
                return SanityCheckResult.Approved(
                    targetX = editableHit.visibleBounds.exactCenterX(),
                    targetY = editableHit.visibleBounds.exactCenterY(),
                    matchedNode = editableHit
                )
            }

            // رفض النقر وإنتاج لقطة مقصوصة ومكبّرة 320x320 حول المنطقة
            val (cropEncoded, cropRectScreen) = createZoomedCrop320(
                fullScreenshot = fullScreenshot,
                centerX = x,
                centerY = y,
                geometry = geometry
            )
            return SanityCheckResult.Rejected(
                reason = "TARGET_NOT_EDITABLE",
                nodeAtPoint = topNode,
                zoomedCropWebP = cropEncoded,
                cropRectInScreen = cropRectScreen,
                suggestedEditableNodes = tree.editableNodes
            )
        }

        // 3) فحص نية النقر/النقر المطول: نُرجع العقدة الأدق إن وُجدت (ونسمح بالنقر البصري على عناصر مثل مشغل الفيديو)
        val clickableHit = containing.firstOrNull { it.isClickable || it.isCheckable || it.isEditable }
        return SanityCheckResult.Approved(
            targetX = x,
            targetY = y,
            matchedNode = clickableHit ?: topNode
        )
    }

    /**
     * قص وتكبير منطقة 320×320 حول (centerX, centerY) إلى WebP جودة 85
     * لإعادة الاستعلام بدقة عالية عند فشل فحص الدور.
     */
    fun createZoomedCrop320(
        fullScreenshot: Bitmap?,
        centerX: Float,
        centerY: Float,
        geometry: DisplayGeometry
    ): Pair<EncodedScreenshot?, Rect?> {
        if (fullScreenshot == null || fullScreenshot.isRecycled) return Pair(null, null)

        val halfSpanScreen = (minOf(geometry.screenWidth, geometry.screenHeight) * 0.18f)
            .roundToInt()
            .coerceIn(140, 260)

        var leftS = (centerX.roundToInt() - halfSpanScreen).coerceAtLeast(0)
        var topS = (centerY.roundToInt() - halfSpanScreen).coerceAtLeast(0)
        var rightS = (leftS + halfSpanScreen * 2).coerceAtMost(geometry.screenWidth)
        var bottomS = (topS + halfSpanScreen * 2).coerceAtMost(geometry.screenHeight)

        if (rightS - leftS < halfSpanScreen * 2) {
            leftS = (rightS - halfSpanScreen * 2).coerceAtLeast(0)
        }
        if (bottomS - topS < halfSpanScreen * 2) {
            topS = (bottomS - halfSpanScreen * 2).coerceAtLeast(0)
        }

        val screenCropRect = Rect(leftS, topS, rightS, bottomS)
        if (screenCropRect.width() <= 0 || screenCropRect.height() <= 0) return Pair(null, null)

        val scaleX = fullScreenshot.width.toFloat() / geometry.screenWidth.coerceAtLeast(1).toFloat()
        val scaleY = fullScreenshot.height.toFloat() / geometry.screenHeight.coerceAtLeast(1).toFloat()

        val bmpLeft = (leftS * scaleX).roundToInt().coerceIn(0, fullScreenshot.width - 1)
        val bmpTop = (topS * scaleY).roundToInt().coerceIn(0, fullScreenshot.height - 1)
        val bmpW = (screenCropRect.width() * scaleX).roundToInt()
            .coerceIn(1, fullScreenshot.width - bmpLeft)
        val bmpH = (screenCropRect.height() * scaleY).roundToInt()
            .coerceIn(1, fullScreenshot.height - bmpTop)

        var cropped: Bitmap? = null
        var zoomed: Bitmap? = null
        return try {
            cropped = Bitmap.createBitmap(fullScreenshot, bmpLeft, bmpTop, bmpW, bmpH)
            zoomed = Bitmap.createScaledBitmap(cropped, CROP_OUTPUT_SIZE, CROP_OUTPUT_SIZE, true)
            val encoded = CoordinateMapper.encodeCleanWebP(
                source = zoomed,
                maxLongEdge = CROP_OUTPUT_SIZE,
                quality = 85
            )
            Pair(encoded, screenCropRect)
        } catch (_: Exception) {
            Pair(null, null)
        } finally {
            if (zoomed != null && zoomed !== cropped && !zoomed.isRecycled) zoomed.recycle()
            if (cropped != null && !cropped.isRecycled) cropped.recycle()
        }
    }
}
