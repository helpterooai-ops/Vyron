package com.vyron.vyron.agent

import android.content.Context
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ApiConnectionTestResult(
    val ok: Boolean,
    val message: String,
    val model: String = ""
)

data class AudioTranscriptionResult(
    val ok: Boolean,
    val transcript: String = "",
    val tokensUsed: Int = 0,
    val modelUsed: String = ""
)

class GeminiUnifiedProvider(
    private val context: Context,
    private val apiKey: String
) : VisionAgentProvider {

    companion object {
        private const val CACHE_PREFS = "vyron_gemini_provider_v6"
        private const val STUDIO_BASE = "https://generativelanguage.googleapis.com/v1beta"

        private val DEFAULT_MODELS = listOf(
            "gemini-3.5-flash",
            "gemini-3.1-flash",
            "gemini-3-flash-preview",
            "gemini-2.5-computer-use-preview-10-2025",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite"
        )

        private val modelCooldownUntil = ConcurrentHashMap<String, Long>()
        private val modelsWithoutComputerUseTool = ConcurrentHashMap.newKeySet<String>()

        @Volatile
        private var cachedModels: List<String> = emptyList()

        fun clearRuntimeCaches() {
            modelCooldownUntil.clear()
            modelsWithoutComputerUseTool.clear()
        }
    }

    override val providerName: String = "Gemini الموحّد (Mobile Computer Use)"

    private val unifiedSystemPrompt =
        "You are Vyron, a general-purpose autonomous Android GUI agent.\n" +
        "You receive a CLEAN WebP screenshot (zero artificial overlays) and a compact JSON Working Memory.\n" +
        "Coordinate system: normalized integers 0..1000 where (0,0) is top-left and (1000,1000) is bottom-right of the screenshot.\n" +
        "Always check working_memory.committed_ledger and mandatory_constraint BEFORE acting. NEVER repeat an action already committed.\n" +
        "If calling a computer_use function, provide accurate 0..1000 coordinates. Otherwise return ONLY 1 raw JSON object:\n" +
        "{\n" +
        "  \"action\": \"TAP|TYPE_TEXT|DOUBLE_TAP|LONG_PRESS|SWIPE|OPEN_APP|BACK|HOME|WAIT|DONE|ASK_USER\",\n" +
        "  \"subgoal\": \"current concise subgoal\",\n" +
        "  \"target_description\": \"exact visual description of UI target\",\n" +
        "  \"x\": 500, \"y\": 500,\n" +
        "  \"end_x\": 500, \"end_y\": 250,\n" +
        "  \"direction\": \"up|down|left|right\",\n" +
        "  \"text\": \"text to type\",\n" +
        "  \"submit\": true,\n" +
        "  \"app_name\": \"app name when OPEN_APP\",\n" +
        "  \"is_sensitive\": false,\n" +
        "  \"subgoals\": [\"subgoal 1\", \"subgoal 2\"],\n" +
        "  \"summary_ar\": \"وصف عربي مختصر للخطوة\"\n" +
        "}\n" +
        "Rules: Visually inspect every element. Distinguish search bars from result items by position and role. " +
        "If a required bar is scrolled out of view, SWIPE down to reveal it. Set is_sensitive=true ONLY for irreversible Send/Delete/Pay/Call actions. " +
        "Emit DONE only when the screenshot visually confirms the entire Goal is fulfilled."

    private val intentOnlySystemPrompt =
        "You are Vyron's high-level Android Planner (Dual-Model mode). A specialized visual grounding model will locate exact pixels.\n" +
        "Inspect the clean WebP screenshot and JSON Working Memory, then output ONLY 1 raw JSON object:\n" +
        "{\n" +
        "  \"action\": \"TAP|TYPE_TEXT|DOUBLE_TAP|LONG_PRESS|SWIPE|OPEN_APP|BACK|HOME|WAIT|DONE|ASK_USER\",\n" +
        "  \"subgoal\": \"current concise subgoal\",\n" +
        "  \"target_description\": \"precise, unambiguous visual description of the exact button/icon/input/card to interact with (include text, icon shape, color, and screen region)\",\n" +
        "  \"direction\": \"up|down|left|right\",\n" +
        "  \"text\": \"text to type\",\n" +
        "  \"submit\": true,\n" +
        "  \"app_name\": \"app name\",\n" +
        "  \"is_sensitive\": false,\n" +
        "  \"subgoals\": [\"subgoal 1\", \"subgoal 2\"],\n" +
        "  \"summary_ar\": \"وصف عربي مختصر\"\n" +
        "}\n" +
        "Respect committed_ledger and mandatory_constraint strictly. Emit DONE only when the entire Goal is visibly complete."

    private val reflectorSystemPrompt =
        "You are Vyron's strict Reflector / Verifier. Compare Screenshot 1 (BEFORE action, with a small red dot showing the exact executed tap/input point) " +
        "against Screenshot 2 (AFTER action, clean).\n" +
        "Determine objectively whether the action achieved its subgoal and whether any irreversible real-world action (sending a message, deleting an item, placing a call, payment, posting) was actually committed.\n" +
        "Return ONLY 1 raw JSON object:\n" +
        "{\n" +
        "  \"status\": \"SUCCESS|PARTIAL|NO_EFFECT|WRONG_STATE|SENSITIVE_GATE\",\n" +
        "  \"factual_delta\": \"concise factual description of what visibly changed on screen\",\n" +
        "  \"is_irreversible_committed\": false,\n" +
        "  \"irreversible_action_key\": \"short stable key if irreversible action committed, else empty\",\n" +
        "  \"completed_subgoal\": \"exact subgoal title completed if SUCCESS, else empty\",\n" +
        "  \"goal_completed\": false\n" +
        "}"

    suspend fun testConnection(): ApiConnectionTestResult = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext ApiConnectionTestResult(false, "أدخل مفتاح Gemini API أولاً")

        clearRuntimeCaches()
        val discovery = discoverAvailableModels(key)
        if (discovery.authFailed) {
            return@withContext ApiConnectionTestResult(
                false,
                "مفتاح Gemini مرفوض (${discovery.httpCode}): ${discovery.errorMessage}"
            )
        }

        val candidates = if (discovery.models.isNotEmpty()) discovery.models else DEFAULT_MODELS
        var lastErr = discovery.errorMessage

        for (model in candidates) {
            val res = callGeminiApi(
                model = model,
                systemInstruction = "Reply with OK",
                userParts = JSONArray().put(JSONObject().put("text", "ping")),
                maxOutputTokens = 24,
                jsonMode = false,
                attachComputerUseTool = false
            )
            when (res.status) {
                HttpStatus.SUCCESS -> {
                    val ordered = listOf(model) + candidates.filter { it != model }
                    saveCachedModels(ordered)
                    return@withContext ApiConnectionTestResult(
                        ok = true,
                        message = "تم الاتصال بنجاح عبر Google AI Studio — النموذج النشط: $model",
                        model = model
                    )
                }
                HttpStatus.RATE_LIMITED -> {
                    val ordered = listOf(model) + candidates.filter { it != model }
                    saveCachedModels(ordered)
                    return@withContext ApiConnectionTestResult(
                        ok = true,
                        message = "المفتاح متصل عبر Google AI Studio (ضغط مؤقت على الحصة)",
                        model = model
                    )
                }
                HttpStatus.AUTH_ERROR -> {
                    return@withContext ApiConnectionTestResult(
                        false,
                        "المفتاح مرفوض (${res.httpCode}): ${res.errorMessage}"
                    )
                }
                else -> {
                    if (lastErr.isBlank()) lastErr = "${res.httpCode}: ${res.errorMessage}"
                }
            }
        }

        ApiConnectionTestResult(false, "تعذر الاتصال: ${lastErr.ifBlank { "تحقق من الإنترنت والمفتاح" }}")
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
        val key = apiKey.trim()
        if (key.isEmpty()) {
            return@withContext PlannerAction(type = ActionType.ERROR, summaryAr = "مفتاح Gemini غير مضبوط")
        }

        val editableSummary = prunedHints
            .filter { it.isEditable && it.isEnabled }
            .take(5)
            .joinToString(" | ") { n ->
                val nx = ((n.visibleBounds.exactCenterX() / geometry.screenWidth) * 1000).toInt()
                val ny = ((n.visibleBounds.exactCenterY() / geometry.screenHeight) * 1000).toInt()
                "INPUT(${n.displayLabel.take(24)})@($nx,$ny)"
            }

        val userText = buildString {
            append("Goal: ").append(goal)
            append("\nForegroundPackage: ").append(foregroundPackage.ifBlank { "unknown" })
            append("\nOrientation: ").append(if (geometry.isLandscape) "LANDSCAPE" else "PORTRAIT")
            append("\nWorkingMemory: ").append(workingMemoryJson)
            if (editableSummary.isNotBlank()) {
                append("\nVisibleEditableInputs: ").append(editableSummary)
            }
            if (mandatoryConstraint.isNotBlank()) {
                append("\nMANDATORY_CONSTRAINT: ").append(mandatoryConstraint)
            }
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", userText))
            .put(inlineImagePart(cleanScreenshot))

        val models = loadCandidateModels()
        val now = System.currentTimeMillis()
        var lastErr = "تعذر الاتصال بـ Gemini"

        for (model in models) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue

            val useTool = !modelsWithoutComputerUseTool.contains(model) && shouldAttemptComputerUseTool(model)
            val res = callGeminiApi(
                model = model,
                systemInstruction = unifiedSystemPrompt,
                userParts = parts,
                maxOutputTokens = 420,
                jsonMode = !useTool,
                attachComputerUseTool = useTool
            )

            // إذا رفض النموذج مخطط computer_use، نحفظ ذلك ونعيد الطلب فوراً بصيغة JSON القياسية
            if (useTool && res.status == HttpStatus.BAD_REQUEST &&
                (res.errorMessage.contains("computer_use", true) ||
                    res.errorMessage.contains("tool", true) ||
                    res.errorMessage.contains("ENVIRONMENT_MOBILE", true))
            ) {
                modelsWithoutComputerUseTool.add(model)
                val retry = callGeminiApi(
                    model = model,
                    systemInstruction = unifiedSystemPrompt,
                    userParts = parts,
                    maxOutputTokens = 420,
                    jsonMode = true,
                    attachComputerUseTool = false
                )
                if (retry.status == HttpStatus.SUCCESS) {
                    return@withContext parsePlannerResponse(retry, model)
                }
                lastErr = retry.errorMessage
                continue
            }

            when (res.status) {
                HttpStatus.SUCCESS -> return@withContext parsePlannerResponse(res, model)
                HttpStatus.RATE_LIMITED -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                    lastErr = "امتلاء حصة $model مؤقتاً — جاري التبديل"
                }
                HttpStatus.NOT_FOUND, HttpStatus.BAD_REQUEST -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                    lastErr = res.errorMessage
                }
                HttpStatus.AUTH_ERROR -> {
                    return@withContext PlannerAction(
                        type = ActionType.ERROR,
                        summaryAr = "مفتاح Gemini مرفوض (${res.httpCode})"
                    )
                }
                HttpStatus.NETWORK_ERROR -> lastErr = res.errorMessage
            }
        }

        PlannerAction(type = ActionType.ERROR, summaryAr = lastErr)
    }

    /** تخطيط النية فقط (يُستخدم في الوضع الثنائي قبل استدعاء نموذج التوطين المتخصص) */
    suspend fun planIntentOnly(
        goal: String,
        workingMemoryJson: String,
        cleanScreenshot: EncodedScreenshot,
        foregroundPackage: String,
        geometry: DisplayGeometry,
        mandatoryConstraint: String
    ): PlannerAction = withContext(Dispatchers.IO) {
        val userText = buildString {
            append("Goal: ").append(goal)
            append("\nForegroundPackage: ").append(foregroundPackage.ifBlank { "unknown" })
            append("\nOrientation: ").append(if (geometry.isLandscape) "LANDSCAPE" else "PORTRAIT")
            append("\nWorkingMemory: ").append(workingMemoryJson)
            if (mandatoryConstraint.isNotBlank()) {
                append("\nMANDATORY_CONSTRAINT: ").append(mandatoryConstraint)
            }
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", userText))
            .put(inlineImagePart(cleanScreenshot))

        val models = loadCandidateModels().sortedBy { if (it.contains("flash-lite", true)) 0 else 1 }
        val now = System.currentTimeMillis()
        var lastErr = "تعذر التخطيط عبر Gemini"

        for (model in models) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue
            val res = callGeminiApi(
                model = model,
                systemInstruction = intentOnlySystemPrompt,
                userParts = parts,
                maxOutputTokens = 360,
                jsonMode = true,
                attachComputerUseTool = false
            )
            when (res.status) {
                HttpStatus.SUCCESS -> return@withContext parsePlannerResponse(res, model)
                HttpStatus.RATE_LIMITED -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                    lastErr = res.errorMessage
                }
                HttpStatus.NOT_FOUND, HttpStatus.BAD_REQUEST -> {
                    modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                    lastErr = res.errorMessage
                }
                HttpStatus.AUTH_ERROR -> {
                    return@withContext PlannerAction(type = ActionType.ERROR, summaryAr = "مفتاح Gemini مرفوض")
                }
                HttpStatus.NETWORK_ERROR -> lastErr = res.errorMessage
            }
        }
        PlannerAction(type = ActionType.ERROR, summaryAr = lastErr)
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
        val candidatesText = editableCandidates.joinToString("\n") { n ->
            val nx = ((n.visibleBounds.exactCenterX() / geometry.screenWidth) * 1000).toInt()
            val ny = ((n.visibleBounds.exactCenterY() / geometry.screenHeight) * 1000).toInt()
            "index=${n.index} | role=${n.role} | label='${n.displayLabel}' | center=($nx,$ny)"
        }

        val prompt = buildString {
            append("Role sanity check rejected previous TYPE_TEXT coordinates because the tapped node was NOT editable.\n")
            append("Goal: ").append(goal).append('\n')
            append("Subgoal: ").append(subgoal).append('\n')
            append("Target description: ").append(originalAction.targetDescription).append('\n')
            append("Text to type: ").append(originalAction.text).append('\n')
            if (candidatesText.isNotBlank()) {
                append("Known visible isEditable inputs on screen:\n").append(candidatesText).append('\n')
            } else {
                append("No isEditable inputs were detected in the accessibility tree.\n")
            }
            if (zoomedCrop320 != null) {
                append("Image 1 is a 320x320 zoomed crop around the previous point. Image 2 is the full clean screen.\n")
            }
            append("Return ONLY 1 JSON object:\n")
            append("{\"found\":true,\"editable_index\":-1,\"use_crop\":false,\"x\":500,\"y\":500,\"note\":\"reason\"}\n")
            append("Prefer setting editable_index to a matching index from Known visible isEditable inputs if one fits. Otherwise set x,y (0..1000) on the crop (use_crop=true) or full screen (use_crop=false), or found=false if no text input box is open.")
        }

        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (zoomedCrop320 != null) parts.put(inlineImagePart(zoomedCrop320))
        parts.put(inlineImagePart(fullScreenshot))

        val models = loadCandidateModels()
        val now = System.currentTimeMillis()
        for (model in models) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue
            val res = callGeminiApi(
                model = model,
                systemInstruction = "You are a precise UI input field verifier. Output strict JSON only.",
                userParts = parts,
                maxOutputTokens = 180,
                jsonMode = true,
                attachComputerUseTool = false
            )
            if (res.status == HttpStatus.SUCCESS) {
                return@withContext parseRegroundJson(res.rawText, model, res.tokens)
            } else if (res.status == HttpStatus.RATE_LIMITED) {
                modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
            }
        }
        GroundingPointResult(found = false, note = "reground_failed")
    }

    override suspend fun reflectStep(
        goal: String,
        subgoal: String,
        executedActionSummary: String,
        executedActionSignature: String,
        beforeWithRedDot: EncodedScreenshot,
        afterClean: EncodedScreenshot,
        workingMemoryJson: String
    ): ReflectorResult = withContext(Dispatchers.IO) {
        val prompt = buildString {
            append("Goal: ").append(goal)
            append("\nCurrentSubgoal: ").append(subgoal)
            append("\nExecutedAction: ").append(executedActionSummary)
            append("\nActionSignature: ").append(executedActionSignature)
            append("\nWorkingMemory: ").append(workingMemoryJson)
            append("\nImage 1 = BEFORE (small red dot marks the exact interacted location). Image 2 = AFTER (clean).")
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(inlineImagePart(beforeWithRedDot))
            .put(inlineImagePart(afterClean))

        // للتحقق نفضل النماذج السريعة والدقيقة
        val models = loadCandidateModels().sortedBy { if (it.contains("flash-lite", true)) 0 else 1 }
        val now = System.currentTimeMillis()

        for (model in models) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue
            val res = callGeminiApi(
                model = model,
                systemInstruction = reflectorSystemPrompt,
                userParts = parts,
                maxOutputTokens = 260,
                jsonMode = true,
                attachComputerUseTool = false
            )
            when (res.status) {
                HttpStatus.SUCCESS -> return@withContext parseReflectorJson(res.rawText, model, res.tokens)
                HttpStatus.RATE_LIMITED -> modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                HttpStatus.NOT_FOUND, HttpStatus.BAD_REQUEST ->
                    modelCooldownUntil[model] = System.currentTimeMillis() + 20 * 60_000L
                else -> break
            }
        }

        ReflectorResult(
            status = ReflectorStatus.PARTIAL,
            factualDelta = "تعذّر التحقق السحابي من هذه الخطوة",
            isIrreversibleCommitted = false
        )
    }

    /** تحويل مقطع صوتي مضغوط (Opus/OGG أو WAV) إلى نص عربي دقيق عبر Gemini Native Audio */
    suspend fun transcribeAudio(
        audioBase64: String,
        mimeType: String,
        routinesHint: String
    ): AudioTranscriptionResult = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext AudioTranscriptionResult(false)

        val prompt = buildString {
            append("Transcribe this Arabic/English phone voice command accurately (supports Yemeni, Gulf, Egyptian, Levantine dialects and English app/channel names).\n")
            append("Return ONLY 1 JSON object: {\"ok\":true,\"text\":\"clean command text\"}.\n")
            append("Strip any leading wake word like 'فايرون' or 'يا فايرون'. If audio is silence or unintelligible noise, return {\"ok\":false,\"text\":\"\"}.")
            if (routinesHint.isNotBlank()) {
                append("\nUser shortcut phrases for reference: ").append(routinesHint)
            }
        }

        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", mimeType)
                        .put("data", audioBase64)
                )
            )

        val models = loadCandidateModels().sortedBy { if (it.contains("flash-lite", true)) 0 else 1 }
        val now = System.currentTimeMillis()

        for (model in models) {
            if (now < (modelCooldownUntil[model] ?: 0L)) continue
            val res = callGeminiApi(
                model = model,
                systemInstruction = "Accurate Arabic/English speech-to-text assistant. Output strict JSON only.",
                userParts = parts,
                maxOutputTokens = 140,
                jsonMode = true,
                attachComputerUseTool = false
            )
            when (res.status) {
                HttpStatus.SUCCESS -> {
                    return@withContext try {
                        val obj = extractJsonObject(res.rawText)
                        val ok = obj.optBoolean("ok", false) || obj.optInt("ok", 0) == 1
                        val text = obj.optString("text", "").trim()
                        AudioTranscriptionResult(
                            ok = ok && text.isNotEmpty(),
                            transcript = text,
                            tokensUsed = res.tokens,
                            modelUsed = model
                        )
                    } catch (_: Exception) {
                        AudioTranscriptionResult(false)
                    }
                }
                HttpStatus.RATE_LIMITED -> modelCooldownUntil[model] = System.currentTimeMillis() + 65_000L
                else -> continue
            }
        }
        AudioTranscriptionResult(false)
    }

    private fun shouldAttemptComputerUseTool(model: String): Boolean {
        val m = model.lowercase(Locale.ROOT)
        return m.contains("computer-use") || m.contains("3.5") || m.contains("3.6") || m.contains("3.8")
    }

    private fun inlineImagePart(img: EncodedScreenshot): JSONObject {
        return JSONObject().put(
            "inlineData",
            JSONObject()
                .put("mimeType", img.mimeType)
                .put("data", img.base64)
        )
    }

    private fun saveCachedModels(models: List<String>) {
        cachedModels = models
        context.applicationContext
            .getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("models", models.joinToString(","))
            .apply()
    }

    private fun loadCandidateModels(): List<String> {
        if (cachedModels.isNotEmpty()) return cachedModels
        val saved = context.applicationContext
            .getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getString("models", "")
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (saved.isNotEmpty()) {
            cachedModels = saved
            return saved
        }
        return DEFAULT_MODELS
    }

    private data class DiscoveryResult(
        val models: List<String> = emptyList(),
        val authFailed: Boolean = false,
        val httpCode: Int = 0,
        val errorMessage: String = ""
    )

    private fun discoverAvailableModels(key: String): DiscoveryResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("$STUDIO_BASE/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
                setRequestProperty("x-goog-api-key", key)
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()

            if (code !in 200..299) {
                val msg = extractApiError(body, code)
                val isAuth = code == 401 || code == 403 || (code == 400 && msg.contains("API", true))
                return DiscoveryResult(authFailed = isAuth, httpCode = code, errorMessage = msg)
            }

            val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
            val excluded = listOf("embedding", "tts", "image", "imagen", "veo", "aqa", "robotics", "gemma", "learnlm")
            val valid = mutableListOf<String>()

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").substringAfter("models/").trim()
                if (!name.startsWith("gemini-")) continue
                if (excluded.any { name.contains(it, ignoreCase = true) }) continue

                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        valid.add(name)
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
        val n = name.lowercase(Locale.ROOT)
        val tier = when {
            n.contains("3.5-flash") || n.contains("3.6-flash") || n.contains("3.8-flash") -> 0
            n.contains("computer-use") -> 1
            n.contains("3-flash") || n.contains("3.1-flash") -> 2
            n.contains("2.5-flash") && !n.contains("lite") -> 3
            n.contains("2.5-flash-lite") -> 5
            n.contains("pro") -> 20
            else -> 40
        }
        val penalty = if (n.contains("exp")) 4 else 0
        return tier + penalty
    }

    private enum class HttpStatus {
        SUCCESS, RATE_LIMITED, NOT_FOUND, BAD_REQUEST, AUTH_ERROR, NETWORK_ERROR
    }

    private data class RawGeminiResponse(
        val status: HttpStatus,
        val httpCode: Int = 0,
        val rawText: String = "",
        val functionCallName: String = "",
        val functionCallArgs: JSONObject? = null,
        val tokens: Int = 0,
        val errorMessage: String = ""
    )

    private fun callGeminiApi(
        model: String,
        systemInstruction: String,
        userParts: JSONArray,
        maxOutputTokens: Int,
        jsonMode: Boolean,
        attachComputerUseTool: Boolean
    ): RawGeminiResponse {
        var conn: HttpURLConnection? = null
        return try {
            val url = "$STUDIO_BASE/models/$model:generateContent"
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey.trim())
            }

            val genConfig = JSONObject()
                .put("temperature", 0.15)
                .put("maxOutputTokens", maxOutputTokens)
            if (jsonMode) {
                genConfig.put("responseMimeType", "application/json")
            }

            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
                )
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", userParts)
                    )
                )
                put("generationConfig", genConfig)

                if (attachComputerUseTool) {
                    put(
                        "tools",
                        JSONArray().put(
                            JSONObject().put(
                                "computer_use",
                                JSONObject().put("environment", "ENVIRONMENT_MOBILE")
                            )
                        )
                    )
                }
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() } }.orEmpty()

            when {
                code in 200..299 -> {
                    val root = JSONObject(body)
                    val partsArr = root.optJSONArray("candidates")
                        ?.optJSONObject(0)
                        ?.optJSONObject("content")
                        ?.optJSONArray("parts")
                        ?: JSONArray()

                    var textOut = ""
                    var fnName = ""
                    var fnArgs: JSONObject? = null
                    for (i in 0 until partsArr.length()) {
                        val part = partsArr.optJSONObject(i) ?: continue
                        val fc = part.optJSONObject("functionCall")
                        if (fc != null && fnName.isEmpty()) {
                            fnName = fc.optString("name", "")
                            fnArgs = fc.optJSONObject("args")
                        }
                        val t = part.optString("text", "")
                        if (t.isNotBlank()) textOut = if (textOut.isEmpty()) t else "$textOut\n$t"
                    }

                    val tokens = root.optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
                    RawGeminiResponse(
                        status = HttpStatus.SUCCESS,
                        httpCode = code,
                        rawText = textOut.trim(),
                        functionCallName = fnName,
                        functionCallArgs = fnArgs,
                        tokens = tokens
                    )
                }
                code == 429 || code == 503 ->
                    RawGeminiResponse(HttpStatus.RATE_LIMITED, code, errorMessage = "ضغط مؤقت ($code)")
                code == 404 ->
                    RawGeminiResponse(HttpStatus.NOT_FOUND, code, errorMessage = extractApiError(body, code))
                code == 401 || code == 403 ->
                    RawGeminiResponse(HttpStatus.AUTH_ERROR, code, errorMessage = extractApiError(body, code))
                code == 400 -> {
                    val msg = extractApiError(body, code)
                    val isAuth = msg.contains("API_KEY", true) || msg.contains("invalid api key", true)
                    RawGeminiResponse(
                        status = if (isAuth) HttpStatus.AUTH_ERROR else HttpStatus.BAD_REQUEST,
                        httpCode = code,
                        errorMessage = msg
                    )
                }
                else ->
                    RawGeminiResponse(HttpStatus.NETWORK_ERROR, code, errorMessage = extractApiError(body, code))
            }
        } catch (e: Exception) {
            RawGeminiResponse(HttpStatus.NETWORK_ERROR, 0, errorMessage = "خطأ اتصال: ${e.message ?: "شبكة"}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun parsePlannerResponse(res: RawGeminiResponse, model: String): PlannerAction {
        // 1) معالجة استدعاء أداة Computer Use (ENVIRONMENT_MOBILE) إذا أعادها النموذج
        if (res.functionCallName.isNotBlank()) {
            return mapComputerUseCall(res.functionCallName, res.functionCallArgs ?: JSONObject(), model, res.tokens)
        }

        // 2) معالجة JSON المهيكل
        return try {
            val obj = extractJsonObject(res.rawText)
            val actionRaw = obj.optString("action", obj.optString("a", "DONE"))
            val type = ActionType.fromWire(actionRaw)

            val subgoalsList = mutableListOf<String>()
            val sgArr = obj.optJSONArray("subgoals")
            if (sgArr != null) {
                for (i in 0 until sgArr.length()) {
                    val item = sgArr.optString(i, "").trim()
                    if (item.isNotEmpty()) subgoalsList.add(item)
                }
            }

            PlannerAction(
                type = type,
                subgoal = obj.optString("subgoal", "").trim(),
                targetDescription = obj.optString("target_description", "").trim(),
                normX = if (obj.has("x") && !obj.isNull("x")) obj.optDouble("x") else null,
                normY = if (obj.has("y") && !obj.isNull("y")) obj.optDouble("y") else null,
                endNormX = if (obj.has("end_x") && !obj.isNull("end_x")) obj.optDouble("end_x") else null,
                endNormY = if (obj.has("end_y") && !obj.isNull("end_y")) obj.optDouble("end_y") else null,
                direction = obj.optString("direction", obj.optString("d", "up")).lowercase(Locale.ROOT),
                text = obj.optString("text", obj.optString("t", "")),
                submit = obj.optBoolean("submit", false) || obj.optInt("submit", 0) == 1,
                appName = obj.optString("app_name", obj.optString("v", "")).trim(),
                isSensitive = obj.optBoolean("is_sensitive", false) || obj.optInt("is_sensitive", 0) == 1,
                reasoning = obj.optString("reasoning", ""),
                summaryAr = obj.optString("summary_ar", obj.optString("s", "جاري التنفيذ")),
                proposedSubgoals = subgoalsList,
                modelUsed = model,
                tokensUsed = res.tokens
            )
        } catch (_: Exception) {
            PlannerAction(
                type = ActionType.ERROR,
                summaryAr = "استجابة غير مفهومة من محرك التخطيط",
                modelUsed = model,
                tokensUsed = res.tokens
            )
        }
    }

    private fun mapComputerUseCall(
        name: String,
        args: JSONObject,
        model: String,
        tokens: Int
    ): PlannerAction {
        val fn = name.lowercase(Locale.ROOT)
        val x = if (args.has("x")) args.optDouble("x") else null
        val y = if (args.has("y")) args.optDouble("y") else null

        return when (fn) {
            "click_at", "tap_at", "tap" -> PlannerAction(
                type = ActionType.TAP,
                normX = x,
                normY = y,
                targetDescription = args.optString("description", "element"),
                summaryAr = "نقر بصري",
                modelUsed = model,
                tokensUsed = tokens
            )
            "double_click_at", "double_tap_at" -> PlannerAction(
                type = ActionType.DOUBLE_TAP,
                normX = x,
                normY = y,
                summaryAr = "نقر مزدوج",
                modelUsed = model,
                tokensUsed = tokens
            )
            "long_press_at" -> PlannerAction(
                type = ActionType.LONG_PRESS,
                normX = x,
                normY = y,
                summaryAr = "ضغط مطوّل",
                modelUsed = model,
                tokensUsed = tokens
            )
            "type_text_at" -> PlannerAction(
                type = ActionType.TYPE_TEXT,
                normX = x,
                normY = y,
                text = args.optString("text", ""),
                submit = args.optBoolean("press_enter", false),
                summaryAr = "كتابة نص",
                modelUsed = model,
                tokensUsed = tokens
            )
            "scroll_document", "scroll_at", "swipe" -> PlannerAction(
                type = ActionType.SWIPE,
                normX = x,
                normY = y,
                direction = args.optString("direction", "up"),
                summaryAr = "تمرير الشاشة",
                modelUsed = model,
                tokensUsed = tokens
            )
            "open_app", "launch_app" -> PlannerAction(
                type = ActionType.OPEN_APP,
                appName = args.optString("app_name", args.optString("name", "")),
                summaryAr = "فتح تطبيق",
                modelUsed = model,
                tokensUsed = tokens
            )
            "go_back", "navigate_back" -> PlannerAction(
                type = ActionType.BACK,
                summaryAr = "رجوع",
                modelUsed = model,
                tokensUsed = tokens
            )
            "go_home", "navigate_home" -> PlannerAction(
                type = ActionType.HOME,
                summaryAr = "الرئيسية",
                modelUsed = model,
                tokensUsed = tokens
            )
            "wait_5_seconds", "wait" -> PlannerAction(
                type = ActionType.WAIT,
                summaryAr = "انتظار",
                modelUsed = model,
                tokensUsed = tokens
            )
            else -> PlannerAction(
                type = ActionType.WAIT,
                summaryAr = "انتظار استقرار الشاشة",
                modelUsed = model,
                tokensUsed = tokens
            )
        }
    }

    private fun parseRegroundJson(raw: String, model: String, tokens: Int): GroundingPointResult {
        return try {
            val obj = extractJsonObject(raw)
            GroundingPointResult(
                found = obj.optBoolean("found", false),
                normX = obj.optDouble("x", -1.0),
                normY = obj.optDouble("y", -1.0),
                isCropRelative = obj.optBoolean("use_crop", false),
                selectedEditableIndex = obj.optInt("editable_index", -1),
                note = obj.optString("note", ""),
                modelUsed = model,
                tokensUsed = tokens
            )
        } catch (_: Exception) {
            GroundingPointResult(found = false, modelUsed = model, tokensUsed = tokens)
        }
    }

    private fun parseReflectorJson(raw: String, model: String, tokens: Int): ReflectorResult {
        return try {
            val obj = extractJsonObject(raw)
            ReflectorResult(
                status = ReflectorStatus.fromWire(obj.optString("status", "PARTIAL")),
                factualDelta = obj.optString("factual_delta", "").trim(),
                isIrreversibleCommitted = obj.optBoolean("is_irreversible_committed", false),
                irreversibleActionKey = obj.optString("irreversible_action_key", "").trim(),
                completedSubgoal = obj.optString("completed_subgoal", "").trim(),
                goalCompleted = obj.optBoolean("goal_completed", false),
                modelUsed = model,
                tokensUsed = tokens
            )
        } catch (_: Exception) {
            ReflectorResult(
                status = ReflectorStatus.PARTIAL,
                factualDelta = "تعذر تحليل استجابة وحدة التحقق",
                isIrreversibleCommitted = false,
                modelUsed = model,
                tokensUsed = tokens
            )
        }
    }

    private fun extractJsonObject(raw: String): JSONObject {
        val cleaned = raw.replace("```json", "").replace("```", "").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        val slice = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
        return JSONObject(slice)
    }

    private fun extractApiError(body: String, code: Int): String {
        return try {
            val msg = JSONObject(body).optJSONObject("error")?.optString("message", "").orEmpty()
            if (msg.isNotBlank()) msg.take(120) else "HTTP $code"
        } catch (_: Exception) {
            "HTTP $code"
        }
    }
}
