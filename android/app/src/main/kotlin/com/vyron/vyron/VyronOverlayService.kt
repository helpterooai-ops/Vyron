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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class VyronOverlayService : Service() {

    companion object {
        private const val CHANNEL_ID = "vyron_agent_channel"
        private const val NOTIF_ID = 4041
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceExecutor = Executors.newSingleThreadExecutor()
    private val processingAudio = AtomicBoolean(false)

    private lateinit var audioManager: AudioManager
    private var activeAudioFocusRequest: AudioFocusRequest? = null
    private var voiceEngine: VyronVoiceEngine? = null

    private var orbWm: WindowManager? = null
    private var orbView: VyronOrbView? = null

    private var topBarWm: WindowManager? = null
    private var topBarContainer: FrameLayout? = null
    private var commandInput: EditText? = null
    private var micStatusDot: View? = null

    private val mediaAppKeywords = listOf(
        "tiktok", "musically", "trill", "youtube", "instagram", "snapchat", "netflix", "twitch"
    )

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        VyronEventBus.loadPersisted(this)
        startForegroundSafe()
        showFloatingOrb()

        voiceEngine = VyronVoiceEngine(
            isMediaPlayingProvider = { isMediaAudioActiveNow() },
            onVoiceActivity = { speaking ->
                mainHandler.post {
                    orbView?.setStateVisual(
                        listening = VyronEventBus.autoListenEnabled,
                        hearing = speaking,
                        executing = VyronEventBus.isExecutingCommand
                    )
                    updateMicIndicator(speaking || VyronEventBus.autoListenEnabled)
                }
            },
            onSpeechCaptured = { wavBase64, _ ->
                handleCapturedSpeech(wavBase64)
            }
        )

        VyronEventBus.isOverlayRunning = true
        VyronEventBus.onOverlayVisibilityRequest = { hidden ->
            if (topBarContainer == null) {
                orbView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            }
        }
        VyronEventBus.onExecutionStateChanged = { executing ->
            if (executing) {
                voiceEngine?.setPaused(true)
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
                            voiceEngine?.setPaused(false)
                        }
                    }, 150L)
                }
            }
        }
        VyronEventBus.onConfigUpdated = {
            if (VyronEventBus.autoListenEnabled) {
                voiceEngine?.start()
                if (!VyronEventBus.isExecutingCommand) voiceEngine?.setPaused(false)
            } else {
                voiceEngine?.setPaused(true)
            }
            orbView?.setStateVisual(
                listening = VyronEventBus.autoListenEnabled,
                hearing = false,
                executing = VyronEventBus.isExecutingCommand
            )
        }

        if (VyronEventBus.autoListenEnabled) {
            voiceEngine?.start()
        }

        VyronEventBus.emit(
            "service_state",
            "ڤايرون جاهز بالرؤية الدقيقة والاستماع المباشر بدون لمس",
            running = true
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        VyronEventBus.onExecutionStateChanged = null
        VyronEventBus.onConfigUpdated = null
        VyronEventBus.onOverlayVisibilityRequest = null
        voiceEngine?.stop()
        voiceEngine = null
        releaseTemporaryAudioFocus()
        removeTopBar()
        removeFloatingOrb()
        VyronCursorOverlay.detach()
        VyronEventBus.isOverlayRunning = false
        VyronEventBus.emit("service_state", "تم إيقاف ڤايرون", running = false)
        super.onDestroy()
    }

    private fun handleCapturedSpeech(wavBase64: String) {
        if (VyronEventBus.isExecutingCommand) return
        if (VyronEventBus.geminiApiKey.isBlank()) {
            VyronEventBus.emit("error", "أضف مفتاح Google AI Studio في الإعدادات لتفعيل الاستماع الذكي")
            return
        }
        if (!processingAudio.compareAndSet(false, true)) return

        val forceAccept = topBarContainer != null
        val mediaPlaying = !forceAccept && VyronEventBus.mediaProtection && isMediaAudioActiveNow()

        mainHandler.post {
            orbView?.setStateVisual(listening = true, hearing = true, executing = false)
        }

        voiceExecutor.execute {
            try {
                val res = VyronAiPlanner.transcribeAndFilterVoice(
                    context = this,
                    wavBase64 = wavBase64,
                    mediaPlaying = mediaPlaying,
                    forceAccept = forceAccept
                )
                mainHandler.post {
                    if (res.accepted && res.command.isNotEmpty() && !VyronEventBus.isExecutingCommand) {
                        if (topBarContainer != null) closeTopCommandBar()
                        VyronEventBus.emit(
                            type = "heard",
                            message = "سمعت: «${res.command}»",
                            tokens = res.tokens,
                            model = res.model
                        )
                        triggerAccessibilityCommand(res.command)
                    } else {
                        orbView?.setStateVisual(
                            listening = VyronEventBus.autoListenEnabled,
                            hearing = false,
                            executing = VyronEventBus.isExecutingCommand
                        )
                    }
                }
            } finally {
                processingAudio.set(false)
            }
        }
    }

    private fun isMediaAudioActiveNow(): Boolean {
        if (audioManager.isMusicActive) return true
        val pkg = VyronAccessibilityService.instance?.currentForegroundPackage() ?: ""
        return mediaAppKeywords.any { pkg.contains(it) } &&
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
    }

    private fun requestTemporaryAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                activeAudioFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseTemporaryAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeAudioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                activeAudioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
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
            .setContentText("استماع مباشر بدون لمس — المس الزر للإيقاف الفوري أثناء التنفيذ")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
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
                        // أثناء تنفيذ مهمة: لمسة واحدة = إيقاف طارئ فوري!
                        if (VyronEventBus.isExecutingCommand) {
                            VyronAccessibilityService.instance?.cancelActiveTask("تم الإيقاف الفوري بلمسة")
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
        requestTemporaryAudioFocus()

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
                VyronEventBus.autoListenEnabled = !VyronEventBus.autoListenEnabled
                if (VyronEventBus.autoListenEnabled) {
                    voiceEngine?.start()
                    voiceEngine?.setPaused(false)
                    commandInput?.hint = "تحدّث مباشرة أو اكتب أمراً..."
                } else {
                    voiceEngine?.setPaused(true)
                    commandInput?.hint = "الاستماع متوقف — اكتب أمرك هنا"
                }
                updateMicIndicator(VyronEventBus.autoListenEnabled)
                orbView?.setStateVisual(VyronEventBus.autoListenEnabled, hearing = false, executing = false)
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
            hint = if (VyronEventBus.autoListenEnabled) "تحدّث الآن أو اكتب أمراً..." else "اكتب أمراً لڤايرون..."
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
            releaseTemporaryAudioFocus()
            orbView?.visibility = View.VISIBLE
            return
        }

        pill.translationY = -dp(90).toFloat()
        pill.alpha = 0f
        pill.animate().translationY(0f).alpha(1f).setDuration(220).start()
    }

    private fun closeTopCommandBar() {
        removeTopBar()
        releaseTemporaryAudioFocus()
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
        voiceEngine?.setPaused(true)
        mainHandler.postDelayed({
            val acc = VyronAccessibilityService.instance
            if (acc != null) {
                acc.executeCommand(cmd)
            } else {
                VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
                if (VyronEventBus.autoListenEnabled) voiceEngine?.setPaused(false)
            }
        }, 70L)
    }

    private fun updateMicIndicator(active: Boolean) {
        micStatusDot?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (active) Color.parseColor("#EF4444") else Color.parseColor("#64748B"))
        }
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
                // مربع إيقاف أحمر أنيق أثناء التنفيذ (لمسة واحدة = إيقاف طارئ)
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
