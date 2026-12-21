package com.vyron.vyron

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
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

object VyronAiPlanner {

    // تسلسل النماذج من الأقل تكلفة والأسرع إلى البديل تلقائياً
    val MODEL_CASCADE = listOf(
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-2.0-flash-lite",
        "gemini-2.0-flash"
    )

    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

    // تعليمات نظام مضغوطة (~105 توكن فقط) لتعظيم الدقة وتقليص التكلفة
    private const val SYSTEM_PROMPT =
        "You are Vyron, an Android UI agent. Output ONLY 1 raw JSON object.\n" +
        "Actions:\n" +
        "{\"a\":\"tap\",\"i\":ID,\"s\":\"وصف عربي\"}\n" +
        "{\"a\":\"type\",\"i\":ID,\"t\":\"text\",\"g\":1,\"s\":\"وصف\"}(g=1 submit/search,0 keep)\n" +
        "{\"a\":\"open\",\"v\":\"app name\",\"s\":\"فتح\"}\n" +
        "{\"a\":\"swipe\",\"d\":\"up|down|left|right\",\"s\":\"تمرير\"}(up=next video/scroll down)\n" +
        "{\"a\":\"dtap\",\"x\":50,\"y\":50,\"s\":\"إعجاب\"}\n" +
        "{\"a\":\"back\",\"s\":\"رجوع\"} or {\"a\":\"home\",\"s\":\"الرئيسية\"} or {\"a\":\"wait\",\"s\":\"انتظار\"} or {\"a\":\"done\",\"s\":\"تم\"}\n" +
        "Rules: Screen rows are ID|I(input)/B(btn)/T(text)|label. Choose exact ID. Use open if target app isn't open. Use done once goal is satisfied. Keep s 2-4 Arabic words."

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
                summary = "أضف مفتاح Gemini في الإعدادات لتفعيل الذكاء الهجين"
            )
        }

        val historyText = if (recentHistory.isEmpty()) {
            "none"
        } else {
            recentHistory.takeLast(3).joinToString(" -> ")
        }

        val userPrompt = "Goal:$goal\nDone:$historyText\n${snapshot.compactText}"
        val now = System.currentTimeMillis()
        var lastError = "تعذر الاتصال بـ Gemini"

        for (model in MODEL_CASCADE) {
            val blockedUntil = modelCooldownUntil[model] ?: 0L
            if (now < blockedUntil) continue

            val result = callGeminiModel(apiKey, model, userPrompt)
            when (result.status) {
                CallStatus.SUCCESS -> {
                    val decision = parseDecision(result.rawText, model, result.tokens)
                    VyronEventBus.recordAiUsage(context, model, result.tokens)
                    return decision
                }
                CallStatus.RATE_LIMITED -> {
                    // تهدئة النموذج لمدة 65 ثانية والانتقال الفوري للنموذج التالي في التسلسل
                    modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                    lastError = "امتلاء حصة $model — جاري التبديل تلقائياً..."
                    VyronEventBus.emit("status", lastError, model = model)
                }
                CallStatus.MODEL_UNAVAILABLE -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 30 * 60_000L
                    lastError = "النموذج $model غير متاح — تجربة البديل..."
                }
                CallStatus.AUTH_ERROR -> {
                    return VyronAiDecision(
                        action = "error",
                        summary = "مفتاح Gemini API غير صالح، راجعه في الإعدادات"
                    )
                }
                CallStatus.NETWORK_ERROR -> {
                    lastError = result.errorMessage
                }
            }
        }

        return VyronAiDecision(
            action = "error",
            summary = lastError
        )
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

    private fun callGeminiModel(apiKey: String, model: String, userPrompt: String): RawCallResult {
        var conn: HttpURLConnection? = null
        return try {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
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
                        JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))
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
                        .put("maxOutputTokens", 120)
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
                        ?: ((userPrompt.length + SYSTEM_PROMPT.length + text.length) / 3)

                    RawCallResult(CallStatus.SUCCESS, rawText = text, tokens = tokens)
                }
                code == 429 || code == 503 -> {
                    RawCallResult(CallStatus.RATE_LIMITED, errorMessage = "Quota/Rate limit $code")
                }
                code == 404 -> {
                    RawCallResult(CallStatus.MODEL_UNAVAILABLE, errorMessage = "Model 404")
                }
                code == 400 || code == 401 || code == 403 -> {
                    if (body.contains("API_KEY", ignoreCase = true) || code == 401 || code == 403) {
                        RawCallResult(CallStatus.AUTH_ERROR, errorMessage = "Invalid API key")
                    } else {
                        RawCallResult(CallStatus.MODEL_UNAVAILABLE, errorMessage = "Bad request $code")
                    }
                }
                else -> {
                    RawCallResult(CallStatus.NETWORK_ERROR, errorMessage = "خطأ شبكة ($code)")
                }
            }
        } catch (e: Exception) {
            RawCallResult(CallStatus.NETWORK_ERROR, errorMessage = "تعذر الاتصال: ${e.message ?: ""}")
        } finally {
            conn?.disconnect()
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
                summary = "استجابة غير مفهومة من النموذج",
                modelUsed = model,
                tokensUsed = tokens
            )
        }
    }
}
