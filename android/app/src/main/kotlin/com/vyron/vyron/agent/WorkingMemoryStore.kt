package com.vyron.vyron.agent

class WorkingMemoryStore(val goal: String) {

    companion object {
        private const val MAX_RECENT_TRACE = 5
    }

    private val subgoals = mutableListOf<SubgoalItem>()
    private val recentTrace = ArrayDeque<TraceEntry>(MAX_RECENT_TRACE + 1)
    private val committedLedger = mutableListOf<CommittedAction>()
    private var activeConstraint: String = ""

    @Synchronized
    fun initializeSubgoalsIfEmpty(proposed: List<String>) {
        if (subgoals.isNotEmpty() || proposed.isEmpty()) return
        proposed.filter { it.isNotBlank() }.take(8).forEachIndexed { idx, title ->
            subgoals.add(
                SubgoalItem(
                    id = idx + 1,
                    title = title.trim().take(72),
                    status = if (idx == 0) SubgoalStatus.IN_PROGRESS else SubgoalStatus.PENDING
                )
            )
        }
    }

    @Synchronized
    fun currentSubgoalTitle(): String {
        val active = subgoals.firstOrNull { it.status == SubgoalStatus.IN_PROGRESS }
            ?: subgoals.firstOrNull { it.status == SubgoalStatus.PENDING }
        return active?.title ?: goal
    }

    @Synchronized
    fun setMandatoryConstraint(constraint: String) {
        activeConstraint = constraint.trim()
    }

    @Synchronized
    fun clearMandatoryConstraint() {
        activeConstraint = ""
    }

    /** تسجيل محلي بـ 0 توكن عند اكتشاف VisualDiffEngine عدم تغيّر الشاشة */
    @Synchronized
    fun recordLocalNoUiChange(
        step: Int,
        subgoal: String,
        actionSignature: String,
        details: String
    ) {
        appendTrace(
            TraceEntry(
                step = step,
                subgoal = subgoal,
                action = actionSignature,
                outcome = "NO_UI_CHANGE",
                factualDelta = details
            )
        )
    }

    /**
     * التحديث الحصري للذاكرة المهيكلة من مخرجات وحدة Reflector:
     * يحدّث حالة الأهداف الفرعية، يضيف للـ recent_trace (آخر 5 فقط)، ويسجل الأفعال غير القابلة للتراجع في committed_ledger.
     */
    @Synchronized
    fun applyReflectorUpdate(
        step: Int,
        subgoal: String,
        actionSignature: String,
        result: ReflectorResult
    ) {
        appendTrace(
            TraceEntry(
                step = step,
                subgoal = subgoal,
                action = actionSignature,
                outcome = result.status.name,
                factualDelta = result.factualDelta
            )
        )

        // تسجيل أي إجراء غير قابل للتراجع تم تنفيذه فعلياً (مثل إرسال رسالة أو حذف عنصر)
        if (result.isIrreversibleCommitted) {
            val key = result.irreversibleActionKey.trim().ifEmpty { actionSignature }
            val alreadyRecorded = committedLedger.any {
                it.signature.equals(actionSignature, ignoreCase = true) ||
                    it.key.equals(key, ignoreCase = true)
            }
            if (!alreadyRecorded) {
                committedLedger.add(
                    CommittedAction(
                        step = step,
                        signature = actionSignature,
                        key = key,
                        description = result.factualDelta.ifBlank { subgoal }
                    )
                )
            }
        }

        // تحديث حالة الأهداف الفرعية بناءً على حكم الـ Reflector فقط
        if (result.status == ReflectorStatus.SUCCESS && subgoals.isNotEmpty()) {
            val completedTitle = result.completedSubgoal.trim()
            val matchIdx = if (completedTitle.isNotEmpty()) {
                subgoals.indexOfFirst {
                    it.status != SubgoalStatus.COMPLETED &&
                        (it.title.equals(completedTitle, ignoreCase = true) ||
                            it.title.contains(completedTitle, ignoreCase = true) ||
                            completedTitle.contains(it.title, ignoreCase = true))
                }
            } else {
                subgoals.indexOfFirst { it.status == SubgoalStatus.IN_PROGRESS }
            }

            if (matchIdx >= 0) {
                subgoals[matchIdx] = subgoals[matchIdx].copy(status = SubgoalStatus.COMPLETED)
                val nextPending = subgoals.indexOfFirst { it.status == SubgoalStatus.PENDING }
                if (nextPending >= 0) {
                    subgoals[nextPending] = subgoals[nextPending].copy(status = SubgoalStatus.IN_PROGRESS)
                }
            }
        }

        if (result.goalCompleted) {
            for (i in subgoals.indices) {
                if (subgoals[i].status != SubgoalStatus.COMPLETED) {
                    subgoals[i] = subgoals[i].copy(status = SubgoalStatus.COMPLETED)
                }
            }
        }
    }

    @Synchronized
    fun getCommittedLedgerSnapshot(): List<CommittedAction> = committedLedger.toList()

    @Synchronized
    fun toCompactJson(): String {
        return WorkingMemoryJsonHelper.buildJson(
            goal = goal,
            subgoals = subgoals.toList(),
            recentTrace = recentTrace.toList(),
            committedLedger = committedLedger.toList(),
            activeConstraint = activeConstraint
        )
    }

    private fun appendTrace(entry: TraceEntry) {
        if (recentTrace.size >= MAX_RECENT_TRACE) {
            recentTrace.removeFirst()
        }
        recentTrace.addLast(entry)
    }
}
