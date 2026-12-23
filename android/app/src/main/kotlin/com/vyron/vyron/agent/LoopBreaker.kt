package com.vyron.vyron.agent

sealed class LoopCheckVerdict {
    object Allow : LoopCheckVerdict()

    data class InjectConstraint(
        val reason: String,
        val mandatoryConstraint: String
    ) : LoopCheckVerdict()

    data class AbortAndAskUser(
        val reasonAr: String
    ) : LoopCheckVerdict()
}

class LoopBreaker {

    companion object {
        private const val MAX_CONSTRAINT_INJECTIONS = 2
        private const val MAX_CONSECUTIVE_NO_EFFECT = 3
    }

    private val stateActionCounts = LinkedHashMap<String, Int>()
    private val stateHistory = mutableListOf<String>()
    private val actionHistory = mutableListOf<String>()
    private var consecutiveNoEffectCount = 0
    private var constraintInjectionsUsed = 0

    fun reset() {
        stateActionCounts.clear()
        stateHistory.clear()
        actionHistory.clear()
        consecutiveNoEffectCount = 0
        constraintInjectionsUsed = 0
    }

    /** فحص حتمي قبل تنفيذ أي إجراء مقترح من الـ Planner */
    fun evaluateProposedAction(
        currentStateHash: String,
        action: PlannerAction,
        actionSignature: String,
        committedLedger: List<CommittedAction>
    ): LoopCheckVerdict {
        // 1) قاعدة صارمة: منع تكرار أي فعل غير قابل للتراجع موجود في committed_ledger
        val committedHit = findCommittedMatch(action, actionSignature, committedLedger)
        if (committedHit != null) {
            return if (constraintInjectionsUsed < MAX_CONSTRAINT_INJECTIONS) {
                constraintInjectionsUsed++
                LoopCheckVerdict.InjectConstraint(
                    reason = "IRREVERSIBLE_ALREADY_COMMITTED",
                    mandatoryConstraint =
                        "FORBIDDEN REPEAT: Action '${committedHit.description}' (key=${committedHit.key}) " +
                        "is ALREADY in committed_ledger! Do NOT execute it again. Advance to the next unfinished subgoal or emit DONE."
                )
            } else {
                LoopCheckVerdict.AbortAndAskUser(
                    "تم تنفيذ هذا الإجراء غير القابل للتراجع مسبقاً (${committedHit.description}). أوقفت المهمة لحمايتك."
                )
            }
        }

        // 2) كشف تكرار الزوج (state_hash, action_signature) مرتين
        val pairKey = "$currentStateHash|$actionSignature"
        val prevCount = stateActionCounts[pairKey] ?: 0
        if (prevCount >= 1) {
            return if (constraintInjectionsUsed < MAX_CONSTRAINT_INJECTIONS) {
                constraintInjectionsUsed++
                LoopCheckVerdict.InjectConstraint(
                    reason = "REPEATED_STATE_ACTION_PAIR",
                    mandatoryConstraint =
                        "LOOP DETECTED: You already tried '$actionSignature' on this exact screen state. " +
                        "You MUST choose a completely different element, swipe, navigate BACK, or emit ASK_USER if blocked."
                )
            } else {
                LoopCheckVerdict.AbortAndAskUser(
                    "لاحظت تكرار نفس الخطوة على نفس الشاشة بدون تقدم، أوقفت المهمة وأحتاج تدخّلك."
                )
            }
        }

        // 3) كشف التذبذب الحتمي A -> B -> A -> B (سواء في الحالات أو الإجراءات)
        if (isOscillatingABAB(currentStateHash, actionSignature)) {
            return if (constraintInjectionsUsed < MAX_CONSTRAINT_INJECTIONS) {
                constraintInjectionsUsed++
                LoopCheckVerdict.InjectConstraint(
                    reason = "OSCILLATION_ABAB",
                    mandatoryConstraint =
                        "OSCILLATION DETECTED (A -> B -> A -> B): Stop alternating between the same two states/actions! " +
                        "Take a new alternative path or emit ASK_USER."
                )
            } else {
                LoopCheckVerdict.AbortAndAskUser(
                    "تذبذبت الخطوات بين نفس الشاشتين (A ↔ B)، أوقفت المهمة وأحتاج توجيهك."
                )
            }
        }

        return LoopCheckVerdict.Allow
    }

    /** تسجيل الإجراء المُنفّذ ونتيجته لتحديث عدادات الحلقات */
    fun recordExecutedStep(
        beforeStateHash: String,
        actionSignature: String,
        hadEffect: Boolean
    ): LoopCheckVerdict {
        val pairKey = "$beforeStateHash|$actionSignature"
        stateActionCounts[pairKey] = (stateActionCounts[pairKey] ?: 0) + 1
        stateHistory.add(beforeStateHash)
        actionHistory.add(actionSignature)

        if (hadEffect) {
            consecutiveNoEffectCount = 0
            return LoopCheckVerdict.Allow
        }

        consecutiveNoEffectCount++
        if (consecutiveNoEffectCount >= MAX_CONSECUTIVE_NO_EFFECT) {
            return LoopCheckVerdict.AbortAndAskUser(
                "لم تستجب الشاشة لـ $MAX_CONSECUTIVE_NO_EFFECT محاولات متتالية، أوقفت المهمة لتفادي العشوائية."
            )
        }

        return LoopCheckVerdict.InjectConstraint(
            reason = "NO_UI_CHANGE",
            mandatoryConstraint =
                "PREVIOUS ACTION FAILED (NO_UI_CHANGE): '$actionSignature' had zero effect on the UI. " +
                "Do NOT repeat it; verify whether the element is clickable, try another location, scroll, or BACK."
        )
    }

    private fun isOscillatingABAB(nextStateHash: String, nextActionSig: String): Boolean {
        // فحص نمط A -> B -> A مع الخطوة القادمة B في الحالات
        if (stateHistory.size >= 3) {
            val n = stateHistory.size
            val s0 = stateHistory[n - 3]
            val s1 = stateHistory[n - 2]
            val s2 = stateHistory[n - 1]
            if (s0 == s2 && s0 != s1 && nextStateHash == s1) {
                return true
            }
        }
        // فحص نمط A -> B -> A -> B في الإجراءات
        if (actionHistory.size >= 3) {
            val n = actionHistory.size
            val a0 = actionHistory[n - 3]
            val a1 = actionHistory[n - 2]
            val a2 = actionHistory[n - 1]
            if (a0 == a2 && a0 != a1 && nextActionSig == a1) {
                return true
            }
        }
        return false
    }

    private fun findCommittedMatch(
        action: PlannerAction,
        actionSignature: String,
        ledger: List<CommittedAction>
    ): CommittedAction? {
        if (ledger.isEmpty()) return null
        val normSig = actionSignature.lowercase()
        val normText = action.text.trim().lowercase()
        val normDesc = action.targetDescription.trim().lowercase()

        for (item in ledger) {
            val itemSig = item.signature.lowercase()
            val itemKey = item.key.lowercase()
            if (itemSig == normSig) return item
            if (action.type == ActionType.TYPE_TEXT && normText.length >= 2 &&
                (itemKey.contains(normText) || itemSig.contains(normText))
            ) {
                return item
            }
            if (action.isSensitive && normDesc.length >= 2 &&
                (itemKey.contains(normDesc) || item.description.lowercase().contains(normDesc))
            ) {
                return item
            }
        }
        return null
    }
}
