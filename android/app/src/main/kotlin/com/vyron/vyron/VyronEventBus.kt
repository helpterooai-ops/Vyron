package com.vyron.vyron

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel
import org.json.JSONArray

data class VyronRoutine(
    val trigger: String,
    val instruction: String
)

object VyronEventBus {
    private const val PREFS_NAME = "vyron_native_config"
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    var eventSink: EventChannel.EventSink? = null

    @Volatile
    var isOverlayRunning: Boolean = false

    @Volatile
    var isExecutingCommand: Boolean = false

    @Volatile
    var pendingSensitiveTarget: String? = null

    // إعدادات الذكاء الهجين والتخصيص
    @Volatile
    var geminiApiKey: String = ""

    @Volatile
    var aiMode: String = "hybrid" // hybrid | ai_only | local_only

    @Volatile
    var maxSteps: Int = 10

    @Volatile
    var typingSpeed: String = "fast" // normal | fast | ultra

    @Volatile
    var humanAppLaunch: Boolean = true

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

    // إحصائيات استهلاك التوكن
    @Volatile
    var activeModel: String = "gemini-2.5-flash-lite"

    @Volatile
    var totalTokens: Int = 0

    @Volatile
    var totalCalls: Int = 0

    @Volatile
    var onExecutionStateChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var onConfigUpdated: (() -> Unit)? = null

    fun typingDelayMs(): Long = when (typingSpeed) {
        "ultra" -> 16L
        "normal" -> 65L
        else -> 34L
    }

    fun loadPersisted(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        geminiApiKey = prefs.getString("apiKey", "") ?: ""
        aiMode = prefs.getString("aiMode", "hybrid") ?: "hybrid"
        maxSteps = prefs.getInt("maxSteps", 10)
        typingSpeed = prefs.getString("typingSpeed", "fast") ?: "fast"
        humanAppLaunch = prefs.getBoolean("humanAppLaunch", true)
        mediaProtection = prefs.getBoolean("mediaProtection", true)
        riskGateEnabled = prefs.getBoolean("riskGate", true)
        whisperModeEnabled = prefs.getBoolean("whisperMode", true)
        autoListenEnabled = prefs.getBoolean("autoListen", true)
        activeModel = prefs.getString("activeModel", "gemini-2.5-flash-lite") ?: "gemini-2.5-flash-lite"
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
        (args["aiMode"] as? String)?.let {
            aiMode = it
            editor.putString("aiMode", it)
        }
        (args["maxSteps"] as? Number)?.toInt()?.let {
            maxSteps = it.coerceIn(4, 20)
            editor.putInt("maxSteps", maxSteps)
        }
        (args["typingSpeed"] as? String)?.let {
            typingSpeed = it
            editor.putString("typingSpeed", it)
        }
        (args["humanAppLaunch"] as? Boolean)?.let {
            humanAppLaunch = it
            editor.putBoolean("humanAppLaunch", it)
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
