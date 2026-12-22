package com.vyron.vyron

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class VyronAiDecision(
    val action: String, // tap | type | open | swipe | dtap | back | home | wait | done | error
    val targetId: Int = -1, // رقم Set-of-Mark الدقيق
    val x: Int = -1,        // إحداثية احتياطية فقط للوحة الفيديو أو النقر المزدوج
    val y: Int = -1,
    val text: String = "",
    val submit: Boolean = false,
    val direction: String = "up",
    val isRisk: Boolean = false,
    val summary: String = "",
    val remainingPlan: String = "",
    val modelUsed: String = "",
    val tokensUsed: Int = 0
)

data class VoiceFilterResult(
    val accepted: Boolean,
    val command: String = "",
    val tokens: Int = 0,
    val model: String = ""
)

data class ApiTestResult(
    val ok: Boolean,
    val message: String,
    val model: String = ""
)

object VyronAiPlanner {

    private const val CACHE_PREFS = "vyron_planner_cache_v5"
    private const val PROVIDER_STUDIO = "ai_studio"
    private const val PROVIDER_VERTEX_V1 = "vertex_v1"
    private const val PROVIDER_VERTEX_BETA = "vertex_v1beta1"

    private val STUDIO_VISION_FALLBACK = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-3-flash-preview"
    )

    private val VERTEX_FALLBACK = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite"
    )

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()
    private val modelsWithoutThinkingBudget = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var cachedProvider: String = ""

    @Volatile
    private var cachedModels: List<String> = emptyList()

    private const val VISION_SYSTEM_PROMPT =
        "You are Vyron, a strict precision Android agent using Set-of-Mark visual grounding.\n" +
        "The screenshot has numbered boxes [1],[2],[3]... ONLY on visible clickable/editable elements (green=input, red=button/card). The Legend lists ID|Type|Label.\n" +
        "Return ONLY 1 raw JSON object (no markdown):\n" +
        "{\"a\":\"open\",\"v\":\"AppName\",\"p\":\"remaining\",\"s\":\"فتح التطبيق\"} (Use FIRST if user wants an app != CurrentApp)\n" +
        "{\"a\":\"tap\",\"id\":NUMBER,\"r\":0,\"p\":\"remaining\",\"s\":\"وصف قصير\"} (MUST pick exact numbered 'id' from boxes/Legend. NEVER invent coordinates in empty space or top bar! Use \"x\":500,\"y\":200 ONLY to tap a blank video player canvas to show controls. Set r=1 ONLY for irreversible Send/Delete/Pay/Call)\n" +
        "{\"a\":\"type\",\"id\":NUMBER,\"t\":\"exact text\",\"g\":1,\"p\":\"remaining\",\"s\":\"كتابة\"} (green input box id; g=1 submit/search, g=0 keep)\n" +
        "{\"a\":\"swipe\",\"d\":\"up|down|left|right\",\"p\":\"remaining\",\"s\":\"تمرير\"} (up=scroll down/next video; down=scroll up to reveal hidden search bar)\n" +
        "{\"a\":\"dtap\",\"x\":500,\"y\":500,\"p\":\"remaining\",\"s\":\"إعجاب\"}\n" +
        "{\"a\":\"back\",\"p\":\"remaining\",\"s\":\"رجوع\"} | {\"a\":\"home\",\"p\":\"remaining\",\"s\":\"الرئيسية\"} | {\"a\":\"wait\",\"p\":\"loading\",\"s\":\"انتظار\"} | {\"a\":\"done\",\"p\":\"\",\"s\":\"تم\"}\n" +
        "STRICT PRECISION RULES:\n" +
        "1. NEVER repeat an action that gave NO_CHANGE in History. If stuck or target isn't visible, swipe or emit 'done'—NEVER spam random taps.\n" +
        "2. Search suggestions screen (TikTok/YouTube): if query is ALREADY typed in the search box, tap the visible red 'بحث'/'Search' button ID OR the matching suggestion text ID—NEVER tap clear (X), back arrow, or history arrow!\n" +
        "3. If a search bar is scrolled away on YouTube home, swipe 'down' first.\n" +
        "4. YouTube channel latest video: search -> tap CHANNEL card (avatar + subscribers) -> tap 'الفيديوهات'/'Videos' tab -> tap FIRST video -> for fullscreen, tap video player center (x:500,y:200) if controls hidden, then tap Fullscreen icon ID.\n" +
        "5. Emit 'done' as soon as EVERY part of Goal is visibly completed."

    private fun buildEndpoint(provider: String, model: String, apiKey: String): String {
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        return when (provider) {
            PROVIDER_VERTEX_V1 ->
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$encodedKey"
            PROVIDER_VERTEX_BETA ->
                "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/$model:generateContent?key=$encodedKey"
            else ->
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        }
    }

    private fun saveCache(context: Context, provider: String, models: List<String>) {
        cachedProvider = provider
        cachedModels = models
        context.applicationContext
            .getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("provider", provider)
            .putString("models", models.joinToString(","))
            .apply()
    }

    private fun loadCacheIfNeeded(context: Context) {
        if (cachedProvider.isNotEmpty() && cachedModels.isNotEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        val savedProvider = prefs.getString("provider", "") ?: ""
        val savedModels = (prefs.getString("models", "") ?: "")
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (savedProvider.isNotEmpty() && savedModels.isNotEmpty()) {
            cachedProvider = savedProvider
            cachedModels = savedModels
        } else {
            cachedProvider = PROVIDER_STUDIO
            cachedModels = STUDIO_VISION_FALLBACK
        }
    }

    fun testConnection(context: Context, rawKey: String): ApiTestResult {
        val apiKey = rawKey.trim()
        if (apiKey.isEmpty()) return ApiTestResult(false, "أدخل مفتاح API أولاً")

        modelCooldownUntil.clear()
        var studioError = ""

        val discovery = fetchAiStudioModels(apiKey)
        val candidates = if (discovery.models.isNotEmpty()) discovery.models else STUDIO_VISION_FALLBACK
        if (discovery.errorMessage.isNotBlank()) {
            studioError = "AI Studio (${discovery.httpCode}): ${discovery.errorMessage}"
        }

        if (!discovery.authFailed) {
            for (model in candidates) {
                val res = executeMultimodalCall(
                    provider = PROVIDER_STUDIO,
                    model = model,
                    apiKey = apiKey,
                    parts = JSONArray().put(JSONObject().put("text", "Reply OK")),
                    maxOutputTokens = 20,
                    jsonMode = false
                )
                when (res.status) {
                    CallStatus.SUCCESS -> {
                        val ordered = listOf(model) + candidates.filter { it != model }
                        saveCache(context, PROVIDER_STUDIO, ordered)
                        VyronEventBus.recordAiUsage(context, model, res.tokens)
                        return ApiTestResult(
                            ok = true,
                            message = "تم الاتصال بنجاح عبر Google AI Studio — الرؤية الدقيقة جاهزة",
                            model = model
                        )
                    }
                    CallStatus.RATE_LIMITED -> {
                        val ordered = listOf(model) + candidates.filter { it != model }
                        saveCache(context, PROVIDER_STUDIO, ordered)
                        return ApiTestResult(
                            ok = true,
                            message = "المفتاح متصل عبر Google AI Studio (ضغط مؤقت، سيتبدّل تلقائياً)",
                            model = model
                        )
                    }
                    CallStatus.AUTH_ERROR -> {
                        studioError = "AI Studio (${res.httpCode}): ${res.errorMessage}"
                        break
                    }
                    else -> {
                        if (studioError.isEmpty() && res.errorMessage.isNotBlank()) {
                            studioError = "AI Studio (${res.httpCode}): ${res.errorMessage}"
                        }
                    }
                }
            }
        }

        var vertexError = ""
        if (apiKey.startsWith("AQ.")) {
            for (provider in listOf(PROVIDER_VERTEX_V1, PROVIDER_VERTEX_BETA)) {
                for (model in VERTEX_FALLBACK) {
                    val res = executeMultimodalCall(
                        provider = provider,
                        model = model,
                        apiKey = apiKey,
                        parts = JSONArray().put(JSONObject().put("text", "Reply OK")),
                        maxOutputTokens = 20,
                        jsonMode = false
                    )
                    if (res.status == CallStatus.SUCCESS) {
                        val ordered = listOf(model) + VERTEX_FALLBACK.filter { it != model }
                        saveCache(context, provider, ordered)
                        VyronEventBus.recordAiUsage(context, model, res.tokens)
                        return ApiTestResult(
                            ok = true,
                            message = "تم الاتصال بنجاح عبر Vertex AI — الرؤية الدقيقة جاهزة",
                            model = model
                        )
                    } else if (res.status == CallStatus.AUTH_ERROR) {
                        vertexError = "Vertex AI (${res.httpCode}): ${res.errorMessage}"
                        break
                    }
                }
                if (vertexError.isNotEmpty()) break
            }
        }

        val reason = studioError.ifEmpty { vertexError.ifEmpty { "تعذّر الاتصال بخوادم Google" } }
        return ApiTestResult(false, "فشل التحقق: $reason")
    }

    fun transcribeAndFilterVoice(
        context: Context,
        wavBase64: String,
        mediaPlaying: Boolean,
        forceAccept: Boolean
    ): VoiceFilterResult {
        val apiKey = VyronEventBus.geminiApiKey.trim()
        if (apiKey.isEmpty()) return VoiceFilterResult(false)

        loadCacheIfNeeded(context)

        val routinesHint = VyronEventBus.routines
            .take(6)
            .joinToString(", ") { it.trigger }

        val instruction = buildString {
            append("Listen to this Arabic/English phone user audio and return ONLY JSON: {\"ok\":1,\"c\":\"clean command\"} or {\"ok\":0,\"c\":\"\"}.\n")
            if (forceAccept) {
                append("User intentionally opened command bar: transcribe the phone command cleanly into 'c' with ok=1 unless silent/noise.\n")
            } else if (mediaPlaying) {
                append("IMPORTANT: Video/TikTok/YouTube media audio is playing! Set ok=0 for ANY video speech, music, or narration. Set ok=1 ONLY if the user clearly addresses the assistant ('فايرون'/'يا فايرون') OR issues a crisp direct phone-control command clearly spoken to the device; strip the wake word 'فايرون' from 'c'.\n")
            } else {
                append("Set ok=1 ONLY if the speaker gives an actionable phone command (open app, search, channel, scroll, like, comment, write, call, back, confirm/cancel, or user shortcut). Strip wake word 'فايرون' if present. Set ok=0 for casual conversation with other people, background TV, coughing, or unclear noise.\n")
            }
            if (routinesHint.isNotBlank()) {
                append("User shortcuts: $routinesHint.\n")
            }
            append("Preserve exact channel/person/app names accurately (Arabic or English).")
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", wavBase64)
                )
            )

        val provider = cachedProvider.ifEmpty { PROVIDER_STUDIO }
        val baseModels = if (cachedModels.isNotEmpty()) cachedModels else STUDIO_VISION_FALLBACK
        val audioModels = baseModels.sortedBy { if (it.contains("flash-lite", true)) 0 else 1 }
        val now = System.currentTimeMillis()

        for (model in audioModels) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue
            val res = executeMultimodalCall(
                provider = provider,
                model = model,
                apiKey = apiKey,
                parts = parts,
                maxOutputTokens = 96,
                jsonMode = true
            )
            when (res.status) {
                CallStatus.SUCCESS -> {
                    VyronEventBus.recordAiUsage(context, model, res.tokens)
                    return parseVoiceJson(res.rawText, model, res.tokens)
                }
                CallStatus.RATE_LIMITED -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                }
                CallStatus.MODEL_UNAVAILABLE -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                }
                else -> break
            }
        }
        return VoiceFilterResult(false)
    }

    fun planNextStepWithVision(
        context: Context,
        goal: String,
        annotatedScreenshotBase64: String?,
        currentApp: String,
        elementsLegend: String,
        recentHistory: List<String>,
        remainingPlan: String,
        isLandscape: Boolean
    ): VyronAiDecision {
        val apiKey = VyronEventBus.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            return VyronAiDecision(action = "error", summary = "أضف مفتاح الذكاء في الإعدادات أولاً")
        }

        loadCacheIfNeeded(context)

        val historyText = if (recentHistory.isEmpty()) "none" else recentHistory.takeLast(5).joinToString(" -> ")
        val orient = if (isLandscape) "LANDSCAPE" else "PORTRAIT"
        val prompt = buildString {
            append(VISION_SYSTEM_PROMPT)
            append("\n\nGoal: ").append(goal)
            append("\nCurrentApp: ").append(currentApp).append(" (").append(orient).append(')')
            if (remainingPlan.isNotBlank()) append("\nRemainingPlan: ").append(remainingPlan)
            append("\nHistory: ").append(historyText)
            if (elementsLegend.isNotBlank()) {
                append("\nClickable Elements Legend:\n").append(elementsLegend)
            }
        }

        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!annotatedScreenshotBase64.isNullOrEmpty()) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", annotatedScreenshotBase64)
                )
            )
        }

        val provider = cachedProvider.ifEmpty { PROVIDER_STUDIO }
        val visionModels = if (cachedModels.isNotEmpty()) cachedModels else STUDIO_VISION_FALLBACK
        val now = System.currentTimeMillis()
        var lastError = "تعذر الاتصال بمحرك الرؤية"

        for (model in visionModels) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue

            val res = executeMultimodalCall(
                provider = provider,
                model = model,
                apiKey = apiKey,
                parts = parts,
                maxOutputTokens = 170,
                jsonMode = true
            )
            when (res.status) {
                CallStatus.SUCCESS -> {
                    val decision = parseDecision(res.rawText, model, res.tokens)
                    VyronEventBus.recordAiUsage(context, model, res.tokens)
                    return decision
                }
                CallStatus.RATE_LIMITED -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                    lastError = "امتلاء حصة مؤقتة — التبديل للنموذج التالي"
                }
                CallStatus.MODEL_UNAVAILABLE -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                    lastError = res.errorMessage
                }
                CallStatus.AUTH_ERROR -> {
                    return VyronAiDecision(
                        action = "error",
                        summary = "المفتاح مرفوض (${res.httpCode}) — أعد اختباره في الإعدادات"
                    )
                }
                CallStatus.NETWORK_ERROR -> {
                    lastError = res.errorMessage
                }
            }
        }

        return VyronAiDecision(action = "error", summary = lastError)
    }

    private data class DiscoveryResult(
        val models: List<String> = emptyList(),
        val authFailed: Boolean = false,
        val httpCode: Int = 0,
        val errorMessage: String = ""
    )

    private fun fetchAiStudioModels(apiKey: String): DiscoveryResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models"
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("x-goog-api-key", apiKey.trim())
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            } ?: ""

            if (code !in 200..299) {
                val msg = extractApiError(body, code)
                val isAuth = code == 401 || code == 403 ||
                    (code == 400 && msg.contains("API", ignoreCase = true))
                return DiscoveryResult(authFailed = isAuth, httpCode = code, errorMessage = msg)
            }

            val root = JSONObject(body)
            val arr = root.optJSONArray("models") ?: JSONArray()
            val valid = mutableListOf<String>()
            val excluded = listOf(
                "embedding", "tts", "image", "imagen", "veo", "audio",
                "aqa", "robotics", "computer-use", "gemma", "learnlm",
                "deep-research", "omni"
            )

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val shortName = obj.optString("name", "").substringAfter("models/").trim()
                if (!shortName.startsWith("gemini-")) continue
                if (excluded.any { shortName.contains(it, ignoreCase = true) }) continue

                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        valid.add(shortName)
                        break
                    }
                }
            }

            val sorted = valid.distinct().sortedBy { rankModel(it) }.take(8)
            DiscoveryResult(models = sorted, httpCode = code)
        } catch (e: Exception) {
            DiscoveryResult(errorMessage = e.message ?: "خطأ شبكة")
        } finally {
            conn?.disconnect()
        }
    }

    private fun rankModel(name: String): Int {
        val n = name.lowercase()
        val tier = when {
            n.contains("flash-lite") -> 3
            n.contains("flash") -> 0
            n.contains("pro") -> 30
            else -> 60
        }
        val ver = when {
            n.contains("2.5") -> 0
            n.contains("3-") || n.contains("3.1") || n.contains("3.5") -> 1
            n.contains("2.0") -> 4
            else -> 6
        }
        val penalty = if (n.contains("exp")) 4 else if (n.contains("preview")) 2 else 0
        return tier + ver + penalty
    }

    private enum class CallStatus {
        SUCCESS, RATE_LIMITED, MODEL_UNAVAILABLE, AUTH_ERROR, NETWORK_ERROR
    }

    private data class RawCallResult(
        val status: CallStatus,
        val httpCode: Int = 0,
        val rawText: String = "",
        val tokens: Int = 0,
        val errorMessage: String = ""
    )

    private fun executeMultimodalCall(
        provider: String,
        model: String,
        apiKey: String,
        parts: JSONArray,
        maxOutputTokens: Int,
        jsonMode: Boolean,
        tryDisableThinking: Boolean = true
    ): RawCallResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = buildEndpoint(provider, model, apiKey)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 9000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (provider == PROVIDER_STUDIO) {
                    setRequestProperty("x-goog-api-key", apiKey.trim())
                }
            }

            val genConfig = JSONObject()
                .put("temperature", 0.05)
                .put("maxOutputTokens", maxOutputTokens)
            if (jsonMode) {
                genConfig.put("responseMimeType", "application/json")
            }
            if (tryDisableThinking && !modelsWithoutThinkingBudget.contains(model)) {
                genConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", parts)
                    )
                )
                put("generationConfig", genConfig)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            } ?: ""

            if (code == 400 && tryDisableThinking && body.contains("thinking", ignoreCase = true)) {
                modelsWithoutThinkingBudget.add(model)
                conn.disconnect()
                return executeMultimodalCall(
                    provider = provider,
                    model = model,
                    apiKey = apiKey,
                    parts = parts,
                    maxOutputTokens = maxOutputTokens,
                    jsonMode = jsonMode,
                    tryDisableThinking = false
                )
            }

            when {
                code in 200..299 -> {
                    val json = JSONObject(body)
                    val text = json.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?.optJSONObject(0)
                        ?.optString("text", "")
                        ?.trim() ?: ""

                    val usage = json.optJSONObject("usageMetadata")
                    val tokens = usage?.optInt("totalTokenCount", 0) ?: 300
                    RawCallResult(CallStatus.SUCCESS, code, text, tokens)
                }
                code == 429 || code == 503 ->
                    RawCallResult(CallStatus.RATE_LIMITED, code, errorMessage = "ضغط مؤقت ($code)")
                code == 404 ->
                    RawCallResult(CallStatus.MODEL_UNAVAILABLE, code, errorMessage = extractApiError(body, code))
                code == 401 || code == 403 ->
                    RawCallResult(CallStatus.AUTH_ERROR, code, errorMessage = extractApiError(body, code))
                code == 400 -> {
                    val msg = extractApiError(body, code)
                    if (msg.contains("API", true) || msg.contains("key", true)) {
                        RawCallResult(CallStatus.AUTH_ERROR, code, errorMessage = msg)
                    } else {
                        RawCallResult(CallStatus.MODEL_UNAVAILABLE, code, errorMessage = msg)
                    }
                }
                else ->
                    RawCallResult(CallStatus.NETWORK_ERROR, code, errorMessage = extractApiError(body, code))
            }
        } catch (e: Exception) {
            RawCallResult(CallStatus.NETWORK_ERROR, 0, errorMessage = "خطأ اتصال: ${e.message ?: "شبكة"}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractApiError(body: String, code: Int): String {
        return try {
            val msg = JSONObject(body).optJSONObject("error")?.optString("message", "") ?: ""
            if (msg.isNotBlank()) msg.take(110) else "HTTP $code"
        } catch (_: Exception) {
            "HTTP $code"
        }
    }

    private fun extractJsonObject(raw: String): JSONObject {
        val cleaned = raw.replace("```json", "").replace("```", "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
        return JSONObject(jsonStr)
    }

    private fun parseVoiceJson(raw: String, model: String, tokens: Int): VoiceFilterResult {
        return try {
            val obj = extractJsonObject(raw)
            val ok = obj.optInt("ok", 0) == 1 || obj.optBoolean("ok", false)
            val cmd = obj.optString("c", "").trim()
            VoiceFilterResult(accepted = ok && cmd.isNotEmpty(), command = cmd, tokens = tokens, model = model)
        } catch (_: Exception) {
            VoiceFilterResult(false)
        }
    }

    private fun parseDecision(raw: String, model: String, tokens: Int): VyronAiDecision {
        return try {
            val obj = extractJsonObject(raw)
            val parsedId = if (obj.has("id")) obj.optInt("id", -1) else obj.optInt("i", -1)
            val parsedX = if (obj.has("x")) obj.optInt("x", -1).coerceIn(5, 995) else -1
            val parsedY = if (obj.has("y")) obj.optInt("y", -1).coerceIn(5, 995) else -1

            VyronAiDecision(
                action = obj.optString("a", "done").lowercase().trim(),
                targetId = parsedId,
                x = parsedX,
                y = parsedY,
                text = obj.optString("t", obj.optString("v", "")),
                submit = obj.optInt("g", 0) == 1 || obj.optBoolean("g", false),
                direction = obj.optString("d", "up").lowercase().trim(),
                isRisk = obj.optInt("r", 0) == 1 || obj.optBoolean("r", false),
                summary = obj.optString("s", "جاري التنفيذ"),
                remainingPlan = obj.optString("p", "").take(90),
                modelUsed = model,
                tokensUsed = tokens
            )
        } catch (_: Exception) {
            VyronAiDecision(
                action = "error",
                summary = "استجابة غير مفهومة من محرك الرؤية",
                modelUsed = model,
                tokensUsed = tokens
            )
        }
    }
}
