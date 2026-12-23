package com.vyron.vyron.agent

import android.graphics.Rect
import com.vyron.vyron.accessibility.PrunedNode
import com.vyron.vyron.grounding.DisplayGeometry
import com.vyron.vyron.grounding.EncodedScreenshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class DualModelProvider(
    private val plannerAndReflector: GeminiUnifiedProvider,
    private val groundingBaseUrl: String,
    private val groundingApiKey: String,
    private val groundingModel: String
) : VisionAgentProvider {

    companion object {
        private val COORD_BOX_REGEX = Regex("""\[\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*,\s*(\d+(?:\.\d+)?)\s*]""")
        private val COORD_PAIR_REGEX = Regex("""(?:\(|\[|<point>)\s*(\d+(?:\.\d+)?)\s*[,\s]\s*(\d+(?:\.\d+)?)\s*(?:\)|\]|</point>)""")
    }

    override val providerName: String = "الوضع الثنائي (Gemini + ${groundingModel.ifBlank { "Grounding Model" }})"

    suspend fun testGroundingConnection(): ApiConnectionTestResult = withContext(Dispatchers.IO) {
        val url = resolveCompletionsEndpoint(groundingBaseUrl)
        if (url.isEmpty()) {
            return@withContext ApiConnectionTestResult(false, "أدخل رابط الخادم (Base URL) لمزوّد التوطين")
        }
        if (groundingModel.isBlank()) {
            return@withContext ApiConnectionTestResult(false, "أدخل اسم نموذج التوطين (مثل UI-TARS-1.5-7B أو Qwen3-VL)")
        }

        val payload = JSONObject().apply {
            put("model", groundingModel.trim())
            put("max_tokens", 16)
            put("temperature", 0.0)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", "Reply OK")
                )
            )
        }

        val res = postOpenAiCompatible(url, groundingApiKey.trim(), payload)
        if (res.ok) {
            ApiConnectionTestResult(
                ok = true,
                message = "تم الاتصال بنجاح بنموذج التوطين: $groundingModel",
                model = groundingModel
            )
        } else {
            ApiConnectionTestResult(
                ok = false,
                message = "فشل الاتصال بمزوّد التوطين (${res.httpCode}): ${res.errorMessage}"
            )
        }
    }

    override suspend fun planNextAction(
        goal: String,
        workingMemoryJson: String,
        cleanScreenshot: EncodedScreenshot,
        foregroundPackage: String,
        geometry: DisplayGeometry,
        prunedHints: List<PrunedNode>,
        mandatoryConstraint: String
    ): PlannerAction = withContext(Dispatchers.IO) {
        // 1) التخطيط عالي المستوى عبر Gemini Flash (تحديد النية ووصف العنصر البصري)
        val planned = plannerAndReflector.planIntentOnly(
            goal = goal,
            workingMemoryJson = workingMemoryJson,
            cleanScreenshot = cleanScreenshot,
            foregroundPackage = foregroundPackage,
            geometry = geometry,
            mandatoryConstraint = mandatoryConstraint
        )

        val needsVisualGrounding = planned.type == ActionType.TAP ||
            planned.type == ActionType.TYPE_TEXT ||
            planned.type == ActionType.DOUBLE_TAP ||
            planned.type == ActionType.LONG_PRESS

        if (!needsVisualGrounding) {
            return@withContext planned
        }

        val targetDesc = planned.targetDescription.ifBlank { planned.summaryAr.ifBlank { planned.subgoal } }

        // 2) التوطين البصري الدقيق عبر نموذج Grounding المتخصص (UI-TARS / AutoGLM / Qwen3-VL)
        val grounded = locateElementWithGrounder(
            screenshot = cleanScreenshot,
            targetDescription = targetDesc,
            isTextInput = planned.type == ActionType.TYPE_TEXT
        )

        if (!grounded.found) {
            // إذا فشل اتصال مزوّد التوطين، نعيد الخطأ بوضوح بدلاً من نقر عشوائي
            return@withContext planned.copy(
                type = ActionType.ERROR,
                summaryAr = "تعذّر تحديد موضع العنصر عبر نموذج التوطين: ${grounded.note}",
                tokensUsed = planned.tokensUsed + grounded.tokensUsed
            )
        }

        planned.copy(
            normX = grounded.normX,
            normY = grounded.normY,
            modelUsed = "${planned.modelUsed}+${grounded.modelUsed}",
            tokensUsed = planned.tokensUsed + grounded.tokensUsed
        )
    }

    override suspend fun regroundEditableTarget(
        goal: String,
        subgoal: String,
        originalAction: PlannerAction,
        zoomedCrop320: EncodedScreenshot?,
        cropRectInScreen: Rect?,
        fullScreenshot: EncodedScreenshot,
        editableCandidates: List<PrunedNode>,
        geometry: DisplayGeometry
    ): GroundingPointResult = withContext(Dispatchers.IO) {
        if (zoomedCrop320 != null) {
            val cropGround = locateElementWithGrounder(
                screenshot = zoomedCrop320,
                targetDescription = "editable text input box for: ${originalAction.targetDescription}",
                isTextInput = true
            )
            if (cropGround.found) {
                return@withContext cropGround.copy(isCropRelative = true)
            }
        }

        // خطة بديلة: فحص عناصر isEditable عبر Gemini
        plannerAndReflector.regroundEditableTarget(
            goal = goal,
            subgoal = subgoal,
            originalAction = originalAction,
            zoomedCrop320 = zoomedCrop320,
            cropRectInScreen = cropRectInScreen,
            fullScreenshot = fullScreenshot,
            editableCandidates = editableCandidates,
            geometry = geometry
        )
    }

    override suspend fun reflectStep(
        goal: String,
        subgoal: String,
        executedActionSummary: String,
        executedActionSignature: String,
        beforeWithRedDot: EncodedScreenshot,
        afterClean: EncodedScreenshot,
        workingMemoryJson: String
    ): ReflectorResult {
        return plannerAndReflector.reflectStep(
            goal = goal,
            subgoal = subgoal,
            executedActionSummary = executedActionSummary,
            executedActionSignature = executedActionSignature,
            beforeWithRedDot = beforeWithRedDot,
            afterClean = afterClean,
            workingMemoryJson = workingMemoryJson
        )
    }

    /** استدعاء نموذج التوطين البصري المتخصص بصيغة OpenAI-compatible Vision */
    private fun locateElementWithGrounder(
        screenshot: EncodedScreenshot,
        targetDescription: String,
        isTextInput: Boolean
    ): GroundingPointResult {
        val url = resolveCompletionsEndpoint(groundingBaseUrl)
        if (url.isEmpty() || groundingModel.isBlank()) {
            return GroundingPointResult(found = false, note = "إعدادات مزوّد التوطين غير مكتملة")
        }

        val roleHint = if (isTextInput) "an editable text input field" else "the UI element"
        val prompt =
            "GROUNDING MODE. Locate the exact visual center of $roleHint matching: \"$targetDescription\".\n" +
            "Image size is ${screenshot.width}x${screenshot.height}. Return ONLY JSON {\"x\": int, \"y\": int} in 0..1000 normalized coordinates (or click(start_box='(x,y)'))."

        val dataUri = "data:${screenshot.mimeType};base64,${screenshot.base64}"
        val contentArr = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject()
                    .put("type", "image_url")
                    .put("image_url", JSONObject().put("url", dataUri))
            )

        val payload = JSONObject().apply {
            put("model", groundingModel.trim())
            put("temperature", 0.0)
            put("max_tokens", 96)
            put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", contentArr)
                )
            )
        }

        val res = postOpenAiCompatible(url, groundingApiKey.trim(), payload)
        if (!res.ok) {
            return GroundingPointResult(
                found = false,
                note = "HTTP ${res.httpCode}: ${res.errorMessage}",
                modelUsed = groundingModel
            )
        }

        val parsed = parseGroundingCoordinates(res.text, screenshot.width, screenshot.height)
        return if (parsed != null) {
            GroundingPointResult(
                found = true,
                normX = parsed.first,
                normY = parsed.second,
                modelUsed = groundingModel,
                tokensUsed = res.tokens
            )
        } else {
            GroundingPointResult(
                found = false,
                note = "لم يُرجع النموذج إحداثيات صالحة",
                modelUsed = groundingModel,
                tokensUsed = res.tokens
            )
        }
    }

    /** تحليل مرن لإحداثيات UI-TARS وAutoGLM وQwen3-VL (JSON / start_box / point / bbox) وتحويلها لـ 0..1000 */
    private fun parseGroundingCoordinates(
        raw: String,
        imgWidth: Int,
        imgHeight: Int
    ): Pair<Double, Double>? {
        val text = raw.trim()

        // 1) JSON صريح {"x": ..., "y": ...}
        try {
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start >= 0 && end > start) {
                val obj = JSONObject(text.substring(start, end + 1))
                if (obj.has("x") && obj.has("y")) {
                    return normalizeRawPair(obj.getDouble("x"), obj.getDouble("y"), imgWidth, imgHeight)
                }
                val pt = obj.optJSONArray("point") ?: obj.optJSONArray("coordinates")
                if (pt != null && pt.length() >= 2) {
                    return normalizeRawPair(pt.getDouble(0), pt.getDouble(1), imgWidth, imgHeight)
                }
                val bbox = obj.optJSONArray("bbox") ?: obj.optJSONArray("box_2d")
                if (bbox != null && bbox.length() >= 4) {
                    val cx = (bbox.getDouble(0) + bbox.getDouble(2)) / 2.0
                    val cy = (bbox.getDouble(1) + bbox.getDouble(3)) / 2.0
                    return normalizeRawPair(cx, cy, imgWidth, imgHeight)
                }
            }
        } catch (_: Exception) {
        }

        // 2) صندوق رباعي [x1, y1, x2, y2] -> حساب المركز
        COORD_BOX_REGEX.find(text)?.let { m ->
            val x1 = m.groupValues[1].toDouble()
            val y1 = m.groupValues[2].toDouble()
            val x2 = m.groupValues[3].toDouble()
            val y2 = m.groupValues[4].toDouble()
            return normalizeRawPair((x1 + x2) / 2.0, (y1 + y2) / 2.0, imgWidth, imgHeight)
        }

        // 3) زوج إحداثيات مثل (450, 220) أو <point>450 220</point> أو start_box='(450,220)'
        COORD_PAIR_REGEX.find(text)?.let { m ->
            val x = m.groupValues[1].toDouble()
            val y = m.groupValues[2].toDouble()
            return normalizeRawPair(x, y, imgWidth, imgHeight)
        }

        return null
    }

    private fun normalizeRawPair(
        rx: Double,
        ry: Double,
        imgW: Int,
        imgH: Int
    ): Pair<Double, Double> {
        return when {
            rx in 0.0..1.0 && ry in 0.0..1.0 -> Pair(rx * 1000.0, ry * 1000.0)
            rx > 1000.0 || ry > 1000.0 -> Pair(
                ((rx / imgW.coerceAtLeast(1)) * 1000.0).coerceIn(0.0, 1000.0),
                ((ry / imgH.coerceAtLeast(1)) * 1000.0).coerceIn(0.0, 1000.0)
            )
            else -> Pair(rx.coerceIn(0.0, 1000.0), ry.coerceIn(0.0, 1000.0))
        }
    }

    private fun resolveCompletionsEndpoint(rawBase: String): String {
        val base = rawBase.trim().trimEnd('/')
        if (base.isEmpty()) return ""
        return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
    }

    private data class OpenAiRawRes(
        val ok: Boolean,
        val httpCode: Int = 0,
        val text: String = "",
        val tokens: Int = 0,
        val errorMessage: String = ""
    )

    private fun postOpenAiCompatible(
        endpoint: String,
        bearerKey: String,
        payload: JSONObject
    ): OpenAiRawRes {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (bearerKey.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearerKey")
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()

            if (code in 200..299) {
                val root = JSONObject(body)
                val msg = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                val content = msg?.optString("content", "").orEmpty().trim()
                val tokens = root.optJSONObject("usage")?.optInt("total_tokens", 0) ?: 0
                OpenAiRawRes(ok = true, httpCode = code, text = content, tokens = tokens)
            } else {
                val err = try {
                    JSONObject(body).optJSONObject("error")?.optString("message", "").orEmpty().ifBlank { "HTTP $code" }
                } catch (_: Exception) {
                    "HTTP $code"
                }
                OpenAiRawRes(ok = false, httpCode = code, errorMessage = err.take(120))
            }
        } catch (e: Exception) {
            OpenAiRawRes(ok = false, httpCode = 0, errorMessage = e.message ?: "خطأ شبكة")
        } finally {
            conn?.disconnect()
        }
    }
}
