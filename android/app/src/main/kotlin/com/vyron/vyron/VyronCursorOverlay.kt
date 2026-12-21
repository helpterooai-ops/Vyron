package com.vyron.vyron

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.PathInterpolator

object VyronCursorOverlay {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeWm: WindowManager? = null
    private var canvasView: CursorCanvasView? = null
    private var hideRunnable: Runnable? = null

    fun ensureAttached(context: Context) {
        mainHandler.post {
            if (canvasView != null) return@post

            val acc = VyronAccessibilityService.instance
            val hostContext = acc ?: context.applicationContext
            val wm = hostContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val winType = if (acc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val view = CursorCanvasView(hostContext)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                winType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            try {
                wm.addView(view, params)
                activeWm = wm
                canvasView = view
            } catch (_: Exception) {
            }
        }
    }

    fun detach() {
        mainHandler.post {
            hideRunnable?.let { mainHandler.removeCallbacks(it) }
            canvasView?.let { v ->
                try {
                    activeWm?.removeView(v)
                } catch (_: Exception) {
                }
            }
            canvasView = null
            activeWm = null
        }
    }

    fun moveAndTap(
        context: Context,
        x: Float,
        y: Float,
        targetRect: Rect?,
        label: String,
        isRiskWarning: Boolean = false,
        onArrive: () -> Unit
    ) {
        ensureAttached(context)
        mainHandler.post {
            cancelPendingHide()
            val v = canvasView
            if (v == null) {
                onArrive()
                return@post
            }
            v.animateTo(
                targetX = x,
                targetY = y,
                highlight = targetRect,
                tag = label,
                warning = isRiskWarning,
                triggerRipple = !isRiskWarning,
                onEnd = onArrive
            )
        }
    }

    fun showStatus(context: Context, label: String, autoHideMs: Long = 1600L) {
        ensureAttached(context)
        mainHandler.post {
            cancelPendingHide()
            canvasView?.showTagOnly(label)
            if (autoHideMs > 0) scheduleHide(autoHideMs)
        }
    }

    fun updateTypingLabel(label: String) {
        mainHandler.post {
            cancelPendingHide()
            canvasView?.updateTag(label)
        }
    }

    fun animateSwipe(
        context: Context,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        label: String
    ) {
        ensureAttached(context)
        mainHandler.post {
            cancelPendingHide()
            canvasView?.animateSwipePath(startX, startY, endX, endY, label)
            scheduleHide(1200L)
        }
    }

    fun scheduleHide(delayMs: Long = 1400L) {
        mainHandler.post {
            cancelPendingHide()
            val r = Runnable {
                canvasView?.fadeOut()
            }
            hideRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun cancelPendingHide() {
        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        hideRunnable = null
    }

    private class CursorCanvasView(context: Context) : View(context) {
        private var cursorX = -1f
        private var cursorY = -1f
        private var visible = false
        private var tagText = ""
        private var isWarning = false
        private var highlightRect: RectF? = null
        private var rippleRadius = 0f
        private var rippleAlpha = 0
        private var moveAnimator: ValueAnimator? = null
        private var rippleAnimator: ValueAnimator? = null

        private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(242, 37, 99, 235)
        }

        private val cursorBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = dp(2.2f)
            strokeJoin = Paint.Join.ROUND
        }

        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.8f)
        }

