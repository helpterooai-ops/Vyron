package com.vyron.vyron.bridge

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.vyron.vyron.agent.ProviderConfig
import io.flutter.plugin.common.EventChannel
import org.json.JSONArray

data class VyronRoutine(
    val trigger: String,
    val instruction: String
)

object VyronEventBus {
    private const val PREFS_NAME = "vyron_native_config_v6"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var eventSink: EventChannel.EventSink? = null

    @Volatile
    var isOverlayRunning: Boolean = false

    @Volatile
    var isExecutingCommand: Boolean = false

    @Volatile
    var pendingSensitiveTarget: String? = null

    // إعدادات المزوّد المرن (الوضع الموحد والوضع الثنائي)
    @Volatile
    var geminiApiKey: String = ""

    @Volatile
    var providerMode: String = "unified" // "unified" | "dual"

    @Volatile
    var groundingBaseUrl: String = "https://openrouter.ai/api/v1"

    @Volatile
    var groundingApiKey: String = ""

    @Volatile
    var groundingModel: String = "bytedance/ui-tars-1.5-7b"

    // إعدادات الصوت والاستماع المحلي
    @Volatile
    var wakeWordEnabled: Boolean = true

    @Volatile
    var sttProvider: String = "gemini_audio" // "gemini_audio" | "whisper_api"

    @Volatile
    var sttBaseUrl: String = "https://api.groq.com/openai/v1/audio/transcriptions"

    @Volatile
    var sttApiKey: String = ""

    @Volatile
    var sttModel: String = "whisper-large-v3-turbo"

    // إعدادات السلوك والأمان
    @Volatile
    var maxSteps: Int = 12

    @Volatile
    var mediaProtection: Boolean = true

    @Volatile
    var riskGateEnabled: Boolean = true

    @Volatile
    var whisperModeEnabled: Boolean = true

    @Volatile
    var autoListenEnabled: Boolean = true

    @Volatile
    var routines: List<VyronRoutine> = emptyList()

    // الإحصائيات
    @Volatile
    var activeModel: String = "gemini-3.5-flash"

    @Volatile
    var totalTokens: Int = 0

    @Volatile
    var totalCalls: Int = 0

    @Volatile
    var onExecutionStateChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var onConfigUpdated: (() -> Unit)? = null

    @Volatile
    var onOverlayVisibilityRequest: ((Boolean) -> Unit)? = null

    fun setOverlayHiddenForCapture(hidden: Boolean) {
        mainHandler.post {
            onOverlayVisibilityRequest?.invoke(hidden)
        }
    }

    fun toProviderConfig(): ProviderConfig = ProviderConfig(
        geminiApiKey = geminiApiKey.trim(),
        providerMode = providerMode,
        groundingBaseUrl = groundingBaseUrl.trim(),
        groundingApiKey = groundingApiKey.trim(),
        groundingModel = groundingModel.trim(),
        maxSteps = maxSteps,
        riskGateEnabled = riskGateEnabled,
        whisperModeEnabled = whisperModeEnabled
    )

    fun loadPersisted(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        geminiApiKey = prefs.getString("apiKey", "") ?: ""
        providerMode = prefs.getString("providerMode", "unified") ?: "unified"
        groundingBaseUrl = prefs.getString("groundingBaseUrl", "https://openrouter.ai/api/v1")
            ?: "https://openrouter.ai/api/v1"
        groundingApiKey = prefs.getString("groundingApiKey", "") ?: ""
        groundingModel = prefs.getString("groundingModel", "bytedance/ui-tars-1.5-7b")
            ?: "bytedance/ui-tars-1.5-7b"

        wakeWordEnabled = prefs.getBoolean("wakeWordEnabled", true)
        sttProvider = prefs.getString("sttProvider", "gemini_audio") ?: "gemini_audio"
        sttBaseUrl = prefs.getString("sttBaseUrl", "https://api.groq.com/openai/v1/audio/transcriptions")
            ?: "https://api.groq.com/openai/v1/audio/transcriptions"
        sttApiKey = prefs.getString("sttApiKey", "") ?: ""
        sttModel = prefs.getString("sttModel", "whisper-large-v3-turbo") ?: "whisper-large-v3-turbo"

        maxSteps = prefs.getInt("maxSteps", 12)
        mediaProtection = prefs.getBoolean("mediaProtection", true)
        riskGateEnabled = prefs.getBoolean("riskGate", true)
        whisperModeEnabled = prefs.getBoolean("whisperMode", true)
        autoListenEnabled = prefs.getBoolean("autoListen", true)

        activeModel = prefs.getString("activeModel", "gemini-3.5-flash") ?: "gemini-3.5-flash"
        totalTokens = prefs.getInt("totalTokens", 0)
        totalCalls = prefs.getInt("totalCalls", 0)
        routines = parseRoutines(prefs.getString("routinesJson", "[]") ?: "[]")
    }

