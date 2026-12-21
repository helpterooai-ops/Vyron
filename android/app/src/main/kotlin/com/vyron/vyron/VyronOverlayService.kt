package com.vyron.vyron

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class VyronOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "vyron_agent_channel"
        private const val NOTIF_ID = 4041
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var orbView: View? = null
    private var orbParams: WindowManager.LayoutParams? = null

    private var topBarContainer: FrameLayout? = null
    private var commandInput: EditText? = null
    private var micStatusDot: View? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        startForegroundSafe()
        showFloatingOrb()
        VyronEventBus.isOverlayRunning = true
        VyronEventBus.emit("service_state", "ڤايرون نشط — الزر العائم جاهز فوق كل التطبيقات", true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopListening()
        removeTopBar()
        removeFloatingOrb()
        VyronEventBus.isOverlayRunning = false
        VyronEventBus.emit("service_state", "تم إيقاف ڤايرون", false)
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "خدمة ڤايرون العائمة",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setContentTitle("ڤايرون نشط")
            .setContentText("الزر العائم جاهز لتنفيذ أوامرك الصوتية")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    /** الزر العائم الزجاجي الصغير مع حرية التحريك لأي مكان على الشاشة */
    private fun showFloatingOrb() {
        if (orbView != null) return

        val size = dp(48)
        val orb = VyronOrbView(this)
        orb.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(215, 244, 248, 255))
            setStroke(dp(1), Color.argb(235, 255, 255, 255))
        }
        orb.elevation = dp(10).toFloat()

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(14)
            y = dp(240)
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var moved = false

        orb.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    moved = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(110).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true

                    val dm = resources.displayMetrics
                    params.x = (initialX + dx).coerceIn(0, dm.widthPixels - size)
                    params.y = (initialY + dy).coerceIn(dp(24), dm.heightPixels - size - dp(24))
                    windowManager.updateViewLayout(v, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(130).start()
                    if (!moved) {
                        openTopCommandBar()
                    }
                    true
                }
                else -> false
            }
        }

        orbView = orb
        orbParams = params
        windowManager.addView(orb, params)
    }

    private fun removeFloatingOrb() {
        orbView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        orbView = null
    }

    /** الشريط الزجاجي العلوي — يفتح عند لمس الزر العائم ويختفي عند النقر في أي مكان خارجه */
    private fun openTopCommandBar() {
        if (topBarContainer != null) return
        orbView?.visibility = View.GONE

        val rootBackdrop = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setOnClickListener { closeTopCommandBar() }
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            elevation = dp(14).toFloat()
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(235, 245, 249, 255))
                setStroke(dp(1), Color.argb(245, 255, 255, 255))
            }
            // منع النقر داخل الشريط من إغلاقه
            setOnClickListener { }
        }

        // زر الميكروفون التفاعلي
        val micBtn = FrameLayout(this).apply {
            val s = dp(38)
            layoutParams = LinearLayout.LayoutParams(s, s)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(42, 37, 99, 235))
                setStroke(dp(1), Color.argb(110, 37, 99, 235))
            }
            setOnClickListener {
                if (isListening) stopListening() else startArabicListening()
            }
        }

        val dot = View(this).apply {
            val d = dp(12)
            layoutParams = FrameLayout.LayoutParams(d, d, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2563EB"))
            }
        }
        micBtn.addView(dot)
        micStatusDot = dot

        // حقل النص / العرض اللحظي للصوت
        val input = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            }
            hint = "تحدّث الآن أو اكتب أمراً..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = null
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                dispatchAndClose(text.toString())
                true
            }
        }
        commandInput = input

        // زر التنفيذ الزجاجي
        val runBtn = TextView(this).apply {
            text = "نفّذ"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#2563EB"))
            }
            setOnClickListener { dispatchAndClose(input.text.toString()) }
        }

        pill.addView(micBtn)
        pill.addView(input)
        pill.addView(runBtn)

        val pillParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            topMargin = dp(42)
            leftMargin = dp(16)
            rightMargin = dp(16)
        }
        rootBackdrop.addView(pill, pillParams)

        val windowParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        topBarContainer = rootBackdrop
        windowManager.addView(rootBackdrop, windowParams)

        // حركة نزول ناعمة للشريط العلوي
        pill.translationY = -dp(90).toFloat()
        pill.alpha = 0f
        pill.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(260)
            .start()

        // تشغيل الاستماع الصوتي العربي تلقائياً فور فتح الشريط
        startArabicListening()
    }

    private fun closeTopCommandBar() {
        stopListening()
        removeTopBar()
        orbView?.visibility = View.VISIBLE
    }

    private fun removeTopBar() {
        topBarContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        topBarContainer = null
        commandInput = null
        micStatusDot = null
    }

    private fun dispatchAndClose(raw: String) {
        val cmd = raw.trim()
        closeTopCommandBar()
        if (cmd.isEmpty()) return

        mainHandler.postDelayed({
            val acc = VyronAccessibilityService.instance
            if (acc != null) {
                acc.executeCommand(cmd)
            } else {
                VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
            }
        }, 180L)
    }

    private fun startArabicListening() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                commandInput?.hint = "الاستماع غير متاح — اكتب الأمر هنا"
                return@post
            }
            stopListening()

            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = recognizer
            isListening = true
            updateMicIndicator(true)
            commandInput?.hint = "جاري الاستماع إليك..."

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    commandInput?.hint = "تحدّث الآن..."
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    isListening = false
                    updateMicIndicator(false)
                }

                override fun onError(error: Int) {
                    isListening = false
                    updateMicIndicator(false)
                    commandInput?.hint = "المس النقطة الزرقاء للتحدث أو اكتب..."
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!text.isNullOrBlank()) {
                        commandInput?.setText(text)
                        commandInput?.setSelection(text.length)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    updateMicIndicator(false)
                    val finalText = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!finalText.isNullOrBlank()) {
                        dispatchAndClose(finalText)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            recognizer.startListening(intent)
        }
    }

    private fun stopListening() {
        isListening = false
        updateMicIndicator(false)
        speechRecognizer?.let {
            try {
                it.stopListening()
                it.cancel()
                it.destroy()
            } catch (_: Exception) {
            }
        }
        speechRecognizer = null
    }

    private fun updateMicIndicator(active: Boolean) {
        micStatusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) Color.parseColor("#EF4444") else Color.parseColor("#2563EB"))
        }
    }

    /** رسم شعار ڤايرون (V) بوضوح نقي داخل الزر العائم */
    private class VyronOrbView(context: Context) : View(context) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2563EB")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            strokePaint.strokeWidth = w * 0.085f

            val outer = Path().apply {
                moveTo(w * 0.28f, h * 0.31f)
                lineTo(w * 0.50f, h * 0.72f)
                lineTo(w * 0.72f, h * 0.31f)
            }
            val inner = Path().apply {
                moveTo(w * 0.39f, h * 0.31f)
                lineTo(w * 0.50f, h * 0.52f)
                lineTo(w * 0.61f, h * 0.31f)
            }
            canvas.drawPath(outer, strokePaint)
            canvas.drawPath(inner, strokePaint)
        }
    }
}
