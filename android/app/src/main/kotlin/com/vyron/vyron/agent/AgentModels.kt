package com.vyron.vyron.agent

import org.json.JSONArray
import org.json.JSONObject

enum class ActionType {
    TAP,
    TYPE_TEXT,
    DOUBLE_TAP,
    LONG_PRESS,
    SWIPE,
    OPEN_APP,
    BACK,
    HOME,
    WAIT,
    DONE,
    ASK_USER,
    ERROR;

    companion object {
        fun fromWire(raw: String): ActionType = when (raw.trim().uppercase()) {
            "TAP", "CLICK" -> TAP
            "TYPE", "TYPE_TEXT", "INPUT" -> TYPE_TEXT
            "DOUBLE_TAP", "DTAP" -> DOUBLE_TAP
            "LONG_PRESS", "LONG_TAP" -> LONG_PRESS
            "SWIPE", "SCROLL" -> SWIPE
            "OPEN", "OPEN_APP", "LAUNCH" -> OPEN_APP
            "BACK", "NAVIGATE_BACK" -> BACK
            "HOME", "NAVIGATE_HOME" -> HOME
            "WAIT" -> WAIT
            "DONE", "COMPLETE", "FINISH" -> DONE
            "ASK_USER", "NEED_USER" -> ASK_USER
            else -> ERROR
        }
    }
}

data class PlannerAction(
    val type: ActionType,
    val subgoal: String = "",
    val targetDescription: String = "",
    val normX: Double? = null,      // 0..1000
    val normY: Double? = null,      // 0..1000
    val endNormX: Double? = null,   // للـ SWIPE الدقيق
    val endNormY: Double? = null,
    val direction: String = "up",   // up | down | left | right
    val text: String = "",
    val submit: Boolean = false,
    val appName: String = "",
    val isSensitive: Boolean = false,
    val reasoning: String = "",
    val summaryAr: String = "",
    val proposedSubgoals: List<String> = emptyList(),
    val modelUsed: String = "",
    val tokensUsed: Int = 0
) {
    /** توقيع حتمي للإجراء يُستخدم في كاسر الحلقات وسجل الأفعال غير القابلة للتراجع */
    fun actionSignature(resolvedX: Float? = null, resolvedY: Float? = null): String {
        val bx = when {
            resolvedX != null -> (resolvedX / 64f).toInt()
            normX != null -> (normX / 60.0).toInt()
            else -> -1
        }
        val by = when {
            resolvedY != null -> (resolvedY / 64f).toInt()
            normY != null -> (normY / 60.0).toInt()
            else -> -1
        }
        return when (type) {
            ActionType.TAP, ActionType.DOUBLE_TAP, ActionType.LONG_PRESS ->
                "${type.name}@($bx,$by):${targetDescription.trim().lowercase().take(28)}"
            ActionType.TYPE_TEXT ->
                "TYPE_TEXT@($bx,$by):${text.trim().lowercase().take(36)}:sub=$submit"
            ActionType.SWIPE ->
                "SWIPE:${direction.lowercase()}"
            ActionType.OPEN_APP ->
                "OPEN_APP:${appName.trim().lowercase()}"
            else -> type.name
        }
    }
}

enum class ReflectorStatus {
    SUCCESS,
    PARTIAL,
    NO_EFFECT,
    WRONG_STATE,
    SENSITIVE_GATE;

    companion object {
        fun fromWire(raw: String): ReflectorStatus = when (raw.trim().uppercase()) {
            "SUCCESS" -> SUCCESS
            "PARTIAL" -> PARTIAL
            "NO_EFFECT", "NO_UI_CHANGE" -> NO_EFFECT
            "WRONG_STATE" -> WRONG_STATE
            "SENSITIVE_GATE" -> SENSITIVE_GATE
            else -> PARTIAL
        }
    }
}

data class ReflectorResult(
    val status: ReflectorStatus,
    val factualDelta: String,
    val isIrreversibleCommitted: Boolean,
    val irreversibleActionKey: String = "",
    val completedSubgoal: String = "",
    val goalCompleted: Boolean = false,
    val modelUsed: String = "",
    val tokensUsed: Int = 0
)

enum class SubgoalStatus {
    PENDING,
    IN_PROGRESS,
    COMPLETED,
    BLOCKED
}

data class SubgoalItem(
    val id: Int,
    val title: String,
    val status: SubgoalStatus = SubgoalStatus.PENDING
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("status", status.name)
}

data class TraceEntry(
    val step: Int,
    val subgoal: String,
    val action: String,
    val outcome: String,
    val factualDelta: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("step", step)
        .put("subgoal", subgoal.take(60))
        .put("action", action.take(80))
        .put("outcome", outcome)
        .put("factual_delta", factualDelta.take(120))
}

data class CommittedAction(
    val step: Int,
    val signature: String,
    val key: String,
    val description: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("step", step)
        .put("signature", signature)
        .put("key", key)
        .put("description", description.take(90))
}

data class GroundingPointResult(
    val found: Boolean,
    val normX: Double = -1.0,
    val normY: Double = -1.0,
    val isCropRelative: Boolean = false,
    val selectedEditableIndex: Int = -1,
    val note: String = "",
    val modelUsed: String = "",
    val tokensUsed: Int = 0
)

data class ProviderConfig(
    val geminiApiKey: String,
    val providerMode: String, // "unified" | "dual"
    val groundingBaseUrl: String = "",
    val groundingApiKey: String = "",
    val groundingModel: String = "",
    val maxSteps: Int = 12,
    val riskGateEnabled: Boolean = true,
    val whisperModeEnabled: Boolean = true
)

interface AgentEventListener {
    fun onAgentEvent(type: String, message: String, tokens: Int = 0, model: String = "")
    fun onExecutionStateChanged(executing: Boolean)
    fun onSensitiveGatePaused(label: String, x: Float, y: Float)
    fun onSensitiveGateCleared()
    fun onSpeakBrief(text: String)
}

object WorkingMemoryJsonHelper {
    fun buildJson(
        goal: String,
        subgoals: List<SubgoalItem>,
        recentTrace: List<TraceEntry>,
        committedLedger: List<CommittedAction>,
        activeConstraint: String
    ): String {
        val root = JSONObject()
        root.put("goal", goal)
        root.put("subgoals", JSONArray().apply { subgoals.forEach { put(it.toJson()) } })
        root.put("recent_trace", JSONArray().apply { recentTrace.forEach { put(it.toJson()) } })
        root.put("committed_ledger", JSONArray().apply { committedLedger.forEach { put(it.toJson()) } })
        if (activeConstraint.isNotBlank()) {
            root.put("mandatory_constraint", activeConstraint)
        }
        return root.toString()
    }
}