        private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2f)
        }

        private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(232, 15, 23, 42)
        }

        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(175, 255, 255, 255)
            strokeWidth = dp(1f)
        }

        private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = sp(12.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        private fun sp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

        private fun ensureInitialPosition() {
            if (cursorX < 0f || cursorY < 0f) {
                cursorX = resources.displayMetrics.widthPixels * 0.5f
                cursorY = resources.displayMetrics.heightPixels * 0.5f
            }
        }

        fun showTagOnly(label: String) {
            ensureInitialPosition()
            visible = true
            alpha = 1f
            tagText = label
            isWarning = false
            highlightRect = null
            invalidate()
        }

        fun updateTag(label: String) {
            visible = true
            alpha = 1f
            tagText = label
            invalidate()
        }

        fun fadeOut() {
            animate().alpha(0f).setDuration(260).withEndAction {
                visible = false
                highlightRect = null
                tagText = ""
                invalidate()
            }.start()
        }

        fun animateTo(
            targetX: Float,
            targetY: Float,
            highlight: Rect?,
            tag: String,
            warning: Boolean,
            triggerRipple: Boolean,
            onEnd: () -> Unit
        ) {
            ensureInitialPosition()
            moveAnimator?.cancel()
            rippleAnimator?.cancel()

            animate().cancel()
            alpha = 1f
            visible = true
            tagText = tag
            isWarning = warning
            highlightRect = highlight?.let {
                RectF(
                    it.left.toFloat() - dp(3f),
                    it.top.toFloat() - dp(3f),
                    it.right.toFloat() + dp(3f),
                    it.bottom.toFloat() + dp(3f)
                )
            }

            val startX = cursorX
            val startY = cursorY
            // نقطة تحكم منحنية لحركة طبيعية شبيهة بحركة اليد (Bézier)
            val ctrlX = (startX + targetX) * 0.5f + dp(24f)
            val ctrlY = minOf(startY, targetY) - dp(28f)

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 380L
                interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    val inv = 1f - t
                    cursorX = inv * inv * startX + 2 * inv * t * ctrlX + t * t * targetX
                    cursorY = inv * inv * startY + 2 * inv * t * ctrlY + t * t * targetY
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        cursorX = targetX
                        cursorY = targetY
                        if (triggerRipple) playRipple()
                        invalidate()
                        onEnd()
                    }
                })
            }
            moveAnimator = anim
            anim.start()
        }

        fun animateSwipePath(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            label: String
        ) {
            moveAnimator?.cancel()
            animate().cancel()
            alpha = 1f
            visible = true
            isWarning = false
            highlightRect = null
            tagText = label
            cursorX = startX
            cursorY = startY

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 360L
                interpolator = PathInterpolator(0.25f, 0.8f, 0.25f, 1f)
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    cursorX = startX + (endX - startX) * t
                    cursorY = startY + (endY - startY) * t
                    invalidate()
                }
            }
            moveAnimator = anim
            anim.start()
        }

        private fun playRipple() {
            rippleAnimator?.cancel()
            rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 420L
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    rippleRadius = dp(8f) + dp(34f) * t
                    rippleAlpha = ((1f - t) * 230).toInt()
                    invalidate()
                }
            }
            rippleAnimator?.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!visible) return

            val primaryColor = if (isWarning) Color.parseColor("#F59E0B") else Color.parseColor("#2563EB")
            cursorFillPaint.color = primaryColor

            // 1. إطار تحديد العنصر المستهدف
            highlightRect?.let { r ->
                boxFillPaint.color = Color.argb(
                    40,
                    Color.red(primaryColor),
                    Color.green(primaryColor),
                    Color.blue(primaryColor)
                )
                boxStrokePaint.color = Color.argb(
                    210,
                    Color.red(primaryColor),
                    Color.green(primaryColor),
                    Color.blue(primaryColor)
                )
                canvas.drawRoundRect(r, dp(14f), dp(14f), boxFillPaint)
                canvas.drawRoundRect(r, dp(14f), dp(14f), boxStrokePaint)
            }

            // 2. تموّج النقر عند الوصول للهدف
            if (rippleAlpha > 0) {
                ripplePaint.color = Color.argb(
                    rippleAlpha,
                    Color.red(primaryColor),
                    Color.green(primaryColor),
                    Color.blue(primaryColor)
                )
                canvas.drawCircle(cursorX, cursorY, rippleRadius, ripplePaint)
            }

            // 3. هالة ناعمة تحت المؤشر
            haloPaint.color = Color.argb(
                52,
                Color.red(primaryColor),
                Color.green(primaryColor),
                Color.blue(primaryColor)
            )
            canvas.drawCircle(cursorX, cursorY, dp(16f), haloPaint)

            // 4. رسم سهم المؤشر الزجاجي
            val pointer = Path().apply {
                moveTo(cursorX, cursorY)
                lineTo(cursorX, cursorY + dp(23f))
                lineTo(cursorX + dp(6.5f), cursorY + dp(17.5f))
                lineTo(cursorX + dp(15.5f), cursorY + dp(18f))
                close()
            }
            canvas.drawPath(pointer, cursorFillPaint)
            canvas.drawPath(pointer, cursorBorderPaint)

            // 5. كبسولة وصف الفعل بجانب المؤشر
            if (tagText.isNotEmpty()) {
                val textW = tagTextPaint.measureText(tagText)
                val padH = dp(12f)
                val pillW = textW + padH * 2
                val pillH = dp(30f)

                val screenW = width.toFloat().coerceAtLeast(1f)
                val screenH = height.toFloat().coerceAtLeast(1f)
                val left = (cursorX + dp(14f)).coerceIn(dp(12f), (screenW - pillW - dp(12f)).coerceAtLeast(dp(12f)))
                val top = (cursorY + dp(24f)).coerceIn(dp(44f), (screenH - pillH - dp(24f)).coerceAtLeast(dp(44f)))

                val pillRect = RectF(left, top, left + pillW, top + pillH)
                canvas.drawRoundRect(pillRect, dp(999f), dp(999f), pillBgPaint)
                canvas.drawRoundRect(pillRect, dp(999f), dp(999f), pillBorderPaint)

                val textY = pillRect.centerY() - (tagTextPaint.descent() + tagTextPaint.ascent()) / 2f
                canvas.drawText(tagText, left + padH, textY, tagTextPaint)
            }
        }
    }
}
