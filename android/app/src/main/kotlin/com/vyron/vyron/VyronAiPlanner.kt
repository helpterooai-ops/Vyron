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
    val action: String, // tap | type | open | swipe | dtap | tapxy | back | home | wait | done | error
    val targetId: Int = -1,
    val text: String = "",
    val submit: Boolean = false,
    val direction: String = "up",
    val xPercent: Int = 50,
    val yPercent: Int = 50,
    val summary: String = "",
    val planNote: String = "",
    val modelUsed: String = "",
    val tokensUsed: Int = 0
)

data class ApiTestResult(
    val ok: Boolean,
    val message: String,
    val model: String = ""
)

object VyronAiPlanner {

    private const val CACHE_PREFS = "vyron_planner_cache_v3"
    private const val PROVIDER_STUDIO = "ai_studio"
    private const val PROVIDER_VERTEX_V1 = "vertex_v1"
    private const val PROVIDER_VERTEX_BETA = "vertex_v1beta1"

    private val STUDIO_FALLBACK_MODELS = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-3-flash-preview"
    )

    private val VERTEX_FALLBACK_MODELS = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-3-flash-preview"
    )

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()
    private val modelsWithoutThinkingBudget = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var cachedProvider: String = ""

    @Volatile
    private var cachedModels: List<String> = emptyList()

    private const val SYSTEM_PROMPT =
        "You are Vyron, a precise Android phone agent. Return ONLY 1 JSON object, zero markdown.\n" +
        "Screen format: ID|Type(I=input,B=button/card,B*=selected,T=title)|x%,y%|Label.\n" +
        "Actions:\n" +
        "{\"a\":\"open\",\"v\":\"AppName\",\"p\":\"next step\",\"s\":\"فتح التطبيق\"}\n" +
        "{\"a\":\"tap\",\"i\":ID,\"p\":\"next step\",\"s\":\"وصف قصير\"}\n" +
        "{\"a\":\"type\",\"i\":ID,\"t\":\"text\",\"g\":1,\"p\":\"next step\",\"s\":\"كتابة\"} (g=1 submit/search, g=0 keep)\n" +
        "{\"a\":\"swipe\",\"d\":\"up|down|left|right\",\"p\":\"next step\",\"s\":\"تمرير\"} (up=scroll down/next video)\n" +
        "{\"a\":\"tapxy\",\"x\":50,\"y\":22,\"p\":\"reveal controls\",\"s\":\"إظهار التحكم\"} (use to reveal hidden video player buttons)\n" +
        "{\"a\":\"dtap\",\"x\":50,\"y\":50,\"p\":\"like\",\"s\":\"إعجاب\"}\n" +
        "{\"a\":\"back\",\"p\":\"next\",\"s\":\"رجوع\"} | {\"a\":\"home\",\"p\":\"next\",\"s\":\"الرئيسية\"} | {\"a\":\"wait\",\"p\":\"loading\",\"s\":\"انتظار\"} | {\"a\":\"done\",\"p\":\"complete\",\"s\":\"تم\"}\n" +
        "STRICT RULES:\n" +
        "1. NEVER guess random IDs. Read labels & y% carefully. Ignore old search history when a real input box (I) exists.\n" +
        "2. If user wants an app != current App, emit open FIRST.\n" +
        "3. YouTube channel latest video: search name -> tap CHANNEL card (shows subscribers/مشترك/@) -> tap Videos/الفيديوهات tab -> tap FIRST video below tab -> if user asked fullscreen/landscape, tap video player (tapxy 50,22) if fullscreen button isn't visible, then tap Fullscreen/تكبير الشاشة/ملء الشاشة.\n" +
        "4. Only emit done AFTER EVERY part of the user's Goal is visibly finished on screen.\n" +
        "5. If Done ends with NO_CHANGE, NEVER tap the same ID again; choose a different element, swipe, or tapxy."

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
            cachedModels = STUDIO_FALLBACK_MODELS
        }
    }

    fun testConnection(context: Context, rawKey: String): ApiTestResult {
        val apiKey = rawKey.trim()
        if (apiKey.isEmpty()) {
            return ApiTestResult(false, "أدخل مفتاح API أولاً")
        }

        modelCooldownUntil.clear()
        var studioError = ""

        val discovery = fetchAiStudioModels(apiKey)
        val studioCandidates = if (discovery.models.isNotEmpty()) {
            discovery.models
        } else {
            STUDIO_FALLBACK_MODELS
        }

        if (discovery.errorMessage.isNotBlank()) {
            studioError = "AI Studio (${discovery.httpCode}): ${discovery.errorMessage}"
        }

        if (!discovery.authFailed) {
            for (model in studioCandidates) {
                val res = executeHttpCall(
                    provider = PROVIDER_STUDIO,
                    model = model,
                    apiKey = apiKey,
                    promptText = "Reply with OK",
                    maxOutputTokens = 24,
                    jsonMode = false
                )
                when (res.status) {
                    CallStatus.SUCCESS -> {
                        val ordered = listOf(model) + studioCandidates.filter { it != model }
                        saveCache(context, PROVIDER_STUDIO, ordered)
                        VyronEventBus.recordAiUsage(context, model, res.tokens)
                        return ApiTestResult(
                            ok = true,
                            message = "تم الاتصال بنجاح عبر Google AI Studio المجاني — الذكاء الهجين مفعّل الآن",
                            model = model
                        )
                    }
                    CallStatus.RATE_LIMITED -> {
                        val ordered = listOf(model) + studioCandidates.filter { it != model }
                        saveCache(context, PROVIDER_STUDIO, ordered)
                        return ApiTestResult(
                            ok = true,
                            message = "المفتاح متصل عبر Google AI Studio (ضغط مؤقت، سيتبدّل النموذج تلقائياً)",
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
                for (model in VERTEX_FALLBACK_MODELS) {
                    val res = executeHttpCall(
                        provider = provider,
                        model = model,
                        apiKey = apiKey,
                        promptText = "Reply with OK",
                        maxOutputTokens = 24,
                        jsonMode = false
                    )
                    when (res.status) {
                        CallStatus.SUCCESS -> {
                            val ordered = listOf(model) + VERTEX_FALLBACK_MODELS.filter { it != model }
                            saveCache(context, provider, ordered)
                            VyronEventBus.recordAiUsage(context, model, res.tokens)
                            return ApiTestResult(
                                ok = true,
                                message = "تم الاتصال بنجاح عبر Vertex AI — الذكاء الهجين مفعّل الآن",
                                model = model
                            )
                        }
                        CallStatus.AUTH_ERROR -> {
                            vertexError = "Vertex AI (${res.httpCode}): ${res.errorMessage}"
                            break
                        }
                        else -> {
                            if (vertexError.isEmpty() && res.errorMessage.isNotBlank()) {
                                vertexError = "Vertex AI (${res.httpCode}): ${res.errorMessage}"
                            }
                        }
                    }
                }
                if (vertexError.isNotEmpty()) break
            }
        }

        val finalReason = when {
            studioError.isNotEmpty() -> studioError
            vertexError.isNotEmpty() -> vertexError
            else -> "تعذّر الاتصال بخوادم Google، تحقق من الإنترنت والمفتاح"
        }
        return ApiTestResult(false, "فشل التحقق: $finalReason")
    }

    fun planNextStep(
        context: Context,
        goal: String,
        snapshot: ScreenSnapshot,
        recentHistory: List<String>,
        currentPlanNote: String
    ): VyronAiDecision {
        val apiKey = VyronEventBus.geminiApiKey.trim()
        if (apiKey.isEmpty()) {
            return VyronAiDecision(
                action = "error",
                summary = "أضف مفتاح الذكاء في الإعدادات أولاً"
            )
        }

        loadCacheIfNeeded(context)

        val historyText = if (recentHistory.isEmpty()) {
            "none"
        } else {
            recentHistory.takeLast(5).joinToString(" -> ")
        }
        val stateLine = if (currentPlanNote.isNotBlank()) "\nPlan:$currentPlanNote" else ""
        val combinedPrompt =
            "$SYSTEM_PROMPT\n\nGoal:$goal$stateLine\nDone:$historyText\n${snapshot.compactText}"

        val now = System.currentTimeMillis()
        var lastError = "تعذر الاتصال بمحرك الذكاء"

        val provider = cachedProvider.ifEmpty { PROVIDER_STUDIO }
        val modelsToTry = if (cachedModels.isNotEmpty()) {
            cachedModels
        } else if (provider == PROVIDER_STUDIO) {
            STUDIO_FALLBACK_MODELS
        } else {
            VERTEX_FALLBACK_MODELS
        }

        for (model in modelsToTry) {
            val blockedUntil = modelCooldownUntil[model] ?: 0L
            if (now < blockedUntil) continue

            val res = executeHttpCall(
                provider = provider,
                model = model,
                apiKey = apiKey,
                promptText = combinedPrompt,
                maxOutputTokens = 160,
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
                    lastError = "امتلاء حصة مؤقتة — جاري التبديل تلقائياً"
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
            val excludedTerms = listOf(
                "embedding", "tts", "image", "imagen", "veo", "audio",
                "aqa", "robotics", "computer-use", "gemma", "learnlm",
                "deep-research", "omni"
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

            val sorted = valid.distinct().sortedBy { rankModelForCost(it) }.take(8)
            DiscoveryResult(models = sorted, httpCode = code)
        } catch (e: Exception) {
            DiscoveryResult(errorMessage = e.message ?: "خطأ شبكة")
        } finally {
            conn?.disconnect()
        }
    }

    private fun rankModelForCost(name: String): Int {
        val n = name.lowercase()
        // نعطي الأولوية لنماذج Flash المستقرة والسريعة (توازن دقة وتكلفة) ثم Flash-Lite
        val tier = when {
            n.contains("flash-lite") -> 2
            n.contains("flash") -> 0
            n.contains("pro") -> 35
            else -> 60
        }
        val versionRank = when {
            n.contains("2.5") -> 0
            n.contains("3-") || n.contains("3.1") || n.contains("3.5") -> 1
            n.contains("2.0") -> 4
            else -> 6
        }
        val previewPenalty = if (n.contains("exp")) 4 else if (n.contains("preview")) 2 else 0
        return tier + versionRank + previewPenalty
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
        provider: String,
        model: String,
        apiKey: String,
        promptText: String,
        maxOutputTokens: Int,
        jsonMode: Boolean,
        tryDisableThinking: Boolean = true
    ): RawCallResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint = buildEndpoint(provider, model, apiKey)
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 12000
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
            // تعطيل التفكير المخفي يخفض التوكن للنصف ويسرّع الاستجابة لـ ~0.5 ثانية
            if (tryDisableThinking && !modelsWithoutThinkingBudget.contains(model)) {
                genConfig.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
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

            // إذا لم يدعم هذا النموذج خيار thinkingBudget، نعيد الطلب فوراً بدونه ونحفظ ذلك
            if (code == 400 && tryDisableThinking && body.contains("thinking", ignoreCase = true)) {
                modelsWithoutThinkingBudget.add(model)
                conn.disconnect()
                return executeHttpCall(
                    provider = provider,
                    model = model,
                    apiKey = apiKey,
                    promptText = promptText,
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
                planNote = obj.optString("p", "").take(60),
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
