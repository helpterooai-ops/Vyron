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
    val targetId: Int = -1,
    val text: String = "",
    val submit: Boolean = false,
    val direction: String = "up",
    val xPercent: Int = 50,
    val yPercent: Int = 50,
    val summary: String = "",
    val modelUsed: String = "",
    val tokensUsed: Int = 0
)

data class ApiTestResult(
    val ok: Boolean,
    val message: String,
    val model: String = ""
)

object VyronAiPlanner {

    private const val CACHE_PREFS = "vyron_planner_cache"
    private const val PROVIDER_VERTEX_V1 = "vertex_v1"
    private const val PROVIDER_VERTEX_BETA = "vertex_v1beta1"
    private const val PROVIDER_STUDIO = "ai_studio"

    // قائمة النماذج مرتّبة من الأرخص والأسرع إلى البديل تلقائياً
    private val VERTEX_MODELS = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-3-flash-preview",
        "gemini-2.5-flash-lite-preview-06-17",
        "gemini-2.0-flash-lite-001",
        "gemini-2.0-flash-001",
        "gemini-2.5-pro"
    )

    private val STUDIO_FALLBACK_MODELS = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-3-flash-preview",
        "gemini-2.5-pro"
    )

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

    @Volatile
    private var cachedProvider: String = ""

    @Volatile
    private var cachedModels: List<String> = emptyList()

    private const val SYSTEM_PROMPT =
        "You are Vyron, an autonomous Android phone agent like Skydive. Output ONLY 1 valid JSON object, no markdown.\n" +
        "Actions:\n" +
        "{\"a\":\"open\",\"v\":\"AppName\",\"s\":\"فتح التطبيق\"} (Use whenever user wants an app NOT currently open; system handles Home->Drawer->Search->Tap automatically)\n" +
        "{\"a\":\"tap\",\"i\":ID,\"s\":\"وصف عربي قصير\"}\n" +
        "{\"a\":\"type\",\"i\":ID,\"t\":\"text\",\"g\":1,\"s\":\"كتابة\"} (g=1 press Enter/Search, g=0 keep text)\n" +
        "{\"a\":\"swipe\",\"d\":\"up|down|left|right\",\"s\":\"تمرير\"} (up=scroll down/next video)\n" +
        "{\"a\":\"dtap\",\"x\":50,\"y\":50,\"s\":\"إعجاب\"}\n" +
        "{\"a\":\"back\",\"s\":\"رجوع\"} | {\"a\":\"home\",\"s\":\"الرئيسية\"} | {\"a\":\"wait\",\"s\":\"انتظار\"} | {\"a\":\"done\",\"s\":\"تم\"}\n" +
        "Screen lines: ID|Type(I=input,B=btn,T=text)|Zone(t=top,m=mid,b=bot)|Label.\n" +
        "Rules: 1) Pick exact ID from screen. 2) If target app != current App, emit open first. 3) Only emit done AFTER goal is visibly complete on screen. 4) Never repeat same failing tap twice; try swipe/back/search."

    private fun buildEndpoint(provider: String, model: String, apiKey: String): String {
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        return when (provider) {
            PROVIDER_VERTEX_V1 ->
                "https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$encodedKey"
            PROVIDER_VERTEX_BETA ->
                "https://aiplatform.googleapis.com/v1beta1/publishers/google/models/$model:generateContent?key=$encodedKey"
            else ->
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$encodedKey"
        }
    }

    private fun providerLabel(provider: String): String = when (provider) {
        PROVIDER_VERTEX_V1, PROVIDER_VERTEX_BETA -> "Vertex AI"
        else -> "Google AI Studio"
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

    private fun loadCacheIfNeeded(context: Context, apiKey: String) {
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
        } else if (apiKey.startsWith("AQ.")) {
            cachedProvider = PROVIDER_VERTEX_V1
            cachedModels = VERTEX_MODELS
        } else {
            cachedProvider = PROVIDER_STUDIO
            cachedModels = STUDIO_FALLBACK_MODELS
        }
    }

    /** اختبار حقيقي للمفتاح واكتشاف الرابط والنموذج الشغّال تلقائياً مع إظهار السبب الدقيق عند الفشل */
    fun testConnection(context: Context, rawKey: String): ApiTestResult {
        val apiKey = rawKey.trim()
        if (apiKey.isEmpty()) {
            return ApiTestResult(false, "أدخل مفتاح API أولاً")
        }

        modelCooldownUntil.clear()
        val isVertexKey = apiKey.startsWith("AQ.")
        var primaryError = ""

        if (isVertexKey) {
            val vertexProviders = listOf(PROVIDER_VERTEX_V1, PROVIDER_VERTEX_BETA)
            for (provider in vertexProviders) {
                for (model in VERTEX_MODELS) {
                    val res = executeHttpCall(
                        endpoint = buildEndpoint(provider, model, apiKey),
                        promptText = "Reply with OK",
                        maxOutputTokens = 16,
                        jsonMode = false
                    )
                    when (res.status) {
                        CallStatus.SUCCESS -> {
                            val ordered = listOf(model) + VERTEX_MODELS.filter { it != model }
                            saveCache(context, provider, ordered)
                            VyronEventBus.recordAiUsage(context, model, res.tokens)
                            return ApiTestResult(
                                ok = true,
                                message = "تم الاتصال بنجاح عبر ${providerLabel(provider)} — الذكاء الهجين مفعّل الآن",
                                model = model
                            )
                        }
                        CallStatus.AUTH_ERROR -> {
                            return ApiTestResult(
                                ok = false,
                                message = "المفتاح مرفوض من Vertex AI (${res.httpCode}): ${res.errorMessage}"
                            )
                        }
                        CallStatus.RATE_LIMITED -> {
                            val ordered = listOf(model) + VERTEX_MODELS.filter { it != model }
                            saveCache(context, provider, ordered)
                            return ApiTestResult(
                                ok = true,
                                message = "المفتاح صحيح عبر Vertex AI (ضغط مؤقت، سيعمل تلقائياً بعد ثوانٍ)",
                                model = model
                            )
                        }
                        else -> {
                            if (primaryError.isEmpty() && res.errorMessage.isNotBlank()) {
                                primaryError = "${providerLabel(provider)} (${res.httpCode}): ${res.errorMessage}"
                            }
                        }
                    }
                }
            }
            return ApiTestResult(
                ok = false,
                message = if (primaryError.isNotEmpty()) {
                    "فشل التحقق: $primaryError"
                } else {
                    "تعذّر الوصول لنماذج Vertex AI بهذا المفتاح"
                }
            )
        }

        // مسار مفاتيح Google AI Studio (AIza...) — جلب النماذج المتاحة فعلياً من الحساب أولاً
        val discovery = fetchAiStudioModels(apiKey)
        if (discovery.authFailed) {
            return ApiTestResult(
                ok = false,
                message = "المفتاح مرفوض (${discovery.httpCode}): ${discovery.errorMessage}"
            )
        }

        val candidates = if (discovery.models.isNotEmpty()) {
            discovery.models
        } else {
            STUDIO_FALLBACK_MODELS
        }

        for (model in candidates) {
            val res = executeHttpCall(
                endpoint = buildEndpoint(PROVIDER_STUDIO, model, apiKey),
                promptText = "Reply with OK",
                maxOutputTokens = 16,
                jsonMode = false
            )
            when (res.status) {
                CallStatus.SUCCESS -> {
                    val ordered = listOf(model) + candidates.filter { it != model }
                    saveCache(context, PROVIDER_STUDIO, ordered)
                    VyronEventBus.recordAiUsage(context, model, res.tokens)
                    return ApiTestResult(
                        ok = true,
                        message = "تم الاتصال بنجاح عبر Google AI Studio — الذكاء الهجين مفعّل الآن",
                        model = model
                    )
                }
                CallStatus.AUTH_ERROR -> {
                    return ApiTestResult(
                        ok = false,
                        message = "المفتاح مرفوض (${res.httpCode}): ${res.errorMessage}"
                    )
                }
                CallStatus.RATE_LIMITED -> {
                    val ordered = listOf(model) + candidates.filter { it != model }
                    saveCache(context, PROVIDER_STUDIO, ordered)
                    return ApiTestResult(
                        ok = true,
                        message = "المفتاح صحيح (ضغط مؤقت على الحصة، سيتبدّل تلقائياً)",
                        model = model
                    )
                }
                else -> {
                    if (primaryError.isEmpty() && res.errorMessage.isNotBlank()) {
                        primaryError = "AI Studio (${res.httpCode}): ${res.errorMessage}"
                    }
                }
            }
        }

        return ApiTestResult(
            ok = false,
            message = if (primaryError.isNotEmpty()) {
                "فشل التحقق: $primaryError"
            } else {
                "تعذّر الاتصال بمحرك الذكاء، تحقق من الإنترنت والمفتاح"
            }
        )
    }

    fun planNextStep(
        context: Context,
        goal: String,
        snapshot: ScreenSnapshot,
        recentHistory: List<String>
    ): VyronAiDecision {
        val apiKey = VyronEventBus.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            return VyronAiDecision(
                action = "error",
                summary = "أضف مفتاح الذكاء في الإعدادات أولاً"
            )
        }

        loadCacheIfNeeded(context, apiKey)

        val historyText = if (recentHistory.isEmpty()) {
            "none"
        } else {
            recentHistory.takeLast(4).joinToString(" -> ")
        }

        // دمج التعليمات المختصرة مع حالة الشاشة في رسالة واحدة لضمان توافق 100% مع كل الإصدارات
        val combinedPrompt = "$SYSTEM_PROMPT\n\nGoal:$goal\nDone:$historyText\n${snapshot.compactText}"
        val now = System.currentTimeMillis()
        var lastError = "تعذر الاتصال بمحرك الذكاء"

        val providersToTry = if (apiKey.startsWith("AQ.")) {
            listOf(cachedProvider, PROVIDER_VERTEX_V1, PROVIDER_VERTEX_BETA)
                .filter { it.isNotEmpty() }
                .distinct()
        } else {
            listOf(PROVIDER_STUDIO)
        }

        val modelsToTry = if (cachedModels.isNotEmpty()) {
            cachedModels
        } else if (apiKey.startsWith("AQ.")) {
            VERTEX_MODELS
        } else {
            STUDIO_FALLBACK_MODELS
        }

        for (provider in providersToTry) {
            for (model in modelsToTry) {
                val blockedUntil = modelCooldownUntil[model] ?: 0L
                if (now < blockedUntil) continue

                val res = executeHttpCall(
                    endpoint = buildEndpoint(provider, model, apiKey),
                    promptText = combinedPrompt,
                    maxOutputTokens = 140,
                    jsonMode = true
                )
                when (res.status) {
                    CallStatus.SUCCESS -> {
                        if (provider != cachedProvider) {
                            saveCache(context, provider, modelsToTry)
                        }
                        val decision = parseDecision(res.rawText, model, res.tokens)
                        VyronEventBus.recordAiUsage(context, model, res.tokens)
                        return decision
                    }
                    CallStatus.RATE_LIMITED -> {
                        modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                        lastError = "امتلاء حصة مؤقتة — جاري التبديل تلقائياً"
                    }
                    CallStatus.MODEL_UNAVAILABLE -> {
                        modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                        lastError = res.errorMessage
                    }
                    CallStatus.AUTH_ERROR -> {
                        return VyronAiDecision(
                            action = "error",
                            summary = "المفتاح مرفوض (${res.httpCode}) — اختبره في الإعدادات"
                        )
                    }
                    CallStatus.NETWORK_ERROR -> {
                        lastError = res.errorMessage
                    }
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
            val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
            val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$encodedKey"
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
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
            val excludedTerms = listOf(
                "embedding", "tts", "image", "imagen", "veo", "audio",
                "aqa", "robotics", "computer-use", "gemma", "learnlm"
            )

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fullName = obj.optString("name", "")
                val shortName = fullName.substringAfter("models/").trim()
                if (!shortName.startsWith("gemini-")) continue
                if (excludedTerms.any { shortName.contains(it, ignoreCase = true) }) continue

                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                var supportsGenerate = false
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
                if (supportsGenerate) valid.add(shortName)
            }

            val sorted = valid.distinct().sortedBy { rankModelForCost(it) }.take(6)
            DiscoveryResult(models = sorted, httpCode = code)
        } catch (e: Exception) {
            DiscoveryResult(errorMessage = e.message ?: "خطأ شبكة")
        } finally {
            conn?.disconnect()
        }
    }

    private fun rankModelForCost(name: String): Int {
        val n = name.lowercase()
        val tier = when {
            n.contains("flash-lite") -> 0
            n.contains("flash") -> 10
            n.contains("pro") -> 30
            else -> 50
        }
        val versionBonus = when {
            n.contains("2.5") -> 0
            n.contains("3") -> 1
            n.contains("2.0") -> 3
            else -> 5
        }
        val previewPenalty = if (n.contains("exp") || n.contains("preview")) 2 else 0
        return tier + versionBonus + previewPenalty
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

    private fun executeHttpCall(
        endpoint: String,
        promptText: String,
        maxOutputTokens: Int,
        jsonMode: Boolean
    ): RawCallResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 9000
                readTimeout = 14000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val genConfig = JSONObject()
                .put("temperature", 0.1)
                .put("maxOutputTokens", maxOutputTokens)
            if (jsonMode) {
                genConfig.put("responseMimeType", "application/json")
            }

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", promptText))
                            )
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
                    val tokens = usage?.optInt("totalTokenCount", 0)
                        ?: ((promptText.length + text.length) / 3)

                    RawCallResult(
                        status = CallStatus.SUCCESS,
                        httpCode = code,
                        rawText = text,
                        tokens = tokens
                    )
                }
                code == 429 || code == 503 -> {
                    RawCallResult(
                        status = CallStatus.RATE_LIMITED,
                        httpCode = code,
                        errorMessage = "ضغط مؤقت ($code)"
                    )
                }
                code == 404 -> {
                    RawCallResult(
                        status = CallStatus.MODEL_UNAVAILABLE,
                        httpCode = code,
                        errorMessage = extractApiError(body, code)
                    )
                }
                code == 401 || code == 403 -> {
                    RawCallResult(
                        status = CallStatus.AUTH_ERROR,
                        httpCode = code,
                        errorMessage = extractApiError(body, code)
                    )
                }
                code == 400 -> {
                    val msg = extractApiError(body, code)
                    if (msg.contains("API", ignoreCase = true) ||
                        msg.contains("key", ignoreCase = true) ||
                        msg.contains("credential", ignoreCase = true)
                    ) {
                        RawCallResult(CallStatus.AUTH_ERROR, httpCode = code, errorMessage = msg)
                    } else {
                        RawCallResult(CallStatus.MODEL_UNAVAILABLE, httpCode = code, errorMessage = msg)
                    }
                }
                else -> {
                    RawCallResult(
                        status = CallStatus.NETWORK_ERROR,
                        httpCode = code,
                        errorMessage = extractApiError(body, code)
                    )
                }
            }
        } catch (e: Exception) {
            RawCallResult(
                status = CallStatus.NETWORK_ERROR,
                httpCode = 0,
                errorMessage = "خطأ اتصال: ${e.message ?: "تحقق من الشبكة"}"
            )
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

    private fun parseDecision(raw: String, model: String, tokens: Int): VyronAiDecision {
        return try {
            val cleaned = raw
                .replace("```json", "")
                .replace("```", "")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
            val obj = JSONObject(jsonStr)

            VyronAiDecision(
                action = obj.optString("a", "done").lowercase().trim(),
                targetId = obj.optInt("i", -1),
                text = obj.optString("t", obj.optString("v", "")),
                submit = obj.optInt("g", 0) == 1 || obj.optBoolean("g", false),
                direction = obj.optString("d", "up").lowercase().trim(),
                xPercent = obj.optInt("x", 50).coerceIn(5, 95),
                yPercent = obj.optInt("y", 50).coerceIn(5, 95),
                summary = obj.optString("s", "جاري التنفيذ"),
                modelUsed = model,
                tokensUsed = tokens
            )
        } catch (_: Exception) {
            VyronAiDecision(
                action = "error",
                summary = "استجابة غير مفهومة من محرك الذكاء",
                modelUsed = model,
                tokensUsed = tokens
            )
        }
    }
}
