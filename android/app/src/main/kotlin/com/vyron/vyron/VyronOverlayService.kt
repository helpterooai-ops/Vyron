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
    private lateinit var audioManager: AudioManager
    private var activeAudioFocusRequest: AudioFocusRequest? = null

    private var orbWm: WindowManager? = null
    private var orbView: VyronOrbView? = null

    private var topBarWm: WindowManager? = null
    private var topBarContainer: FrameLayout? = null
    private var commandInput: EditText? = null
    private var micStatusDot: View? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListeningActive = false
    private var sessionHandled = false
    private var restartRunnable: Runnable? = null
    private var partialCommitRunnable: Runnable? = null

    private var latestPartialText = ""
    private var latestPartialTime = 0L

    private val wakeWords = listOf(
        "يا فايرون", "يا فيرون", "يا بايرون",
        "فايرون", "فيرون", "بايرون", "فايرن"
    )

    private val mediaAppKeywords = listOf(
        "tiktok", "musically", "trill", "youtube", "instagram", "snapchat", "netflix", "twitch"
    )

    private val commandPrefixes = listOf(
        "افتح", "شغل", "ادخل", "روح", "ابحث", "بحث", "دور",
        "اكتب", "سجل", "علق", "تعليق", "رد على", "كلم", "راسل", "اتصل",
        "اضغط", "انقر", "دوس", "ارسل", "ارسال", "احذف", "امسح",
        "انكش", "قلب", "مرر", "سوي", "حط", "اعجاب", "لايك", "كبر",
        "الفيديو", "اللي بعده", "اللي قبله", "التالي", "السابق",
        "انزل", "اطلع", "اسحب", "رجوع", "ارجع", "الرئيسيه", "الهوم",
        "الشاشه الرئيسيه", "الاشعارات", "الاخيره", "توقف", "وقف", "شوف", "اقرا"
    )

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        VyronEventBus.loadPersisted(this)
        startForegroundSafe()
        showFloatingOrb()

        VyronEventBus.isOverlayRunning = true
        VyronEventBus.onExecutionStateChanged = { executing ->
            if (executing) {
                pauseListening()
                orbView?.setStateVisual(listening = false, executing = true)
            } else {
                orbView?.setStateVisual(listening = VyronEventBus.autoListenEnabled, executing = false)
                if (VyronEventBus.autoListenEnabled) {
                    scheduleRestart(180L)
                }
            }
        }
        VyronEventBus.onConfigUpdated = {
            if (VyronEventBus.autoListenEnabled && !VyronEventBus.isExecutingCommand) {
                orbView?.setStateVisual(listening = true, executing = false)
                scheduleRestart(100L)
            } else if (!VyronEventBus.autoListenEnabled) {
                pauseListening()
                orbView?.setStateVisual(listening = false, executing = false)
            }
        }

        VyronEventBus.emit(
            "service_state",
            "ڤايرون نشط ومستعد لاستقبال أوامرك مباشرة",
            running = true
        )

        if (VyronEventBus.autoListenEnabled) {
            ensureRecognizerReady()
            scheduleRestart(150L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        VyronEventBus.onExecutionStateChanged = null
        VyronEventBus.onConfigUpdated = null
        cancelRestart()
        cancelPartialCommit()
        destroyRecognizer()
        releaseTemporaryAudioFocus()
        removeTopBar()
        removeFloatingOrb()
        VyronCursorOverlay.detach()
        VyronEventBus.isOverlayRunning = false
        VyronEventBus.emit("service_state", "تم إيقاف ڤايرون", running = false)
        super.onDestroy()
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
            .setContentText("تحدّث بأمرك مباشرة في أي تطبيق")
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
            setStateVisual(listening = VyronEventBus.autoListenEnabled, executing = false)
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
                    if (!moved) openTopCommandBar()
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
                    commandInput?.hint = "يستمع الآن... تحدّث أو اكتب أمراً"
                    scheduleRestart(70L)
                } else {
                    pauseListening()
                    commandInput?.hint = "الاستماع متوقف — اكتب أمرك هنا"
                }
                updateMicIndicator(VyronEventBus.autoListenEnabled)
                orbView?.setStateVisual(VyronEventBus.autoListenEnabled, executing = false)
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

        pauseListening()
        if (VyronEventBus.autoListenEnabled) {
            scheduleRestart(70L)
        }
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
        pauseListening()
        mainHandler.postDelayed({
            val acc = VyronAccessibilityService.instance
            if (acc != null) {
                acc.executeCommand(cmd)
            } else {
                VyronEventBus.emit("error", "فعّل صلاحية إمكانية الوصول لڤايرون أولاً")
                if (VyronEventBus.autoListenEnabled) scheduleRestart(800L)
            }
        }, 90L)
    }

    private fun extractCommandOrNull(rawSpeech: String): String? {
        val cleaned = rawSpeech.trim()
        val norm = normalizeArabic(cleaned)
        if (norm.length < 2) return null

        if (VyronEventBus.pendingSensitiveTarget != null) {
            if (norm == "تاكيد" || norm == "نعم" || norm == "تم" || norm == "موافق" ||
                norm == "الغاء" || norm == "لا" || norm == "توقف"
            ) {
                return cleaned
            }
        }

        val afterWake = extractAfterWakeWord(cleaned, norm)
        if (afterWake != null) {
            return afterWake
        }

        // حماية صوت الوسائط: أثناء تشغيل تيك توك أو يوتيوب لا يستمع إلا لكلمة النداء «ڤايرون»
        if (VyronEventBus.mediaProtection && isMediaAudioActiveNow()) {
            return null
        }

        if (norm.split(Regex("\\s+")).size > 24) {
            return null
        }

        for (routine in VyronEventBus.routines) {
            val trig = normalizeArabic(routine.trigger)
            if (trig.isNotEmpty() && (norm == trig || norm.contains(trig))) {
                return cleaned
            }
        }

        for (prefix in commandPrefixes) {
            if (norm == prefix || norm.startsWith("$prefix ")) {
                return cleaned
            }
        }

        return null
    }

    private fun extractAfterWakeWord(original: String, norm: String): String? {
        val origWords = original.trim().split(Regex("\\s+"))
        val normWords = norm.trim().split(Regex("\\s+"))
        val count = minOf(origWords.size, normWords.size)

        for (i in 0 until count) {
            val w = normWords[i]
            val twoWords = if (i + 1 < count) "$w ${normWords[i + 1]}" else ""
            if (wakeWords.any { it == twoWords }) {
                val rest = origWords.drop(i + 2).joinToString(" ").trim()
                if (rest.isNotEmpty()) return rest
            } else if (wakeWords.any { it == w }) {
                val rest = origWords.drop(i + 1).joinToString(" ").trim()
                if (rest.isNotEmpty()) return rest
            }
        }
        return null
    }

    private fun ensureRecognizerReady() {
        if (speechRecognizer != null) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return

        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                sessionHandled = false
                latestPartialText = ""
                cancelPartialCommit()
                updateMicIndicator(true)
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                isListeningActive = false
            }

            override fun onError(error: Int) {
                isListeningActive = false
                cancelPartialCommit()
                if (sessionHandled) return

                val rescued = latestPartialText.trim()
                val ageMs = System.currentTimeMillis() - latestPartialTime
                latestPartialText = ""
                if (rescued.isNotEmpty() && ageMs < 2400L &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    if (processSpokenText(rescued)) return
                }

                val delay = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 90L
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 400L
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_AUDIO,
                    SpeechRecognizer.ERROR_SERVER -> {
                        destroyRecognizer()
                        600L
                    }
                    else -> 450L
                }
                scheduleRestart(delay)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionHandled) return
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!text.isNullOrEmpty() && text != latestPartialText) {
                    latestPartialText = text
                    latestPartialTime = System.currentTimeMillis()
                    if (topBarContainer != null) {
                        commandInput?.setText(text)
                        commandInput?.setSelection(text.length)
                    }
                    // مؤقت استقرار ذكي (850ms): ينفّذ الأمر بسرعة فور توقفك عن الكلام بدون انتظار مهلة النظام الطويلة
                    schedulePartialCommit(text)
                }
            }

            override fun onResults(results: Bundle?) {
                isListeningActive = false
                cancelPartialCommit()
                if (sessionHandled) return

                val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                val confidence = if (scores != null && scores.isNotEmpty()) scores[0] else 1.0f
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    ?: latestPartialText.trim()
                latestPartialText = ""

                // تجاهل الضجة والأصوات غير الواضحة منخفضة الثقة
                if (spoken.isNotEmpty() && (confidence < 0f || confidence >= 0.42f)) {
                    if (processSpokenText(spoken)) return
                }
                scheduleRestart(80L)
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = recognizer
    }

    private fun schedulePartialCommit(candidateText: String) {
        cancelPartialCommit()
        val cmd = if (topBarContainer != null) candidateText else extractCommandOrNull(candidateText)
        if (cmd == null) return

        val r = Runnable {
            if (!sessionHandled && candidateText == latestPartialText) {
                if (processSpokenText(candidateText)) {
                    try {
                        speechRecognizer?.stopListening()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        partialCommitRunnable = r
        mainHandler.postDelayed(r, 850L)
    }

    private fun cancelPartialCommit() {
        partialCommitRunnable?.let { mainHandler.removeCallbacks(it) }
        partialCommitRunnable = null
    }

    private fun processSpokenText(spoken: String): Boolean {
        if (sessionHandled) return false
        val cmd = if (topBarContainer != null) spoken else extractCommandOrNull(spoken)
        if (cmd != null) {
            sessionHandled = true
            cancelPartialCommit()
            if (topBarContainer != null) closeTopCommandBar()
            VyronEventBus.emit("heard", "سمعت: «$cmd»")
            triggerAccessibilityCommand(cmd)
            return true
        }
        return false
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!VyronEventBus.autoListenEnabled || VyronEventBus.isExecutingCommand) return
        cancelRestart()
        val r = Runnable { startListeningNow() }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun pauseListening() {
        cancelRestart()
        cancelPartialCommit()
        isListeningActive = false
        latestPartialText = ""
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
        updateMicIndicator(false)
    }

    private fun destroyRecognizer() {
        cancelPartialCommit()
        isListeningActive = false
        latestPartialText = ""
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

    private fun startListeningNow() {
        if (!VyronEventBus.autoListenEnabled || VyronEventBus.isExecutingCommand || isListeningActive) return
        ensureRecognizerReady()
        val recognizer = speechRecognizer ?: return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-SA")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // استجابة خفيفة وسريعة بدون إبقاء الميكروفون مفتوحاً للضجة بعد انتهاء كلامك
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 550L)
        }

        try {
            sessionHandled = false
            isListeningActive = true
            recognizer.startListening(intent)
        } catch (_: Exception) {
            isListeningActive = false
            destroyRecognizer()
            scheduleRestart(600L)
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

        fun setStateVisual(listening: Boolean, executing: Boolean) {
            this.listening = listening
            this.executing = executing
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val accent = if (executing) Color.parseColor("#0EA5E9") else Color.parseColor("#2563EB")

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
                executing -> Color.parseColor("#F59E0B")
                listening -> Color.parseColor("#10B981")
                else -> Color.parseColor("#94A3B8")
            }
            canvas.drawCircle(w * 0.50f, h * 0.85f, w * 0.06f, dotPaint)
        }
    }
}
