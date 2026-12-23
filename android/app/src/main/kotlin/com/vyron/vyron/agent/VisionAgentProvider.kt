package com.vyron.vyron.agent

import android.graphics.Rect
import com.vyron.vyron.accessibility.PrunedNode
import com.vyron.vyron.grounding.DisplayGeometry
import com.vyron.vyron.grounding.EncodedScreenshot

interface VisionAgentProvider {

    val providerName: String

    /**
     * التخطيط وتحديد الإجراء التالي من لقطة شاشة WebP نظيفة + الذاكرة المهيكلة الخفيفة.
     * في الوضع الموحد: التخطيط والنقر في طلب واحد.
     * في الوضع الثنائي: التخطيط بـ Gemini Flash ثم التوطين البصري عبر نموذج Grounding المتخصص.
     */
    suspend fun planNextAction(
        goal: String,
        workingMemoryJson: String,
        cleanScreenshot: EncodedScreenshot,
        foregroundPackage: String,
        geometry: DisplayGeometry,
        prunedHints: List<PrunedNode>,
        mandatoryConstraint: String
    ): PlannerAction

    /**
     * إعادة التوطين بلقطة مقصوصة ومكبّرة 320×320 عند رفض فحص الدور (TYPE_TEXT على عقدة غير isEditable).
     */
    suspend fun regroundEditableTarget(
        goal: String,
        subgoal: String,
        originalAction: PlannerAction,
        zoomedCrop320: EncodedScreenshot?,
        cropRectInScreen: Rect?,
        fullScreenshot: EncodedScreenshot,
        editableCandidates: List<PrunedNode>,
        geometry: DisplayGeometry
    ): GroundingPointResult

    /**
     * وحدة التحقق (Reflector / Verifier):
     * تستقبل الهدف الفرعي، الإجراء المُنفّذ، لقطة قبل مع نقطة حمراء صغيرة بموضع النقر، ولقطة بعد النظيفة،
     * وتعيد JSON صارماً لتحديث WorkingMemoryStore حصراً.
     */
    suspend fun reflectStep(
        goal: String,
        subgoal: String,
        executedActionSummary: String,
        executedActionSignature: String,
        beforeWithRedDot: EncodedScreenshot,
        afterClean: EncodedScreenshot,
        workingMemoryJson: String
    ): ReflectorResult
}
