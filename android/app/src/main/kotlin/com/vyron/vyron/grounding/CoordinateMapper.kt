package com.vyron.vyron.grounding

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import android.view.WindowInsets
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

data class DisplayGeometry(
    val screenWidth: Int,
    val screenHeight: Int,
    val statusBarTop: Int,
    val navBarBottom: Int,
    val cutoutLeft: Int,
    val cutoutRight: Int,
    val imeBottomInset: Int,
    val imageWidth: Int,
    val imageHeight: Int
) {
    val safeLeft: Int get() = cutoutLeft
    val safeTop: Int get() = statusBarTop
    val safeRight: Int get() = (screenWidth - cutoutRight).coerceAtLeast(safeLeft + 1)
    val safeBottom: Int get() = (screenHeight - navBarBottom).coerceAtLeast(safeTop + 1)
    val imeTop: Int get() = if (imeBottomInset > 0) (screenHeight - imeBottomInset).coerceIn(0, screenHeight) else screenHeight
    val isLandscape: Boolean get() = screenWidth > screenHeight
}

data class EncodedScreenshot(
    val base64: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val byteSize: Int
)

object CoordinateMapper {

    const val MIME_WEBP = "image/webp"

    fun measureDisplay(
        context: Context,
        imageWidth: Int = 0,
        imageHeight: Int = 0
    ): DisplayGeometry {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val bounds = metrics.bounds
            val w = bounds.width().coerceAtLeast(1)
            val h = bounds.height().coerceAtLeast(1)

            val insets = metrics.windowInsets
            val sysBars = insets.getInsetsIgnoringVisibility(
                WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
            )
            val cutout = insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())

