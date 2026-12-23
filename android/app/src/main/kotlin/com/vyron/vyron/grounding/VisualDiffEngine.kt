package com.vyron.vyron.grounding

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.vyron.vyron.accessibility.PrunedScreenTree
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt

data class LocalStateDiff(
    val hasChanged: Boolean,
    val structuralChanged: Boolean,
    val visualChanged: Boolean,
    val patchChanged: Boolean,
    val packageChanged: Boolean,
    val dHashDistance: Int,
    val fullScreenMse: Double,
    val patchMse120: Double,
    val beforeStateHash: String,
    val afterStateHash: String,
    val summary: String
)

object VisualDiffEngine {

    private const val PATCH_SIZE_PX = 120
    private const val DHASH_CHANGE_THRESHOLD = 3
    private const val FULL_MSE_CHANGE_THRESHOLD = 14.0
    private const val PATCH_MSE_CHANGE_THRESHOLD = 22.0

    fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(hashBytes.size * 2)
        for (b in hashBytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    /** بصمة مدمجة للحالة (هيكلية + بصرية dHash) تُستخدم في كاسر الحلقات */
    fun computeCompositeStateHash(tree: PrunedScreenTree, bitmap: Bitmap?): String {
        val structHash = sha256(tree.structuralFingerprintInput).take(24)
        val visualHash = if (bitmap != null && !bitmap.isRecycled) {
            java.lang.Long.toHexString(computeDHash(bitmap))
        } else {
            "0"
        }
        return "${tree.foregroundPackage}:$structHash:$visualHash"
    }

    /**
     * فحص تغيير محلي بالكامل بـ 0 توكن قبل استدعاء أي API:
     * يجمع بين dHash وMSE للشاشة الكاملة ومربع 120×120 حول (tapX, tapY) وSHA-256 للعقد المنظَّفة.
     */
    fun compareStates(
        beforeBitmap: Bitmap?,
        afterBitmap: Bitmap?,
        beforeTree: PrunedScreenTree,
        afterTree: PrunedScreenTree,
        tapScreenX: Float?,
        tapScreenY: Float?,
        beforeGeometry: DisplayGeometry,
        afterGeometry: DisplayGeometry
    ): LocalStateDiff {
        val beforeStructHash = sha256(beforeTree.structuralFingerprintInput)
        val afterStructHash = sha256(afterTree.structuralFingerprintInput)
        val structuralChanged = beforeStructHash != afterStructHash
        val packageChanged = beforeTree.foregroundPackage != afterTree.foregroundPackage
        val orientationChanged = beforeGeometry.isLandscape != afterGeometry.isLandscape

        var dHashDist = 0
        var fullMse = 0.0
        var patchMse = 0.0

        val beforeStateHash = computeCompositeStateHash(beforeTree, beforeBitmap)
        val afterStateHash = computeCompositeStateHash(afterTree, afterBitmap)

        if (beforeBitmap != null && afterBitmap != null &&
            !beforeBitmap.isRecycled && !afterBitmap.isRecycled
        ) {
            if (orientationChanged ||
                abs(beforeBitmap.width - afterBitmap.width) > 4 ||
                abs(beforeBitmap.height - afterBitmap.height) > 4
            ) {
                dHashDist = 64
                fullMse = 999.0
                patchMse = 999.0
            } else {
                val h1 = computeDHash(beforeBitmap)
                val h2 = computeDHash(afterBitmap)
                dHashDist = java.lang.Long.bitCount(h1 xor h2)
                fullMse = computeFullScreenMse(beforeBitmap, afterBitmap)
                if (tapScreenX != null && tapScreenY != null) {
                    patchMse = computePatchMse120(
                        before = beforeBitmap,
                        after = afterBitmap,
                        tapScreenX = tapScreenX,
                        tapScreenY = tapScreenY,
                        geometry = beforeGeometry
                    )
                }
            }
        }

        val visualChanged = dHashDist >= DHASH_CHANGE_THRESHOLD || fullMse >= FULL_MSE_CHANGE_THRESHOLD
        val patchChanged = patchMse >= PATCH_MSE_CHANGE_THRESHOLD
        val hasChanged = packageChanged || orientationChanged || structuralChanged || visualChanged || patchChanged

        val summary = if (hasChanged) {
            "CHANGED(pkg=$packageChanged,struct=$structuralChanged,dHash=$dHashDist,mse=${fullMse.roundToInt()},patch=${patchMse.roundToInt()})"
        } else {
            "NO_UI_CHANGE(dHash=$dHashDist,mse=${fullMse.roundToInt()},patch=${patchMse.roundToInt()})"
        }

        return LocalStateDiff(
            hasChanged = hasChanged,
            structuralChanged = structuralChanged,
            visualChanged = visualChanged,
            patchChanged = patchChanged,
            packageChanged = packageChanged,
            dHashDistance = dHashDist,
            fullScreenMse = fullMse,
            patchMse120 = patchMse,
            beforeStateHash = beforeStateHash,
            afterStateHash = afterStateHash,
            summary = summary
        )
    }

    /** بصمة dHash 64-bit: تصغير إلى 9×8 ومقارنة سطوع كل بكسل بمجاوره الأفقي */
    fun computeDHash(bitmap: Bitmap): Long {
        if (bitmap.isRecycled) return 0L
        val scaled = Bitmap.createScaledBitmap(bitmap, 9, 8, true)
        return try {
            val pixels = IntArray(9 * 8)
            scaled.getPixels(pixels, 0, 9, 0, 0, 9, 8)
            var hash = 0L
            var bitIndex = 0
            for (y in 0 until 8) {
                val rowOffset = y * 9
                for (x in 0 until 8) {
                    val leftLuma = pixelLuma(pixels[rowOffset + x])
                    val rightLuma = pixelLuma(pixels[rowOffset + x + 1])
                    if (leftLuma > rightLuma) {
                        hash = hash or (1L shl bitIndex)
                    }
                    bitIndex++
                }
            }
            hash
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    /** متوسط مربع الخطأ (MSE) على نسخة مصغّرة ثابتة (64×112) للسرعة الفائقة */
    fun computeFullScreenMse(before: Bitmap, after: Bitmap): Double {
        val w = 64
        val h = 112
        val b1 = Bitmap.createScaledBitmap(before, w, h, true)
        val b2 = Bitmap.createScaledBitmap(after, w, h, true)
        return try {
            val p1 = IntArray(w * h)
            val p2 = IntArray(w * h)
            b1.getPixels(p1, 0, w, 0, 0, w, h)
            b2.getPixels(p2, 0, w, 0, 0, w, h)
            var sumSq = 0.0
            for (i in p1.indices) {
                val diff = pixelLuma(p1[i]) - pixelLuma(p2[i])
                sumSq += diff * diff
            }
            sumSq / p1.size.toDouble()
        } finally {
            if (b1 !== before && !b1.isRecycled) b1.recycle()
            if (b2 !== after && !b2.isRecycled) b2.recycle()
        }
    }

    /** متوسط مربع الخطأ (MSE) داخل مربع 120×120 حول نقطة النقر (x, y) */
    fun computePatchMse120(
        before: Bitmap,
        after: Bitmap,
        tapScreenX: Float,
        tapScreenY: Float,
        geometry: DisplayGeometry
    ): Double {
        val bmpW = minOf(before.width, after.width)
        val bmpH = minOf(before.height, after.height)
        if (bmpW <= 0 || bmpH <= 0) return 0.0

        val (imgX, imgY) = CoordinateMapper.screenToImagePixel(
            screenX = tapScreenX,
            screenY = tapScreenY,
            bitmapWidth = bmpW,
            bitmapHeight = bmpH,
            geometry = geometry
        )

        val half = PATCH_SIZE_PX / 2
        val left = (imgX.roundToInt() - half).coerceIn(0, (bmpW - 1).coerceAtLeast(0))
        val top = (imgY.roundToInt() - half).coerceIn(0, (bmpH - 1).coerceAtLeast(0))
        val patchW = PATCH_SIZE_PX.coerceAtMost(bmpW - left).coerceAtLeast(1)
        val patchH = PATCH_SIZE_PX.coerceAtMost(bmpH - top).coerceAtLeast(1)

        val p1 = IntArray(patchW * patchH)
        val p2 = IntArray(patchW * patchH)
        before.getPixels(p1, 0, patchW, left, top, patchW, patchH)
        after.getPixels(p2, 0, patchW, left, top, patchW, patchH)

        var sumSq = 0.0
        for (i in p1.indices) {
            val dr = Color.red(p1[i]) - Color.red(p2[i])
            val dg = Color.green(p1[i]) - Color.green(p2[i])
            val db = Color.blue(p1[i]) - Color.blue(p2[i])
            sumSq += (dr * dr + dg * dg + db * db) / 3.0
        }
        return sumSq / p1.size.toDouble()
    }

    /**
     * توليد لقطة "قبل" بنقطة حمراء صغيرة دقيقة في موضع النقر لإرسالها إلى وحدة Reflector فقط
     * (لقطات الـ Planner تبقى نظيفة 100% بدون أي علامات).
     */
    fun encodeBeforeWithRedDot(
        source: Bitmap,
        tapScreenX: Float?,
        tapScreenY: Float?,
        geometry: DisplayGeometry,
        maxLongEdge: Int = 1024,
        quality: Int = 85
    ): EncodedScreenshot {
        if (tapScreenX == null || tapScreenY == null) {
            return CoordinateMapper.encodeCleanWebP(source, maxLongEdge = maxLongEdge, quality = quality)
        }

        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val longEdge = maxOf(srcW, srcH)
        val scale = if (longEdge > maxLongEdge) maxLongEdge.toFloat() / longEdge.toFloat() else 1f
        val dstW = (srcW * scale).roundToInt().coerceAtLeast(1)
        val dstH = (srcH * scale).roundToInt().coerceAtLeast(1)

        val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)
        val mutable = scaled.copy(Bitmap.Config.ARGB_8888, true)
        if (scaled !== source && !scaled.isRecycled) scaled.recycle()

        return try {
            val (dotX, dotY) = CoordinateMapper.screenToImagePixel(
                screenX = tapScreenX,
                screenY = tapScreenY,
                bitmapWidth = mutable.width,
                bitmapHeight = mutable.height,
                geometry = geometry
            )
            val canvas = Canvas(mutable)
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(235, 239, 68, 68)
            }
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = Color.WHITE
            }
            val radius = (minOf(mutable.width, mutable.height) * 0.015f).coerceIn(7f, 13f)
            canvas.drawCircle(dotX, dotY, radius, fillPaint)
            canvas.drawCircle(dotX, dotY, radius, ringPaint)

            CoordinateMapper.encodeCleanWebP(mutable, maxLongEdge = maxLongEdge, quality = quality)
        } finally {
            if (!mutable.isRecycled) mutable.recycle()
        }
    }

    private fun pixelLuma(argb: Int): Double {
        val r = Color.red(argb)
        val g = Color.green(argb)
        val b = Color.blue(argb)
        return 0.299 * r + 0.587 * g + 0.114 * b
    }
}
