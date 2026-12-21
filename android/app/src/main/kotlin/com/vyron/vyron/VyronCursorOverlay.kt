package com.vyron.vyron

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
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
    private var canvasView: GlassDotPointerView? = null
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

            val view = GlassDotPointerView(hostContext)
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
            v.glideTo(
                targetX = x,
                targetY = y,
                warning = isRiskWarning,
                pulseOnArrive = true,
                onEnd = onArrive
            )
        }
    }

    fun animateSwipe(
        context: Context,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float
    ) {
        ensureAttached(context)
        mainHandler.post {
            cancelPendingHide()
            canvasView?.animateSwipePath(startX, startY, endX, endY)
            scheduleHide(750L)
        }
    }

    fun scheduleHide(delayMs: Long = 900L) {
        mainHandler.post {
            cancelPendingHide()
            val r = Runnable { canvasView?.fadeOut() }
            hideRunnable = r
            mainHandler.postDelayed(r, delayMs)
        }
    }

    private fun cancelPendingHide() {
        hideRunnable?.let { mainHandler.removeCallbacks(it) }
        hideRunnable = null
    }

    /** مؤشر دائري زجاجي صغير وأنيق بدون أي مربعات أو نصوص تشوّه الشاشة */
    private class GlassDotPointerView(context: Context) : View(context) {
        private var cursorX = -1f
        private var cursorY = -1f
        private var visible = false
        private var isWarning = false
        private var dotScale = 1f
        private var rippleRadius = 0f
        private var rippleAlpha = 0

        private var moveAnimator: ValueAnimator? = null
        private var pulseAnimator: ValueAnimator? = null

        private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val glassBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(198, 248, 251, 255)
        }

        private val specularRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.6f)
            color = Color.argb(245, 255, 255, 255)
        }

        private val accentRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.1f)
        }

        private val coreDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.0f)
        }

        private fun dp(v: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

        private fun ensureInitialPosition() {
            if (cursorX < 0f || cursorY < 0f) {
                cursorX = resources.displayMetrics.widthPixels * 0.5f
                cursorY = resources.displayMetrics.heightPixels * 0.5f
            }
        }

        fun fadeOut() {
            animate().alpha(0f).setDuration(220).withEndAction {
                visible = false
                invalidate()
            }.start()
        }

        fun glideTo(
            targetX: Float,
            targetY: Float,
            warning: Boolean,
            pulseOnArrive: Boolean,
            onEnd: () -> Unit
        ) {
            ensureInitialPosition()
            moveAnimator?.cancel()
            pulseAnimator?.cancel()
            animate().cancel()

            alpha = 1f
            visible = true
            isWarning = warning
            dotScale = 1f

            val startX = cursorX
            val startY = cursorY
            val ctrlX = (startX + targetX) * 0.5f + dp(18f)
            val ctrlY = minOf(startY, targetY) - dp(18f)

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 310L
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
                        if (pulseOnArrive) playTapPulse()
                        invalidate()
                        onEnd()
                    }
                })
            }
            moveAnimator = anim
            anim.start()
        }

        fun animateSwipePath(startX: Float, startY: Float, endX: Float, endY: Float) {
            moveAnimator?.cancel()
            pulseAnimator?.cancel()
            animate().cancel()

            alpha = 1f
            visible = true
            isWarning = false
            dotScale = 0.92f
            cursorX = startX
            cursorY = startY

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 290L
                interpolator = PathInterpolator(0.25f, 0.85f, 0.25f, 1f)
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

        private fun playTapPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 340L
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    dotScale = if (t < 0.35f) {
                        1f - (t / 0.35f) * 0.18f
                    } else {
                        0.82f + ((t - 0.35f) / 0.65f) * 0.18f
                    }
                    rippleRadius = dp(11f) + dp(20f) * t
                    rippleAlpha = ((1f - t) * 200).toInt()
                    invalidate()
                }
            }
            pulseAnimator?.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!visible) return

            val accent = if (isWarning) Color.parseColor("#F59E0B") else Color.parseColor("#2563EB")
            val radius = dp(11f) * dotScale

            // تموّج دائري خفيف عند لحظة اللمس
            if (rippleAlpha > 0) {
                ripplePaint.color = Color.argb(
                    rippleAlpha,
                    Color.red(accent),
                    Color.green(accent),
                    Color.blue(accent)
                )
                canvas.drawCircle(cursorX, cursorY, rippleRadius, ripplePaint)
            }

            // هالة زجاجية ناعمة
            outerGlowPaint.color = Color.argb(
                46,
                Color.red(accent),
                Color.green(accent),
                Color.blue(accent)
            )
            canvas.drawCircle(cursorX, cursorY, radius + dp(4.5f), outerGlowPaint)

            // جسم الدائرة الزجاجية الصغيرة
            canvas.drawCircle(cursorX, cursorY, radius, glassBodyPaint)
            canvas.drawCircle(cursorX, cursorY, radius, specularRimPaint)

            accentRimPaint.color = Color.argb(
                145,
                Color.red(accent),
                Color.green(accent),
                Color.blue(accent)
            )
            canvas.drawCircle(cursorX, cursorY, radius - dp(1.2f), accentRimPaint)

            // نقطة ارتكاز مركزية دقيقة
            coreDotPaint.color = accent
            canvas.drawCircle(cursorX, cursorY, dp(3.4f) * dotScale, coreDotPaint)
        }
    }
}
