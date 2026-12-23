package com.vyron.vyron.bridge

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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import com.vyron.vyron.R
import com.vyron.vyron.accessibility.VyronAccessibilityService
import com.vyron.vyron.accessibility.VyronCursorOverlay
import com.vyron.vyron.agent.AgentEventListener
import com.vyron.vyron.agent.AgentOrchestrator
import com.vyron.vyron.agent.DualModelProvider
import com.vyron.vyron.agent.GeminiUnifiedProvider
import com.vyron.vyron.agent.ProviderConfig
import com.vyron.vyron.agent.VisionAgentProvider
import com.vyron.vyron.audio.ContinuousVoicePipeline
import java.util.Locale
import kotlin.math.abs

class VyronOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "vyron_agent_channel"
        private const val NOTIF_ID = 4041
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private var voicePipeline: ContinuousVoicePipeline? = null
    private var orchestrator: AgentOrchestrator? = null
    private var orchestratorServiceRef: VyronAccessibilityService? = null

    private var orbWm: WindowManager? = null
    private var orbView: VyronOrbView? = null

    private var topBarWm: WindowManager? = null
    private var topBarContainer: FrameLayout? = null
    private var commandInput: EditText? = null
    private var micStatusDot: View? = null

    override fun onCreate() {
        super.onCreate()
        VyronEventBus.loadPersisted(this)
        startForegroundSafe()
        showFloatingOrb()

        // ربط خطافات خدمة إمكانية الوصول بالـ AgentOrchestrator وإخفاء الـ Overlay الفوري
        VyronAccessibilityService.overlayHideCallback = { hidden ->
            setOverlaysHiddenImmediate(hidden)
        }
        VyronAccessibilityService.onCommandDispatch = { accService, rawCmd ->
            dispatchGoalToOrchestrator(accService, rawCmd)
        }
        VyronAccessibilityService.onCancelRequested = { reason ->
            orchestrator?.cancel(reason)
        }

        // تهيئة خط أنابيب الاستماع الصوتي العربي المستمر
        voicePipeline = ContinuousVoicePipeline(
            context = applicationContext,
            onStateVisualChanged = { listening, hearing ->
                mainHandler.post {
                    orbView?.setStateVisual(
                        listening = listening && VyronEventBus.autoListenEnabled,
                        hearing = hearing,
                        executing = VyronEventBus.isExecutingCommand
                    )
                    updateMicIndicator(hearing || (listening && VyronEventBus.autoListenEnabled))
                }
            },
            onCommandTranscribed = { transcript, tokens, model ->
                if (tokens > 0) {
                    VyronEventBus.recordAiUsage(applicationContext, model, tokens)
                }
                mainHandler.post {
                    if (topBarContainer != null) closeTopCommandBar()
                    VyronEventBus.emit(
                        type = "heard",
                        message = "سمعت: «$transcript»",
                        tokens = tokens,
                        model = model
                    )
                    val acc = VyronAccessibilityService.instance
                    if (acc != null) {
                        acc.executeCommand(transcript)
                    } else {
                        VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
                    }
                }
            }
        )

        VyronEventBus.isOverlayRunning = true
        VyronEventBus.onOverlayVisibilityRequest = { hidden -> setOverlaysHiddenImmediate(hidden) }
        VyronEventBus.onExecutionStateChanged = { executing ->
            if (executing) {
                voicePipeline?.setPaused(true)
                orbView?.setStateVisual(listening = false, hearing = false, executing = true)
            } else {
                orbView?.setStateVisual(
                    listening = VyronEventBus.autoListenEnabled,
                    hearing = false,
                    executing = false
                )
                if (VyronEventBus.autoListenEnabled) {
                    mainHandler.postDelayed({
                        if (!VyronEventBus.isExecutingCommand && VyronEventBus.autoListenEnabled) {
                            voicePipeline?.setPaused(false)
                        }
                    }, 180L)
                }
            }
        }
        VyronEventBus.onConfigUpdated = {
            if (VyronEventBus.autoListenEnabled) {
                voicePipeline?.start()
                if (!VyronEventBus.isExecutingCommand) voicePipeline?.setPaused(false)
            } else {
                voicePipeline?.setPaused(true)
            }
            orbView?.setStateVisual(
                listening = VyronEventBus.autoListenEnabled,
                hearing = false,
                executing = VyronEventBus.isExecutingCommand
            )
        }

        if (VyronEventBus.autoListenEnabled) {
            voicePipeline?.start()
        }

        VyronEventBus.emit(
            "service_state",
            "ڤايرون v6.0 نشط (رؤية نظيفة + Reflector + صوت محلي)",
            running = true
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        VyronEventBus.onExecutionStateChanged = null
        VyronEventBus.onConfigUpdated = null
        VyronEventBus.onOverlayVisibilityRequest = null
        VyronAccessibilityService.overlayHideCallback = null
        VyronAccessibilityService.onCommandDispatch = null
        VyronAccessibilityService.onCancelRequested = null

        orchestrator?.cancel("تم إيقاف خدمة ڤايرون")
        orchestrator = null
        orchestratorServiceRef = null

        voicePipeline?.stop()
        voicePipeline = null

        removeTopBar()
        removeFloatingOrb()
        VyronCursorOverlay.detach()
        VyronEventBus.isOverlayRunning = false
        VyronEventBus.emit("service_state", "تم إيقاف ڤايرون", running = false)
        super.onDestroy()
    }

    private fun getOrCreateOrchestrator(accService: VyronAccessibilityService): AgentOrchestrator {
        val current = orchestrator
        if (current != null && orchestratorServiceRef === accService) {
            return current
        }

        val created = AgentOrchestrator(
            service = accService,
            providerFactory = { cfg -> buildVisionProvider(cfg) },
            configProvider = { VyronEventBus.toProviderConfig() },
            listener = object : AgentEventListener {
                override fun onAgentEvent(type: String, message: String, tokens: Int, model: String) {
                    if (tokens > 0 || model.isNotBlank()) {
                        VyronEventBus.recordAiUsage(applicationContext, model, tokens)
                    }
                    VyronEventBus.emit(type = type, message = message, tokens = tokens, model = model)
                }

                override fun onExecutionStateChanged(executing: Boolean) {
                    VyronEventBus.setExecuting(executing)
                }

                override fun onSensitiveGatePaused(label: String, x: Float, y: Float) {
                    VyronEventBus.pendingSensitiveTarget = label
                }

                override fun onSensitiveGateCleared() {
                    VyronEventBus.pendingSensitiveTarget = null
                }

                override fun onSpeakBrief(text: String) {
                    accService.speakBrief(text, VyronEventBus.whisperModeEnabled)
                }
            }
        )
        orchestrator = created
        orchestratorServiceRef = accService
        return created
    }

    private fun buildVisionProvider(config: ProviderConfig): VisionAgentProvider {
        val gemini = GeminiUnifiedProvider(applicationContext, config.geminiApiKey)
        return if (config.providerMode == "dual" &&
            config.groundingBaseUrl.isNotBlank() &&
            config.groundingModel.isNotBlank()
        ) {
            DualModelProvider(
                plannerAndReflector = gemini,
                groundingBaseUrl = config.groundingBaseUrl,
                groundingApiKey = config.groundingApiKey,
                groundingModel = config.groundingModel
            )
        } else {
            gemini
        }
    }

    private fun dispatchGoalToOrchestrator(accService: VyronAccessibilityService, rawCmd: String) {
        val expanded = expandRoutineIfMatched(rawCmd.trim())
        val norm = normalizeArabic(expanded)
        if (norm.isEmpty()) return

        // أوامر النظام الفورية الصرفة (0 توكن) بدون أي قواعد مخصصة لتطبيقات معينة
        when (norm) {
            "رجوع", "ارجع" -> {
                accService.actionExecutor.performBack()
                VyronEventBus.emit("action", "رجوع")
                return
            }
            "الرئيسيه", "الهوم", "الشاشه الرئيسيه" -> {
                accService.actionExecutor.performHome()
                VyronEventBus.emit("action", "الشاشة الرئيسية")
                return
            }
            "الاشعارات", "افتح الاشعارات" -> {
                accService.actionExecutor.performNotifications()
                VyronEventBus.emit("action", "الإشعارات")
                return
            }
            "التطبيقات الاخيره", "الاخيره" -> {
                accService.actionExecutor.performRecents()
                VyronEventBus.emit("action", "التطبيقات الأخيرة")
                return
            }
        }

        getOrCreateOrchestrator(accService).startGoal(expanded)
    }

    private fun expandRoutineIfMatched(input: String): String {
        val normInput = normalizeArabic(input)
        for (r in VyronEventBus.routines) {
            val trig = normalizeArabic(r.trigger)
            if (trig.isNotEmpty() && (normInput == trig || normInput.contains(trig))) {
                VyronEventBus.emit("routine", "تشغيل اختصار «${r.trigger}»")
                return r.instruction
            }
        }
        return input
    }

    private fun setOverlaysHiddenImmediate(hidden: Boolean) {
        mainHandler.post {
            if (topBarContainer == null) {
                orbView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            } else {
                topBarContainer?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            }
        }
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
            .setContentTitle("ڤايرون نشط")
            .setContentText("رؤية نظيفة + استماع محلي بدون لمس")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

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

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun showFloatingOrb() {
        if (orbView != null) return

        val (wm, winType) = resolveOverlayHost()
        val size = dp(46)
        val orb = VyronOrbView(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(226, 244, 248, 255))
                setStroke(dp(1), Color.argb(245, 255, 255, 255))
            }
            elevation = dp(10).toFloat()
            setStateVisual(listening = VyronEventBus.autoListenEnabled, hearing = false, executing = false)
        }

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
                    v.animate().scaleX(0.91f).scaleY(0.91f).setDuration(100).start()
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
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (!moved) {
                        if (VyronEventBus.isExecutingCommand) {
                            orchestrator?.cancel("تم الإيقاف الفوري بلمسة")
                        } else {
                            openTopCommandBar()
                        }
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
                setColor(Color.argb(240, 245, 249, 255))
                setStroke(dp(1), Color.argb(250, 255, 255, 255))
            }
            setOnClickListener { }
        }

        val micBtn = FrameLayout(this).apply {
            val s = dp(38)
            layoutParams = LinearLayout.LayoutParams(s, s)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(42, 37, 99, 235))
                setStroke(dp(1), Color.argb(110, 37, 99, 235))
            }
            setOnClickListener {
                voicePipeline?.start()
                voicePipeline?.setPaused(false)
                voicePipeline?.triggerImmediateCapture()
                commandInput?.hint = "تحدّث الآن (Silero VAD نشط)..."
                updateMicIndicator(true)
            }
        }

        val dot = View(this).apply {
            val d = dp(12)
            layoutParams = FrameLayout.LayoutParams(d, d, Gravity.CENTER)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(
                    if (VyronEventBus.autoListenEnabled) Color.parseColor("#EF4444")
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
            hint = "اكتب أمراً أو اضغط الميكروفون..."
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
        pill.animate().translationY(0f).alpha(1f).setDuration(220).start()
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
        val acc = VyronAccessibilityService.instance
        if (acc != null) {
            acc.executeCommand(cmd)
        } else {
            VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
        }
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

    private class VyronOrbView(context: Context) : View(context) {
        private var listening = true
        private var hearing = false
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

        fun setStateVisual(listening: Boolean, hearing: Boolean, executing: Boolean) {
            this.listening = listening
            this.hearing = hearing
            this.executing = executing
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()

            if (executing) {
                dotPaint.color = Color.parseColor("#DC2626")
                val pad = w * 0.34f
                canvas.drawRoundRect(pad, pad, w - pad, h - pad, w * 0.08f, w * 0.08f, dotPaint)
                return
            }

            val accent = if (hearing) Color.parseColor("#10B981") else Color.parseColor("#2563EB")
            strokePaint.strokeWidth = w * 0.082f
            strokePaint.color = accent

            val outer = Path().apply {
                moveTo(w * 0.26f, h * 0.30f)
                lineTo(w * 0.50f, h * 0.72f)
                lineTo(w * 0.74f, h * 0.30f)
            }
            val inner = Path().apply {
                moveTo(w * 0.39f, h * 0.30f)
                lineTo(w * 0.50f, h * 0.50f)
                lineTo(w * 0.61f, h * 0.30f)
            }
            canvas.drawPath(outer, strokePaint)
            canvas.drawPath(inner, strokePaint)

            dotPaint.color = accent
            canvas.drawCircle(w * 0.50f, h * 0.28f, w * 0.048f, dotPaint)

            dotPaint.color = when {
                hearing -> Color.parseColor("#EF4444")
                listening -> Color.parseColor("#10B981")
                else -> Color.parseColor("#94A3B8")
            }
            canvas.drawCircle(w * 0.50f, h * 0.85f, w * 0.062f, dotPaint)
        }
    }
}
