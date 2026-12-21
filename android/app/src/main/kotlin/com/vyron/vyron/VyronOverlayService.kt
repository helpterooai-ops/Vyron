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
import java.util.Locale
import kotlin.math.abs

class VyronOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "vyron_agent_channel"
        private const val NOTIF_ID = 4041
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private var orbWm: WindowManager? = null
    private var orbView: VyronOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null

    private var topBarWm: WindowManager? = null
    private var topBarContainer: FrameLayout? = null
    private var commandInput: EditText? = null
    private var micStatusDot: View? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var continuousListeningEnabled = true
    private var isCurrentlyListening = false
    private var restartRunnable: Runnable? = null

    // كلمات الأوامر التي تفعّل التنفيذ وتُميّزه عن الكلام العادي مع الآخرين
    private val wakeWords = listOf("فايرون", "فيرون", "يا فايرون", "يا فيرون")
    private val commandPrefixes = listOf(
        "افتح", "شغل", "ادخل", "روح", "ابحث", "بحث", "دور",
        "اكتب", "سجل", "رد على", "كلم", "راسل",
        "اضغط", "انقر", "دوس", "ارسل", "ارسال", "احذف", "امسح",
        "انزل", "اطلع", "اسحب", "رجوع", "ارجع", "الرئيسيه", "الهوم",
        "الشاشه الرئيسيه", "الاشعارات", "التطبيقات الاخيره", "الاخيره"
    )

    override fun onCreate() {
        super.onCreate()
        startForegroundSafe()
        showFloatingOrb()
        VyronEventBus.isOverlayRunning = true
        VyronEventBus.onExecutionStateChanged = { executing ->
            if (executing) {
                pauseContinuousListening()
                orbView?.setListeningVisual(false, executing = true)
            } else {
                orbView?.setListeningVisual(continuousListeningEnabled, executing = false)
                if (continuousListeningEnabled) {
                    scheduleListeningRestart(500L)
                }
            }
        }
        VyronEventBus.emit(
            "service_state",
            "ڤايرون نشط ويستمع تلقائياً للأوامر — تحدّث مباشرة بدون لمس",
            true
        )
        scheduleListeningRestart(450L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        continuousListeningEnabled = false
        VyronEventBus.onExecutionStateChanged = null
        cancelRestart()
        stopRecognizer()
        removeTopBar()
        removeFloatingOrb()
        VyronCursorOverlay.detach()
        VyronEventBus.isOverlayRunning = false
        VyronEventBus.emit("service_state", "تم إيقاف ڤايرون", false)
        super.onDestroy()
    }

    private fun startForegroundSafe() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "خدمة ڤايرون المستمرة",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val notification = builder
            .setContentTitle("ڤايرون نشط ويستمع للأوامر")
            .setContentText("تحدّث بأمرك مباشرة أو المس الزر العائم")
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

    /** اختيار طبقة إمكانية الوصول ليبقى الزر ظاهراً حتى فوق إعدادات سامسونج وأندرويد 12+ */
    private fun resolveOverlayHost(): Pair<WindowManager, Int> {
        val acc = VyronAccessibilityService.instance
        if (acc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            val wm = acc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            return Pair(wm, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        return Pair(wm, type)
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    /** الزر العائم الزجاجي الصغير مع حرية التحريك لأي مكان ونبض استماع ناعم */
    private fun showFloatingOrb() {
        if (orbView != null) return

        val (wm, winType) = resolveOverlayHost()
        val size = dp(48)
        val orb = VyronOrbView(this)
        orb.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(222, 244, 248, 255))
            setStroke(dp(1), Color.argb(245, 255, 255, 255))
        }
        orb.elevation = dp(10).toFloat()
        orb.setListeningVisual(true, executing = false)

        val params = WindowManager.LayoutParams(
            size,
            size,
            winType,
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
                    v.animate().scaleX(0.91f).scaleY(0.91f).setDuration(110).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true

                    val dm = resources.displayMetrics
                    params.x = (initialX + dx).coerceIn(0, dm.widthPixels - size)
                    params.y = (initialY + dy).coerceIn(dp(24), dm.heightPixels - size - dp(24))
                    try {
                        wm.updateViewLayout(v, params)
                    } catch (_: Exception) {
                    }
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

        try {
            wm.addView(orb, params)
            orbWm = wm
            orbView = orb
            orbParams = params
        } catch (_: Exception) {
        }
    }

    private fun removeFloatingOrb() {
        orbView?.let { v ->
            try {
                orbWm?.removeView(v)
            } catch (_: Exception) {
            }
        }
        orbView = null
        orbWm = null
    }

    /** الشريط الزجاجي العلوي — يفتح عند لمس الزر العائم للكتابة أو مراقبة الصوت أو كتمه مؤقتاً */
    private fun openTopCommandBar() {
        if (topBarContainer != null) return
        orbView?.visibility = View.GONE

        val (wm, winType) = resolveOverlayHost()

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
                setColor(Color.argb(238, 245, 249, 255))
                setStroke(dp(1), Color.argb(250, 255, 255, 255))
            }
            setOnClickListener { }
        }

        // زر تبديل الاستماع التلقائي
        val micBtn = FrameLayout(this).apply {
            val s = dp(38)
            layoutParams = LinearLayout.LayoutParams(s, s)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(42, 37, 99, 235))
                setStroke(dp(1), Color.argb(110, 37, 99, 235))
            }
            setOnClickListener {
                continuousListeningEnabled = !continuousListeningEnabled
                if (continuousListeningEnabled) {
                    commandInput?.hint = "الاستماع التلقائي مفعّل — تحدّث الآن..."
                    scheduleListeningRestart(150L)
                } else {
                    pauseContinuousListening()
                    commandInput?.hint = "تم كتم الميكروفون — اكتب أمرك هنا..."
                }
                updateMicIndicator(continuousListeningEnabled)
                orbView?.setListeningVisual(continuousListeningEnabled, executing = false)
            }
        }

        val dot = View(this).apply {
            val d = dp(12)
            layoutParams = FrameLayout.LayoutParams(d, d, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (continuousListeningEnabled) Color.parseColor("#EF4444")
                    else Color.parseColor("#64748B")
                )
            }
        }
        micBtn.addView(dot)
        micStatusDot = dot

        val input = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(10)
                marginEnd = dp(8)
            }
            hint = if (continuousListeningEnabled) "يستمع تلقائياً... أو اكتب أمراً" else "اكتب أمراً لڤايرون..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = null
            maxLines = 1
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ ->
                dispatchDirectCommand(text.toString())
                true
            }
        }
        commandInput = input

        val runBtn = TextView(this).apply {
            text = "نفّذ"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                cornerRadius = dp(999).toFloat()
                setColor(Color.parseColor("#2563EB"))
            }
            setOnClickListener { dispatchDirectCommand(input.text.toString()) }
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
            winType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        }

        try {
            wm.addView(rootBackdrop, windowParams)
            topBarWm = wm
            topBarContainer = rootBackdrop
        } catch (_: Exception) {
            orbView?.visibility = View.VISIBLE
            return
        }

        pill.translationY = -dp(90).toFloat()
        pill.alpha = 0f
        pill.animate().translationY(0f).alpha(1f).setDuration(260).start()
    }

    private fun closeTopCommandBar() {
        removeTopBar()
        orbView?.visibility = View.VISIBLE
    }

    private fun removeTopBar() {
        topBarContainer?.let { v ->
            try {
                topBarWm?.removeView(v)
            } catch (_: Exception) {
            }
        }
        topBarContainer = null
        topBarWm = null
        commandInput = null
        micStatusDot = null
    }

    private fun dispatchDirectCommand(raw: String) {
        val cmd = raw.trim()
        closeTopCommandBar()
        if (cmd.isEmpty()) return
        triggerAccessibilityCommand(cmd)
    }

    private fun triggerAccessibilityCommand(cmd: String) {
        pauseContinuousListening()
        mainHandler.postDelayed({
            val acc = VyronAccessibilityService.instance
            if (acc != null) {
                acc.executeCommand(cmd)
            } else {
                VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
                if (continuousListeningEnabled) scheduleListeningRestart(1200L)
            }
        }, 160L)
    }

    /** فلتر ذكي يفرّق بين الأوامر الحقيقية والكلام الجانبي مع الآخرين */
    private fun extractCommandOrNull(rawSpeech: String): String? {
        val cleaned = rawSpeech.trim()
        val norm = normalizeArabic(cleaned)
        if (norm.length < 2) return null

        // 1. إذا كان هناك تأكيد أمان معلق، نقبل كلمات التأكيد أو الإلغاء مباشرة
        if (VyronEventBus.pendingSensitiveTarget != null) {
            if (norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" ||
                norm == "الغاء" || norm == "لا" || norm == "توقف"
            ) {
                return cleaned
            }
        }

        // 2. إذا ذكر المستخدم اسم الوكيل (فايرون) ننفّذ ما بعده مباشرة
        for (wake in wakeWords) {
            val idx = norm.indexOf(wake)
            if (idx >= 0) {
                val after = cleaned.substring((idx + wake.length).coerceAtMost(cleaned.length)).trim()
                if (after.isNotEmpty()) return after
            }
        }

        // 3. إذا بدأت الجملة بفعل أمر واضح خاص بالتحكم في الجوال
        for (prefix in commandPrefixes) {
            if (norm == prefix || norm.startsWith("$prefix ")) {
                return cleaned
            }
        }

        // 4. أي حديث عادي آخر مع أشخاص يتم تجاهله تماماً بصمت
        return null
    }

    private fun scheduleListeningRestart(delayMs: Long) {
        if (!continuousListeningEnabled || VyronEventBus.isExecutingCommand) return
        cancelRestart()
        val r = Runnable { startContinuousListeningCycle() }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun pauseContinuousListening() {
        cancelRestart()
        stopRecognizer()
    }

    private fun startContinuousListeningCycle() {
        if (!continuousListeningEnabled || VyronEventBus.isExecutingCommand || isCurrentlyListening) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        stopRecognizer()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        isCurrentlyListening = true
        updateMicIndicator(true)

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                isCurrentlyListening = false
            }

            override fun onError(error: Int) {
                isCurrentlyListening = false
                val backoff = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 550L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1400L
                    else -> 1200L
                }
                scheduleListeningRestart(backoff)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank() && topBarContainer != null) {
                    commandInput?.setText(text)
                    commandInput?.setSelection(text.length)
                }
            }

            override fun onResults(results: Bundle?) {
                isCurrentlyListening = false
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()

                if (!spoken.isNullOrEmpty()) {
                    // إذا كان الشريط العلوي مفتوحاً عمداً من المستخدم، ننفذ الأمر مباشرة
                    val command = if (topBarContainer != null) spoken else extractCommandOrNull(spoken)
                    if (command != null) {
                        if (topBarContainer != null) closeTopCommandBar()
                        VyronEventBus.emit("heard", "سمعت أمراً: «$command»")
                        triggerAccessibilityCommand(command)
                        return
                    }
                }
                // كلام عادي غير متعلق بالأوامر ← نعود للاستماع بصمت تام
                scheduleListeningRestart(350L)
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
        try {
            recognizer.startListening(intent)
        } catch (_: Exception) {
            isCurrentlyListening = false
            scheduleListeningRestart(1500L)
        }
    }

    private fun stopRecognizer() {
        isCurrentlyListening = false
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
            setColor(if (active) Color.parseColor("#EF4444") else Color.parseColor("#64748B"))
        }
    }

    private fun normalizeArabic(input: String): String {
        return input
            .lowercase(Locale.ROOT)
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")
            .replace("ڤ", "ف")
            .replace(Regex("[\\u064B-\\u065F]"), "")
            .trim()
    }

    /** الزر العائم الزجاجي بشعار V مع نقطة حالة استماع/تنفيذ أنيقة */
    private class VyronOrbView(context: Context) : View(context) {
        private var listening = true
        private var executing = false

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2563EB")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

        fun setListeningVisual(isListening: Boolean, executing: Boolean) {
            this.listening = isListening
            this.executing = executing
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            strokePaint.strokeWidth = w * 0.085f
            strokePaint.color = if (executing) Color.parseColor("#0EA5E9") else Color.parseColor("#2563EB")

            val outer = Path().apply {
                moveTo(w * 0.28f, h * 0.30f)
                lineTo(w * 0.50f, h * 0.70f)
                lineTo(w * 0.72f, h * 0.30f)
            }
            val inner = Path().apply {
                moveTo(w * 0.39f, h * 0.30f)
                lineTo(w * 0.50f, h * 0.50f)
                lineTo(w * 0.61f, h * 0.30f)
            }
            canvas.drawPath(outer, strokePaint)
            canvas.drawPath(inner, strokePaint)

            // نقطة صغيرة جداً أسفل الشعار توضح حالة الاستماع الحي (أخضر/أزرق/رمادي)
            dotPaint.color = when {
                executing -> Color.parseColor("#F59E0B")
                listening -> Color.parseColor("#10B981")
                else -> Color.parseColor("#94A3B8")
            }
            canvas.drawCircle(w * 0.50f, h * 0.83f, w * 0.065f, dotPaint)
        }
    }
}
