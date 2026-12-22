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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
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

    fun setHiddenForCapture(hidden: Boolean) {
        mainHandler.post {
            canvasView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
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
            v.visibility = View.VISIBLE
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
            canvasView?.visibility = View.VISIBLE
            canvasView?.animateSwipePath(startX, startY, endX, endY)
            scheduleHide(650L)
        }
    }

    fun scheduleHide(delayMs: Long = 700L) {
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

    private class GlassDotPointerView(context: Context) : View(context) {
        private var screenX = -1f
        private var screenY = -1f
        private var visible = false
        private var isWarning = false
        private var dotScale = 1f
        private var rippleRadius = 0f
        private var rippleAlpha = 0
        private val winLoc = IntArray(2)

        private var moveAnimator: ValueAnimator? = null
        private var pulseAnimator: ValueAnimator? = null

        private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val glassBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(204, 248, 251, 255)
        }
        private val specularRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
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
            if (screenX < 0f || screenY < 0f) {
                screenX = resources.displayMetrics.widthPixels * 0.5f
                screenY = resources.displayMetrics.heightPixels * 0.5f
            }
        }

        fun fadeOut() {
            animate().alpha(0f).setDuration(200).withEndAction {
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

            val startX = screenX
            val startY = screenY
            val ctrlX = (startX + targetX) * 0.5f + dp(14f)
            val ctrlY = minOf(startY, targetY) - dp(14f)

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 230L
                interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    val inv = 1f - t
                    screenX = inv * inv * startX + 2 * inv * t * ctrlX + t * t * targetX
                    screenY = inv * inv * startY + 2 * inv * t * ctrlY + t * t * targetY
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        screenX = targetX
                        screenY = targetY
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
            screenX = startX
            screenY = startY

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 240L
                interpolator = PathInterpolator(0.25f, 0.85f, 0.25f, 1f)
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    screenX = startX + (endX - startX) * t
                    screenY = startY + (endY - startY) * t
                    invalidate()
                }
            }
            moveAnimator = anim
            anim.start()
        }

        private fun playTapPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300L
                addUpdateListener { va ->
                    val t = va.animatedValue as Float
                    dotScale = if (t < 0.35f) {
                        1f - (t / 0.35f) * 0.2f
                    } else {
                        0.8f + ((t - 0.35f) / 0.65f) * 0.2f
                    }
                    rippleRadius = dp(10f) + dp(19f) * t
                    rippleAlpha = ((1f - t) * 205).toInt()
                    invalidate()
                }
            }
            pulseAnimator?.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!visible) return

            // طرح موقع النافذة الفعلي على الشاشة يضمن تطابق المؤشر مع نقطة اللمس بدقة 0 بكسل
            getLocationOnScreen(winLoc)
            val drawX = screenX - winLoc[0]
            val drawY = screenY - winLoc[1]

            val accent = if (isWarning) Color.parseColor("#F59E0B") else Color.parseColor("#2563EB")
            val radius = dp(10.5f) * dotScale

            if (rippleAlpha > 0) {
                ripplePaint.color = Color.argb(
                    rippleAlpha,
                    Color.red(accent),
                    Color.green(accent),
                    Color.blue(accent)
                )
                canvas.drawCircle(drawX, drawY, rippleRadius, ripplePaint)
            }

            outerGlowPaint.color = Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(drawX, drawY, radius + dp(4f), outerGlowPaint)

            canvas.drawCircle(drawX, drawY, radius, glassBodyPaint)
            canvas.drawCircle(drawX, drawY, radius, specularRimPaint)

            accentRimPaint.color = Color.argb(150, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawCircle(drawX, drawY, radius - dp(1.1f), accentRimPaint)

            coreDotPaint.color = accent
            canvas.drawCircle(drawX, drawY, dp(3.2f) * dotScale, coreDotPaint)
        }
    }
}
