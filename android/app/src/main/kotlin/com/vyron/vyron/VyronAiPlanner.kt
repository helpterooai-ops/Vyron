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

    // التسلسل التلقائي الصامت من الأقل تكلفة إلى البديل عند امتلاء الحصة
    private val MODEL_CASCADE = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.0-flash-lite",
        "gemini-2.0-flash"
    )

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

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

    private fun endpointsForKey(apiKey: String, model: String): List<Pair<String, String>> {
        val encodedKey = URLEncoder.encode(apiKey.trim(), "UTF-8")
        val vertex = "Vertex AI" to
            "https://aiplatform.googleapis.com/v1/publishers/google/models/$model:generateContent?key=$encodedKey"
        val studio = "AI Studio" to
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$encodedKey"

        // مفاتيح AQ. تعمل على Vertex AI Express Mode أولاً، ومفاتيح AIza تعمل على AI Studio أولاً
        return if (apiKey.trim().startsWith("AQ.")) {
            listOf(vertex, studio)
        } else {
            listOf(studio, vertex)
        }
    }

    /** اختبار مباشر للمفتاح من شاشة الإعدادات للتأكد الفوري من عمل الذكاء */
    fun testConnection(context: Context, rawKey: String): ApiTestResult {
        val apiKey = rawKey.trim()
        if (apiKey.isEmpty()) {
            return ApiTestResult(false, "أدخل مفتاح API أولاً")
        }

        var lastReason = "تعذّر الاتصال بالخادم"
        for (model in MODEL_CASCADE) {
            for ((provider, url) in endpointsForKey(apiKey, model)) {
                val res = executeHttpCall(
                    endpoint = url,
                    systemPrompt = "Reply with raw JSON {\"ok\":true}",
                    userPrompt = "ping",
                    maxOutputTokens = 24
                )
                if (res.status == CallStatus.SUCCESS) {
                    VyronEventBus.recordAiUsage(context, model, res.tokens)
                    return ApiTestResult(
                        ok = true,
                        message = "تم الاتصال بنجاح عبر $provider — الذكاء الهجين مفعّل الآن",
                        model = model
                    )
                }
                if (res.errorMessage.isNotBlank()) {
                    lastReason = res.errorMessage
                }
            }
        }
        return ApiTestResult(false, "فشل التحقق من المفتاح: $lastReason")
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

        val historyText = if (recentHistory.isEmpty()) {
            "none"
        } else {
            recentHistory.takeLast(4).joinToString(" -> ")
        }

        val userPrompt = "Goal:$goal\nDone:$historyText\n${snapshot.compactText}"
        val now = System.currentTimeMillis()
        var lastError = "تعذر الاتصال بمحرك الذكاء"

        for (model in MODEL_CASCADE) {
            val blockedUntil = modelCooldownUntil[model] ?: 0L
            if (now < blockedUntil) continue

            val endpoints = endpointsForKey(apiKey, model)
            var rateLimited = false
            var allAuthFailed = true

            for ((_, url) in endpoints) {
                val res = executeHttpCall(url, SYSTEM_PROMPT, userPrompt, maxOutputTokens = 130)
                when (res.status) {
                    CallStatus.SUCCESS -> {
                        val decision = parseDecision(res.rawText, model, res.tokens)
                        VyronEventBus.recordAiUsage(context, model, res.tokens)
                        return decision
                    }
                    CallStatus.RATE_LIMITED -> {
                        rateLimited = true
                        allAuthFailed = false
                        lastError = "امتلاء الحصة المؤقتة — التبديل تلقائياً"
                        break
                    }
                    CallStatus.MODEL_UNAVAILABLE -> {
                        allAuthFailed = false
                        lastError = res.errorMessage
                    }
                    CallStatus.AUTH_ERROR -> {
                        lastError = res.errorMessage
                    }
                    CallStatus.NETWORK_ERROR -> {
                        allAuthFailed = false
                        lastError = res.errorMessage
                    }
                }
            }

            if (rateLimited) {
                modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                continue
            }
            if (allAuthFailed) {
                return VyronAiDecision(
                    action = "error",
                    summary = "المفتاح مرفوض ($lastError) — اختبره من الإعدادات"
                )
            }
        }

        return VyronAiDecision(action = "error", summary = lastError)
    }

    private enum class CallStatus {
        SUCCESS, RATE_LIMITED, MODEL_UNAVAILABLE, AUTH_ERROR, NETWORK_ERROR
    }

    private data class RawCallResult(
        val status: CallStatus,
        val rawText: String = "",
        val tokens: Int = 0,
        val errorMessage: String = ""
    )

    private fun executeHttpCall(
        endpoint: String,
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int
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

            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemPrompt))
                    )
                )
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "parts",
                                JSONArray().put(JSONObject().put("text", userPrompt))
                            )
                    )
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.1)
                        .put("maxOutputTokens", maxOutputTokens)
                        .put("responseMimeType", "application/json")
                )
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
                        ?: ((userPrompt.length + systemPrompt.length + text.length) / 3)

                    RawCallResult(CallStatus.SUCCESS, rawText = text, tokens = tokens)
                }
                code == 429 || code == 503 -> {
                    RawCallResult(CallStatus.RATE_LIMITED, errorMessage = "ضغط مؤقت ($code)")
                }
                code == 404 -> {
                    RawCallResult(CallStatus.MODEL_UNAVAILABLE, errorMessage = "نموذج غير متاح (404)")
                }
                code == 401 || code == 403 -> {
                    RawCallResult(CallStatus.AUTH_ERROR, errorMessage = extractApiError(body, code))
                }
                code == 400 -> {
                    val msg = extractApiError(body, code)
                    if (msg.contains("API", ignoreCase = true) || msg.contains("key", ignoreCase = true)) {
                        RawCallResult(CallStatus.AUTH_ERROR, errorMessage = msg)
                    } else {
                        RawCallResult(CallStatus.MODEL_UNAVAILABLE, errorMessage = msg)
                    }
                }
                else -> {
                    RawCallResult(CallStatus.NETWORK_ERROR, errorMessage = extractApiError(body, code))
                }
            }
        } catch (e: Exception) {
            RawCallResult(CallStatus.NETWORK_ERROR, errorMessage = "خطأ اتصال: ${e.message ?: "شبكة"}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractApiError(body: String, code: Int): String {
        return try {
            val msg = JSONObject(body).optJSONObject("error")?.optString("message", "") ?: ""
            if (msg.isNotBlank()) msg.take(90) else "HTTP $code"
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