            DisplayGeometry(
                screenWidth = w,
                screenHeight = h,
                statusBarTop = maxOf(sysBars.top, cutout.top),
                navBarBottom = maxOf(sysBars.bottom, cutout.bottom),
                cutoutLeft = cutout.left,
                cutoutRight = cutout.right,
                imeBottomInset = ime.bottom,
                imageWidth = if (imageWidth > 0) imageWidth else w,
                imageHeight = if (imageHeight > 0) imageHeight else h
            )
        } else {
            val dm = context.resources.displayMetrics
            val w = dm.widthPixels.coerceAtLeast(1)
            val h = dm.heightPixels.coerceAtLeast(1)
            val statusId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            val navId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val statusH = if (statusId > 0) context.resources.getDimensionPixelSize(statusId) else 72
            val navH = if (navId > 0) context.resources.getDimensionPixelSize(navId) else 48

            DisplayGeometry(
                screenWidth = w,
                screenHeight = h,
                statusBarTop = statusH,
                navBarBottom = navH,
                cutoutLeft = 0,
                cutoutRight = 0,
                imeBottomInset = 0,
                imageWidth = if (imageWidth > 0) imageWidth else w,
                imageHeight = if (imageHeight > 0) imageHeight else h
            )
        }
    }

    /**
     * تحويل إحداثيات نموذج الرؤية (0..1000) إلى بكسلات الشاشة الفيزيائية بدقة
     * مع مراعاة نسبة أبعاد اللقطة وحدود WindowMetrics.
     */
    fun normalizedToScreen(
        normX: Double,
        normY: Double,
        geometry: DisplayGeometry
    ): Pair<Float, Float> {
        val clampedX = normX.coerceIn(0.0, 1000.0)
        val clampedY = normY.coerceIn(0.0, 1000.0)
        val px = ((clampedX / 1000.0) * geometry.screenWidth).toFloat()
            .coerceIn(0f, (geometry.screenWidth - 1).toFloat())
        val py = ((clampedY / 1000.0) * geometry.screenHeight).toFloat()
            .coerceIn(0f, (geometry.screenHeight - 1).toFloat())
        return Pair(px, py)
    }

    /** تحويل إحداثيات بكسل داخل اللقطة المصغّرة إلى بكسلات الشاشة الحقيقية */
    fun imagePixelToScreen(
        imgX: Float,
        imgY: Float,
        geometry: DisplayGeometry
    ): Pair<Float, Float> {
        val scaleX = geometry.screenWidth.toFloat() / geometry.imageWidth.coerceAtLeast(1).toFloat()
        val scaleY = geometry.screenHeight.toFloat() / geometry.imageHeight.coerceAtLeast(1).toFloat()
        val px = (imgX * scaleX).coerceIn(0f, (geometry.screenWidth - 1).toFloat())
        val py = (imgY * scaleY).coerceIn(0f, (geometry.screenHeight - 1).toFloat())
        return Pair(px, py)
    }

    /** تحويل إحداثيات الشاشة الحقيقية إلى إحداثيات بكسل على اللقطة الحالية */
    fun screenToImagePixel(
        screenX: Float,
        screenY: Float,
        bitmapWidth: Int,
        bitmapHeight: Int,
        geometry: DisplayGeometry
    ): Pair<Float, Float> {
        val scaleX = bitmapWidth.toFloat() / geometry.screenWidth.coerceAtLeast(1).toFloat()
        val scaleY = bitmapHeight.toFloat() / geometry.screenHeight.coerceAtLeast(1).toFloat()
        return Pair(
            (screenX * scaleX).coerceIn(0f, (bitmapWidth - 1).toFloat()),
            (screenY * scaleY).coerceIn(0f, (bitmapHeight - 1).toFloat())
        )
    }

    /** تحويل إحداثيات (0..1000) من لقطة مقصوصة ومكبّرة (320x320) إلى بكسلات الشاشة الأصلية */
    fun cropNormalizedToScreen(
        cropNormX: Double,
        cropNormY: Double,
        cropRectInScreen: Rect,
        geometry: DisplayGeometry
    ): Pair<Float, Float> {
        val cx = cropRectInScreen.left + (cropNormX.coerceIn(0.0, 1000.0) / 1000.0) * cropRectInScreen.width()
        val cy = cropRectInScreen.top + (cropNormY.coerceIn(0.0, 1000.0) / 1000.0) * cropRectInScreen.height()
        return Pair(
            cx.toFloat().coerceIn(0f, (geometry.screenWidth - 1).toFloat()),
            cy.toFloat().coerceIn(0f, (geometry.screenHeight - 1).toFloat())
        )
    }

    fun isInsideSystemChrome(x: Float, y: Float, geometry: DisplayGeometry): Boolean {
        return y < geometry.safeTop || y > geometry.safeBottom ||
            x < geometry.safeLeft || x > geometry.safeRight
    }

    /**
     * ضغط Bitmap إلى WebP نظيف (جودة 85) مع الحفاظ الكامل على نسبة الأبعاد
     * بدون أي رسم لمربعات أو أرقام Set-of-Mark، وتدوير الصور المؤقتة لمنع تسرب الذاكرة.
     */
    fun encodeCleanWebP(
        source: Bitmap,
        maxLongEdge: Int = 1280,
        quality: Int = 85
    ): EncodedScreenshot {
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val longEdge = maxOf(srcW, srcH)

        val targetBitmap: Bitmap
        val createdScaled: Boolean
        if (longEdge > maxLongEdge) {
            val scale = maxLongEdge.toFloat() / longEdge.toFloat()
            val targetW = (srcW * scale).roundToInt().coerceAtLeast(1)
            val targetH = (srcH * scale).roundToInt().coerceAtLeast(1)
            targetBitmap = Bitmap.createScaledBitmap(source, targetW, targetH, true)
            createdScaled = true
        } else {
            targetBitmap = source
            createdScaled = false
        }

        val outW = targetBitmap.width
        val outH = targetBitmap.height
        val bytes = try {
            val baos = ByteArrayOutputStream(48 * 1024)
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            targetBitmap.compress(format, quality.coerceIn(1, 100), baos)
            baos.toByteArray()
        } finally {
            if (createdScaled && !targetBitmap.isRecycled) {
                targetBitmap.recycle()
            }
        }

        return EncodedScreenshot(
            base64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            mimeType = MIME_WEBP,
            width = outW,
            height = outH,
            byteSize = bytes.size
        )
    }
}