    fun applyConfig(context: Context, args: Map<*, *>?) {
        if (args == null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()

        (args["apiKey"] as? String)?.trim()?.let {
            geminiApiKey = it
            editor.putString("apiKey", it)
        }
        (args["providerMode"] as? String)?.trim()?.let {
            providerMode = if (it == "dual") "dual" else "unified"
            editor.putString("providerMode", providerMode)
        }
        (args["groundingBaseUrl"] as? String)?.trim()?.let {
            groundingBaseUrl = it
            editor.putString("groundingBaseUrl", it)
        }
        (args["groundingApiKey"] as? String)?.trim()?.let {
            groundingApiKey = it
            editor.putString("groundingApiKey", it)
        }
        (args["groundingModel"] as? String)?.trim()?.let {
            groundingModel = it
            editor.putString("groundingModel", it)
        }
        (args["wakeWordEnabled"] as? Boolean)?.let {
            wakeWordEnabled = it
            editor.putBoolean("wakeWordEnabled", it)
        }
        (args["sttProvider"] as? String)?.trim()?.let {
            sttProvider = it
            editor.putString("sttProvider", it)
        }
        (args["sttBaseUrl"] as? String)?.trim()?.let {
            sttBaseUrl = it
            editor.putString("sttBaseUrl", it)
        }
        (args["sttApiKey"] as? String)?.trim()?.let {
            sttApiKey = it
            editor.putString("sttApiKey", it)
        }
        (args["sttModel"] as? String)?.trim()?.let {
            sttModel = it
            editor.putString("sttModel", it)
        }
        (args["maxSteps"] as? Number)?.toInt()?.let {
            maxSteps = it.coerceIn(4, 24)
            editor.putInt("maxSteps", maxSteps)
        }
        (args["mediaProtection"] as? Boolean)?.let {
            mediaProtection = it
            editor.putBoolean("mediaProtection", it)
        }
        (args["riskGate"] as? Boolean)?.let {
            riskGateEnabled = it
            editor.putBoolean("riskGate", it)
        }
        (args["whisperMode"] as? Boolean)?.let {
            whisperModeEnabled = it
            editor.putBoolean("whisperMode", it)
        }
        (args["autoListen"] as? Boolean)?.let {
            autoListenEnabled = it
            editor.putBoolean("autoListen", it)
        }
        (args["routinesJson"] as? String)?.let {
            routines = parseRoutines(it)
            editor.putString("routinesJson", it)
        }
        editor.apply()

        mainHandler.post {
            onConfigUpdated?.invoke()
        }
    }

    fun recordAiUsage(context: Context, model: String, tokens: Int) {
        if (model.isNotBlank()) activeModel = model
        if (tokens > 0) {
            totalTokens += tokens
            totalCalls += 1
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString("activeModel", activeModel)
            .putInt("totalTokens", totalTokens)
            .putInt("totalCalls", totalCalls)
            .apply()
    }

    fun resetStats(context: Context) {
        totalTokens = 0
        totalCalls = 0
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("totalTokens", 0)
            .putInt("totalCalls", 0)
            .apply()
    }

    fun setExecuting(executing: Boolean) {
        isExecutingCommand = executing
        mainHandler.post {
            onExecutionStateChanged?.invoke(executing)
        }
    }

    fun emit(
        type: String,
        message: String,
        running: Boolean = isOverlayRunning,
        tokens: Int = 0,
        model: String = ""
    ) {
        mainHandler.post {
            eventSink?.success(
                mapOf(
                    "type" to type,
                    "message" to message,
                    "running" to running,
                    "tokens" to tokens,
                    "model" to model
                )
            )
        }
    }

    private fun parseRoutines(rawJson: String): List<VyronRoutine> {
        val list = mutableListOf<VyronRoutine>()
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val trigger = obj.optString("trigger", "").trim()
                val instruction = obj.optString("instruction", "").trim()
                if (trigger.isNotEmpty() && instruction.isNotEmpty()) {
                    list.add(VyronRoutine(trigger, instruction))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }
}
