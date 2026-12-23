package com.vyron.vyron.agent

import com.vyron.vyron.accessibility.CapturedFrame
import com.vyron.vyron.accessibility.PrunedNode
import com.vyron.vyron.accessibility.PrunedScreenTree
import com.vyron.vyron.accessibility.VyronAccessibilityService
import com.vyron.vyron.accessibility.VyronCursorOverlay
import com.vyron.vyron.grounding.CoordinateMapper
import com.vyron.vyron.grounding.DisplayGeometry
import com.vyron.vyron.grounding.GroundingIntent
import com.vyron.vyron.grounding.RoleSanityChecker
import com.vyron.vyron.grounding.SanityCheckResult
import com.vyron.vyron.grounding.VisualDiffEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

class AgentOrchestrator(
    private val service: VyronAccessibilityService,
    private val providerFactory: (ProviderConfig) -> VisionAgentProvider,
    private val configProvider: () -> ProviderConfig,
    private val listener: AgentEventListener
) {
    private data class PendingSensitiveAction(
        val goal: String,
        val stepIndex: Int,
        val action: PlannerAction,
        val resolvedX: Float,
        val resolvedY: Float,
        val label: String,
        val beforeStateHash: String,
        val actionSignature: String,
        val memory: WorkingMemoryStore,
        val loopBreaker: LoopBreaker,
        val provider: VisionAgentProvider
    )

    companion object {
        private const val DEBOUNCE_QUIET_MS = 600L
        private const val DEBOUNCE_MAX_MS = 1000L
        private const val OPEN_APP_SETTLE_MS = 1400L
    }

    private val sensitiveKeywords = listOf(
        "ارسال", "إرسال", "حذف", "مسح", "ازاله", "إزالة",
        "دفع", "شراء", "اتصال", "مكالمه", "نشر", "تحويل",
        "send", "delete", "remove", "pay", "buy", "purchase", "call", "post"
    )

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var pendingSensitive: PendingSensitiveAction? = null

    fun isRunning(): Boolean = activeJob?.isActive == true

    fun hasPendingSensitiveGate(): Boolean = pendingSensitive != null

    fun startGoal(rawGoal: String) {
        val goal = rawGoal.trim()
        if (goal.isEmpty()) return

        val norm = normalizeArabic(goal)
        if (norm == "توقف" || norm == "وقف" || norm == "الغاء المهمه") {
            cancel("تم إيقاف المهمة فوراً")
            return
        }

        // معالجة تأكيد أو إلغاء بوابة الأمان إذا كانت نشطة
        if (pendingSensitive != null) {
            when (norm) {
                "تاكيد", "نعم", "تم", "موافق", "نفذ" -> {
                    confirmSensitiveAction()
                    return
                }
                "الغاء", "لا" -> {
                    cancelSensitiveAction()
                    return
                }
            }
        }

        cancelSilently()
        val config = configProvider()
        if (config.geminiApiKey.isBlank()) {
            listener.onAgentEvent("error", "أضف مفتاح الذكاء في الإعدادات أولاً")
            return
        }

        val provider = providerFactory(config)
        val memory = WorkingMemoryStore(goal)
        val loopBreaker = LoopBreaker()

        listener.onExecutionStateChanged(true)
        listener.onAgentEvent("ai_start", "بدء المهمة (${provider.providerName}): «$goal»")

        activeJob = service.serviceScope.launch {
            try {
                runLoop(
                    config = config,
                    provider = provider,
                    memory = memory,
                    loopBreaker = loopBreaker,
                    startStep = 1
                )
            } catch (_: CancellationException) {
                // إلغاء نظيف من المستخدم أو النظام
            } catch (e: Exception) {
                listener.onAgentEvent("error", "خطأ غير متوقع: ${e.message ?: "تعذر التنفيذ"}")
            } finally {
                if (pendingSensitive == null) {
                    VyronCursorOverlay.scheduleHide(500L)
                    listener.onExecutionStateChanged(false)
                }
            }
        }
    }

    fun confirmSensitiveAction() {
        val pending = pendingSensitive ?: return
        pendingSensitive = null
        listener.onSensitiveGateCleared()

        val config = configProvider()
        listener.onExecutionStateChanged(true)

        activeJob = service.serviceScope.launch {
            var beforeFrame: CapturedFrame? = null
            var afterFrame: CapturedFrame? = null
            try {
                beforeFrame = service.captureCleanScreenshot()
                val beforeTree = service.pruneCurrentScreen(beforeFrame?.geometry ?: service.measureDisplay())

                val execOk = executeResolvedAction(
                    action = pending.action,
                    resolvedX = pending.resolvedX,
                    resolvedY = pending.resolvedY,
                    geometry = beforeFrame?.geometry ?: service.measureDisplay()
                )
                waitForUiDebounce(DEBOUNCE_QUIET_MS, DEBOUNCE_MAX_MS)

                afterFrame = service.captureCleanScreenshot()
                val afterTree = service.pruneCurrentScreen(afterFrame?.geometry ?: service.measureDisplay())

                val diff = VisualDiffEngine.compareStates(
                    beforeBitmap = beforeFrame?.bitmap,
                    afterBitmap = afterFrame?.bitmap,
                    beforeTree = beforeTree,
                    afterTree = afterTree,
                    tapScreenX = pending.resolvedX,
                    tapScreenY = pending.resolvedY,
                    beforeGeometry = beforeFrame?.geometry ?: service.measureDisplay(),
                    afterGeometry = afterFrame?.geometry ?: service.measureDisplay()
                )

                val reflectorRes = if (beforeFrame != null && afterFrame != null && diff.hasChanged) {
                    val beforeDot = VisualDiffEngine.encodeBeforeWithRedDot(
                        source = beforeFrame.bitmap,
                        tapScreenX = pending.resolvedX,
                        tapScreenY = pending.resolvedY,
                        geometry = beforeFrame.geometry
                    )
                    pending.provider.reflectStep(
                        goal = pending.goal,
                        subgoal = pending.action.subgoal.ifBlank { pending.memory.currentSubgoalTitle() },
                        executedActionSummary = "Confirmed sensitive action: ${pending.label}",
                        executedActionSignature = pending.actionSignature,
                        beforeWithRedDot = beforeDot,
                        afterClean = afterFrame.encodedWebP,
                        workingMemoryJson = pending.memory.toCompactJson()
                    )
                } else {
                    ReflectorResult(
                        status = if (execOk) ReflectorStatus.SUCCESS else ReflectorStatus.NO_EFFECT,
                        factualDelta = if (execOk) "تم تنفيذ الإجراء المؤكد: ${pending.label}" else "لم تتغير الشاشة",
                        isIrreversibleCommitted = execOk,
                        irreversibleActionKey = pending.actionSignature
                    )
                }

                pending.memory.applyReflectorUpdate(
                    step = pending.stepIndex,
                    subgoal = pending.action.subgoal.ifBlank { pending.memory.currentSubgoalTitle() },
                    actionSignature = pending.actionSignature,
                    result = reflectorRes
                )
                pending.loopBreaker.recordExecutedStep(
                    beforeStateHash = pending.beforeStateHash,
                    actionSignature = pending.actionSignature,
                    hadEffect = diff.hasChanged
                )

                beforeFrame?.recycle()
                afterFrame?.recycle()
                beforeFrame = null
                afterFrame = null

                if (reflectorRes.goalCompleted) {
                    listener.onAgentEvent("action", "اكتملت المهمة: ${reflectorRes.factualDelta}")
                    listener.onSpeakBrief("تم")
                } else {
                    runLoop(
                        config = config,
                        provider = pending.provider,
                        memory = pending.memory,
                        loopBreaker = pending.loopBreaker,
                        startStep = pending.stepIndex + 1
                    )
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                listener.onAgentEvent("error", "تعذر إكمال الإجراء المؤكد: ${e.message ?: ""}")
            } finally {
                beforeFrame?.recycle()
                afterFrame?.recycle()
                if (pendingSensitive == null) {
                    VyronCursorOverlay.scheduleHide(500L)
                    listener.onExecutionStateChanged(false)
                }
            }
        }
    }

    fun cancelSensitiveAction() {
        if (pendingSensitive == null) return
        pendingSensitive = null
        listener.onSensitiveGateCleared()
        VyronCursorOverlay.scheduleHide(200L)
        listener.onExecutionStateChanged(false)
        listener.onAgentEvent("action", "تم إلغاء الإجراء الحساس")
        listener.onSpeakBrief("تم الإلغاء")
    }

    fun cancel(reason: String = "تم إيقاف المهمة فوراً") {
        pendingSensitive = null
        listener.onSensitiveGateCleared()
        activeJob?.cancel()
        activeJob = null
        VyronCursorOverlay.scheduleHide(180L)
        listener.onExecutionStateChanged(false)
        listener.onAgentEvent("action", reason)
        listener.onSpeakBrief("توقّفت")
    }

    private fun cancelSilently() {
        pendingSensitive = null
        listener.onSensitiveGateCleared()
        activeJob?.cancel()
        activeJob = null
    }

    private suspend fun runLoop(
        config: ProviderConfig,
        provider: VisionAgentProvider,
        memory: WorkingMemoryStore,
        loopBreaker: LoopBreaker,
        startStep: Int
    ) {
        var mandatoryConstraint = ""
        var step = startStep

        while (step <= config.maxSteps && service.serviceScope.isActive) {
            var beforeFrame: CapturedFrame? = null
            var afterFrame: CapturedFrame? = null

            try {
                // 1) التقاط لقطة شاشة WebP نظيفة + تقليم Z-Order Occlusion Pruning
                beforeFrame = service.captureCleanScreenshot()
                if (beforeFrame == null) {
                    listener.onAgentEvent("error", "تعذّر التقاط الشاشة — تأكد من إعادة تفعيل إمكانية الوصول")
                    return
                }
                val beforeTree = service.pruneCurrentScreen(beforeFrame.geometry)
                val beforeStateHash = VisualDiffEngine.computeCompositeStateHash(beforeTree, beforeFrame.bitmap)

                memory.setMandatoryConstraint(mandatoryConstraint)

                // 2) استدعاء الـ Planner باللقطة النظيفة والذاكرة المهيكلة
                val action = provider.planNextAction(
                    goal = memory.goal,
                    workingMemoryJson = memory.toCompactJson(),
                    cleanScreenshot = beforeFrame.encodedWebP,
                    foregroundPackage = beforeTree.foregroundPackage,
                    geometry = beforeFrame.geometry,
                    prunedHints = beforeTree.nodes,
                    mandatoryConstraint = mandatoryConstraint
                )

                if (action.tokensUsed > 0 || action.summaryAr.isNotBlank()) {
                    listener.onAgentEvent(
                        type = "ai_step",
                        message = action.summaryAr.ifBlank { action.type.name },
                        tokens = action.tokensUsed,
                        model = action.modelUsed
                    )
                }

                if (action.proposedSubgoals.isNotEmpty()) {
                    memory.initializeSubgoalsIfEmpty(action.proposedSubgoals)
                }

                // 3) حالات الإنهاء أو الخطأ أو طلب المستخدم
                when (action.type) {
                    ActionType.DONE -> {
                        listener.onSpeakBrief(action.summaryAr.ifBlank { "تم" })
                        return
                    }
                    ActionType.ASK_USER -> {
                        listener.onAgentEvent("action", action.summaryAr.ifBlank { "أحتاج تدخّلك لإكمال هذه الخطوة" })
                        listener.onSpeakBrief("أحتاج تدخلك")
                        return
                    }
                    ActionType.ERROR -> {
                        listener.onAgentEvent("error", action.summaryAr.ifBlank { "تعذّر التخطيط للخطوة التالية" })
                        return
                    }
                    ActionType.WAIT -> {
                        delay(850L)
                        step++
                        continue
                    }
                    else -> Unit
                }

                // 4) تحويل الإحداثيات وفحص الدور (Post-Grounding Role Sanity Check + لقطة 320x320)
                val resolution = resolveAndSanityCheck(
                    action = action,
                    beforeTree = beforeTree,
                    beforeFrame = beforeFrame,
                    provider = provider,
                    memory = memory
                )

                if (resolution.rejectedConstraint != null) {
                    mandatoryConstraint = resolution.rejectedConstraint
                    memory.recordLocalNoUiChange(
                        step = step,
                        subgoal = action.subgoal.ifBlank { memory.currentSubgoalTitle() },
                        actionSignature = action.actionSignature(),
                        details = resolution.rejectedConstraint
                    )
                    step++
                    continue
                }

                val resolvedX = resolution.x
                val resolvedY = resolution.y
                val matchedNode = resolution.matchedNode
                val actionSig = action.actionSignature(resolvedX, resolvedY)

                // 5) كاسر الحلقات الحتمي قبل التنفيذ (committed_ledger + تكرار الزوج + تذبذب A->B->A->B)
                when (val verdict = loopBreaker.evaluateProposedAction(
                    currentStateHash = beforeStateHash,
                    action = action,
                    actionSignature = actionSig,
                    committedLedger = memory.getCommittedLedgerSnapshot()
                )) {
                    is LoopCheckVerdict.Allow -> {
                        mandatoryConstraint = ""
                        memory.clearMandatoryConstraint()
                    }
                    is LoopCheckVerdict.InjectConstraint -> {
                        mandatoryConstraint = verdict.mandatoryConstraint
                        listener.onAgentEvent("status", "تصحيح المسار تلقائياً (${verdict.reason})")
                        step++
                        continue
                    }
                    is LoopCheckVerdict.AbortAndAskUser -> {
                        listener.onAgentEvent("action", verdict.reasonAr)
                        listener.onSpeakBrief("أحتاج تدخلك")
                        return
                    }
                }

                // 6) فحص بوابة الأمان قبل النقر على إجراء غير قابل للتراجع
                if (config.riskGateEnabled &&
                    resolvedX != null && resolvedY != null &&
                    (action.isSensitive || isNodeSensitive(matchedNode))
                ) {
                    val label = matchedNode?.displayLabel?.ifBlank { action.targetDescription }
                        ?: action.summaryAr.ifBlank { "إجراء حساس" }

                    pendingSensitive = PendingSensitiveAction(
                        goal = memory.goal,
                        stepIndex = step,
                        action = action,
                        resolvedX = resolvedX,
                        resolvedY = resolvedY,
                        label = label,
                        beforeStateHash = beforeStateHash,
                        actionSignature = actionSig,
                        memory = memory,
                        loopBreaker = loopBreaker,
                        provider = provider
                    )
                    VyronCursorOverlay.glideToPoint(service, resolvedX, resolvedY, isRiskWarning = true)
                    listener.onSensitiveGatePaused(label, resolvedX, resolvedY)
                    listener.onExecutionStateChanged(false)
                    listener.onAgentEvent("action", "درع الأمان: هل تؤكد «$label»؟ قل (تأكيد) أو (إلغاء)")
                    listener.onSpeakBrief("تأكيد $label؟")
                    return
                }

                // 7) تنفيذ الإجراء مع إخفاء الـ Overlays قبل 50ms
                executeResolvedAction(
                    action = action,
                    resolvedX = resolvedX,
                    resolvedY = resolvedY,
                    geometry = beforeFrame.geometry
                )

                // 8) Debounce على TYPE_WINDOW_CONTENT_CHANGED لمدة 600–1000ms
                if (action.type == ActionType.OPEN_APP) {
                    waitForUiDebounce(DEBOUNCE_QUIET_MS, OPEN_APP_SETTLE_MS)
                } else {
                    waitForUiDebounce(DEBOUNCE_QUIET_MS, DEBOUNCE_MAX_MS)
                }

                // 9) التقاط الشاشة بعد التنفيذ + فحص التغيير المحلي بـ 0 توكن (Zero-Token Local State Diff)
                afterFrame = service.captureCleanScreenshot()
                val afterGeometry = afterFrame?.geometry ?: service.measureDisplay()
                val afterTree = service.pruneCurrentScreen(afterGeometry)

                val diff = VisualDiffEngine.compareStates(
                    beforeBitmap = beforeFrame.bitmap,
                    afterBitmap = afterFrame?.bitmap,
                    beforeTree = beforeTree,
                    afterTree = afterTree,
                    tapScreenX = resolvedX,
                    tapScreenY = resolvedY,
                    beforeGeometry = beforeFrame.geometry,
                    afterGeometry = afterGeometry
                )

                val activeSubgoal = action.subgoal.ifBlank { memory.currentSubgoalTitle() }

                if (!diff.hasChanged) {
                    // تسجيل NO_UI_CHANGE محلياً فوراً بدون استهلاك أي توكن في Reflector
                    memory.recordLocalNoUiChange(
                        step = step,
                        subgoal = activeSubgoal,
                        actionSignature = actionSig,
                        details = diff.summary
                    )
                    listener.onAgentEvent("status", "لم تتغير الشاشة (${diff.summary})")

                    when (val postVerdict = loopBreaker.recordExecutedStep(beforeStateHash, actionSig, hadEffect = false)) {
                        is LoopCheckVerdict.InjectConstraint -> mandatoryConstraint = postVerdict.mandatoryConstraint
                        is LoopCheckVerdict.AbortAndAskUser -> {
                            listener.onAgentEvent("action", postVerdict.reasonAr)
                            listener.onSpeakBrief("توقّفت")
                            return
                        }
                        LoopCheckVerdict.Allow -> Unit
                    }
                    step++
                    continue
                }

                // 10) استدعاء Reflector / Verifier بلقطة قبل (مع نقطة حمراء صغيرة) + لقطة بعد النظيفة
                val reflectResult = if (afterFrame != null) {
                    val beforeWithDot = VisualDiffEngine.encodeBeforeWithRedDot(
                        source = beforeFrame.bitmap,
                        tapScreenX = resolvedX,
                        tapScreenY = resolvedY,
                        geometry = beforeFrame.geometry
                    )
                    provider.reflectStep(
                        goal = memory.goal,
                        subgoal = activeSubgoal,
                        executedActionSummary = "${action.type.name}: ${action.summaryAr.ifBlank { action.targetDescription }}",
                        executedActionSignature = actionSig,
                        beforeWithRedDot = beforeWithDot,
                        afterClean = afterFrame.encodedWebP,
                        workingMemoryJson = memory.toCompactJson()
                    )
                } else {
                    ReflectorResult(
                        status = ReflectorStatus.PARTIAL,
                        factualDelta = diff.summary,
                        isIrreversibleCommitted = false
                    )
                }

                if (reflectResult.tokensUsed > 0) {
                    listener.onAgentEvent(
                        type = "reflect",
                        message = "تحقق: ${reflectResult.factualDelta}",
                        tokens = reflectResult.tokensUsed,
                        model = reflectResult.modelUsed
                    )
                }

                // 11) تحديث WorkingMemory حصراً من Reflector + تحديث كاسر الحلقات
                memory.applyReflectorUpdate(
                    step = step,
                    subgoal = activeSubgoal,
                    actionSignature = actionSig,
                    result = reflectResult
                )

                val stepHadGoodEffect = reflectResult.status == ReflectorStatus.SUCCESS ||
                    reflectResult.status == ReflectorStatus.PARTIAL
                when (val postVerdict = loopBreaker.recordExecutedStep(beforeStateHash, actionSig, hadEffect = stepHadGoodEffect)) {
                    is LoopCheckVerdict.InjectConstraint -> mandatoryConstraint = postVerdict.mandatoryConstraint
                    is LoopCheckVerdict.AbortAndAskUser -> {
                        listener.onAgentEvent("action", postVerdict.reasonAr)
                        listener.onSpeakBrief("توقّفت")
                        return
                    }
                    LoopCheckVerdict.Allow -> {
                        if (reflectResult.status == ReflectorStatus.WRONG_STATE) {
                            mandatoryConstraint =
                                "WRONG_STATE detected by Reflector: ${reflectResult.factualDelta}. Recover via BACK or alternate path."
                        } else {
                            mandatoryConstraint = ""
                        }
                    }
                }

                if (reflectResult.status == ReflectorStatus.SENSITIVE_GATE) {
                    listener.onAgentEvent("action", "بوابة أمان: ${reflectResult.factualDelta} — أحتاج تأكيدك للمتابعة")
                    listener.onSpeakBrief("أحتاج تأكيدك")
                    return
                }

                if (reflectResult.goalCompleted) {
                    listener.onAgentEvent("action", "تم إنجاز المهمة: ${reflectResult.factualDelta}")
                    listener.onSpeakBrief("تم")
                    return
                }

                step++
            } finally {
                // تدوير صارم لجميع الـ Bitmaps بعد كل خطوة لمنع تسرب الذاكرة
                beforeFrame?.recycle()
                afterFrame?.recycle()
            }
        }

        if (step > config.maxSteps) {
            listener.onAgentEvent("action", "وصلت للحد الأقصى للخطوات (${config.maxSteps})")
            listener.onSpeakBrief("انتهى الحد")
        }
    }

    private data class PointResolution(
        val x: Float? = null,
        val y: Float? = null,
        val matchedNode: PrunedNode? = null,
        val rejectedConstraint: String? = null
    )

    private suspend fun resolveAndSanityCheck(
        action: PlannerAction,
        beforeTree: PrunedScreenTree,
        beforeFrame: CapturedFrame,
        provider: VisionAgentProvider,
        memory: WorkingMemoryStore
    ): PointResolution {
        val intent = when (action.type) {
            ActionType.TAP -> GroundingIntent.TAP
            ActionType.TYPE_TEXT -> GroundingIntent.TYPE_TEXT
            ActionType.DOUBLE_TAP -> GroundingIntent.DOUBLE_TAP
            ActionType.LONG_PRESS -> GroundingIntent.LONG_PRESS
            ActionType.SWIPE -> GroundingIntent.SWIPE
            else -> return PointResolution()
        }

        if (intent == GroundingIntent.SWIPE) {
            return PointResolution()
        }

        val nx = action.normX
        val ny = action.normY
        if (nx == null || ny == null) {
            // إذا طلب الكتابة ولم يحدد إحداثيات وهناك حقل isEditable مركّز أو وحيد
            if (intent == GroundingIntent.TYPE_TEXT) {
                val focused = beforeTree.editableNodes.firstOrNull { it.isFocused }
                    ?: beforeTree.editableNodes.singleOrNull()
                if (focused != null) {
                    return PointResolution(
                        x = focused.visibleBounds.exactCenterX(),
                        y = focused.visibleBounds.exactCenterY(),
                        matchedNode = focused
                    )
                }
            }
            return PointResolution(
                rejectedConstraint = "MISSING_COORDINATES: Provide valid (x, y) coordinates in 0..1000 range."
            )
        }

        val (rawX, rawY) = CoordinateMapper.normalizedToScreen(nx, ny, beforeFrame.geometry)
        val firstCheck = RoleSanityChecker.validate(
            x = rawX,
            y = rawY,
            intent = intent,
            tree = beforeTree,
            fullScreenshot = beforeFrame.bitmap,
            geometry = beforeFrame.geometry
        )

        when (firstCheck) {
            is SanityCheckResult.Approved -> {
                return PointResolution(firstCheck.targetX, firstCheck.targetY, firstCheck.matchedNode)
            }
            is SanityCheckResult.Rejected -> {
                if (intent != GroundingIntent.TYPE_TEXT) {
                    return PointResolution(
                        rejectedConstraint =
                            "SANITY_REJECTED (${firstCheck.reason}): Coordinates ($nx,$ny) hit invalid/system area. Pick a valid target inside app bounds."
                    )
                }

                // إعادة الاستعلام بلقطة مقصوصة ومكبّرة 320×320 أو توجيه لعناصر isEditable
                listener.onAgentEvent("status", "تصحيح موضع حقل الكتابة بلقطة مكبّرة 320×320...")
                val reground = provider.regroundEditableTarget(
                    goal = memory.goal,
                    subgoal = action.subgoal.ifBlank { memory.currentSubgoalTitle() },
                    originalAction = action,
                    zoomedCrop320 = firstCheck.zoomedCropWebP,
                    cropRectInScreen = firstCheck.cropRectInScreen,
                    fullScreenshot = beforeFrame.encodedWebP,
                    editableCandidates = firstCheck.suggestedEditableNodes,
                    geometry = beforeFrame.geometry
                )

                if (reground.tokensUsed > 0) {
                    listener.onAgentEvent("grounding", "إعادة توطين حقل الكتابة", reground.tokensUsed, reground.modelUsed)
                }

                if (reground.found) {
                    if (reground.selectedEditableIndex > 0) {
                        val picked = firstCheck.suggestedEditableNodes
                            .firstOrNull { it.index == reground.selectedEditableIndex }
                        if (picked != null) {
                            return PointResolution(
                                x = picked.visibleBounds.exactCenterX(),
                                y = picked.visibleBounds.exactCenterY(),
                                matchedNode = picked
                            )
                        }
                    }

                    val (rx, ry) = if (reground.isCropRelative && firstCheck.cropRectInScreen != null) {
                        CoordinateMapper.cropNormalizedToScreen(
                            cropNormX = reground.normX,
                            cropNormY = reground.normY,
                            cropRectInScreen = firstCheck.cropRectInScreen,
                            geometry = beforeFrame.geometry
                        )
                    } else {
                        CoordinateMapper.normalizedToScreen(reground.normX, reground.normY, beforeFrame.geometry)
                    }

                    val secondCheck = RoleSanityChecker.validate(
                        x = rx,
                        y = ry,
                        intent = GroundingIntent.TYPE_TEXT,
                        tree = beforeTree,
                        fullScreenshot = null,
                        geometry = beforeFrame.geometry
                    )
                    if (secondCheck is SanityCheckResult.Approved) {
                        return PointResolution(secondCheck.targetX, secondCheck.targetY, secondCheck.matchedNode)
                    }
                }

                val editHints = firstCheck.suggestedEditableNodes
                    .take(4)
                    .joinToString("; ") { it.compactDescriptor() }
                return PointResolution(
                    rejectedConstraint =
                        "TYPE_TEXT_REJECTED: No editable input at ($nx,$ny). " +
                        if (editHints.isNotEmpty()) "Visible editable inputs are: [$editHints]. Tap or type into one of them."
                        else "No editable input is currently open on screen—first TAP the search/reply icon to open an input field."
                )
            }
        }
    }

    private suspend fun executeResolvedAction(
        action: PlannerAction,
        resolvedX: Float?,
        resolvedY: Float?,
        geometry: DisplayGeometry
    ): Boolean {
        val exec = service.actionExecutor
        return when (action.type) {
            ActionType.TAP -> {
                if (resolvedX != null && resolvedY != null) exec.tap(resolvedX, resolvedY) else false
            }
            ActionType.DOUBLE_TAP -> {
                if (resolvedX != null && resolvedY != null) exec.doubleTap(resolvedX, resolvedY) else false
            }
            ActionType.LONG_PRESS -> {
                if (resolvedX != null && resolvedY != null) exec.longPress(resolvedX, resolvedY) else false
            }
            ActionType.TYPE_TEXT -> {
                if (resolvedX != null && resolvedY != null) {
                    val res = exec.typeText(resolvedX, resolvedY, action.text, action.submit)
                    res.success
                } else {
                    false
                }
            }
            ActionType.SWIPE -> {
                val (sx, sy, ex, ey) = if (
                    action.normX != null && action.normY != null &&
                    action.endNormX != null && action.endNormY != null
                ) {
                    val s = CoordinateMapper.normalizedToScreen(action.normX, action.normY, geometry)
                    val e = CoordinateMapper.normalizedToScreen(action.endNormX, action.endNormY, geometry)
                    floatArrayOf(s.first, s.second, e.first, e.second)
                } else {
                    val w = geometry.screenWidth.toFloat()
                    val h = geometry.screenHeight.toFloat()
                    when (action.direction.lowercase(Locale.ROOT)) {
                        "down" -> floatArrayOf(w * 0.5f, h * 0.28f, w * 0.5f, h * 0.76f)
                        "right" -> floatArrayOf(w * 0.18f, h * 0.5f, w * 0.82f, h * 0.5f)
                        "left" -> floatArrayOf(w * 0.82f, h * 0.5f, w * 0.18f, h * 0.5f)
                        else -> floatArrayOf(w * 0.5f, h * 0.74f, w * 0.5f, h * 0.24f)
                    }
                }
                exec.swipe(sx, sy, ex, ey)
            }
            ActionType.OPEN_APP -> exec.launchInstalledApp(action.appName.ifBlank { action.text })
            ActionType.BACK -> exec.performBack()
            ActionType.HOME -> exec.performHome()
            else -> false
        }
    }

    /** Debounce حقيقي على TYPE_WINDOW_CONTENT_CHANGED لمدة 600–1000ms */
    private suspend fun waitForUiDebounce(quietWindowMs: Long, maxWaitMs: Long) {
        val startMs = System.currentTimeMillis()
        var lastChangeMs = startMs
        withTimeoutOrNull(maxWaitMs) {
            val collector = launch {
                service.uiContentEvents.collect { ts ->
                    lastChangeMs = ts
                }
            }
            try {
                while (true) {
                    val now = System.currentTimeMillis()
                    if (now - lastChangeMs >= quietWindowMs) break
                    if (now - startMs >= maxWaitMs) break
                    delay(60L)
                }
            } finally {
                collector.cancel()
            }
        }
    }

    private fun isNodeSensitive(node: PrunedNode?): Boolean {
        if (node == null) return false
        val hay = normalizeArabic("${node.text} ${node.contentDescription} ${node.resourceId}")
        if (hay.isEmpty()) return false
        return sensitiveKeywords.any { hay.contains(normalizeArabic(it)) }
    }

    private fun normalizeArabic(input: String): String {
        return input
            .lowercase(Locale.ROOT)
            .replace("أ", "ا")
            .replace("إ", "ا")
            .replace("آ", "ا")
            .replace("ة", "ه")
            .replace("ى", "ي")
            .replace("ڤ", "ف")
            .replace(Regex("[\\u064B-\\u065F]"), "")
            .trim()
    }
}
