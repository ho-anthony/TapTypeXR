package com.xrkeyboard.xr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.scene
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.GestureUiState
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.PredictionState
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.min

/**
 * Pure 3D math helper for positioning, spreading, smoothing, and billboarding fingertip-anchored
 * letter badges and the thumb-completion pill in SceneCore `ActivitySpace`.
 *
 * Kept free of Android `View` / SceneCore runtime calls so exact 3D math can be unit-tested on JVM.
 */
object FingerBadgePoseMath {

    const val FINGER_VERTICAL_OFFSET_M = 0.032f
    const val THUMB_PILL_VERTICAL_OFFSET_M = 0.028f
    const val DEFAULT_SMOOTHING_ALPHA = 0.48f
    const val MIN_ADJACENT_SEPARATION_M = 0.034f
    const val MAX_LATERAL_SPREAD_M = 0.014f
    const val TELEPORT_RESET_DISTANCE_M = 0.25f

    val THUMB_PILL_DIMENSIONS_M = FloatSize2d(0.115f, 0.038f)
    val THUMB_PILL_PIXEL_SIZE = IntSize2d(460, 152)

    private val LEFT_HAND_ORDER = listOf(
        FingerSlot(HandSide.LEFT, Finger.PINKY),
        FingerSlot(HandSide.LEFT, Finger.RING),
        FingerSlot(HandSide.LEFT, Finger.MIDDLE),
        FingerSlot(HandSide.LEFT, Finger.INDEX),
    )

    private val RIGHT_HAND_ORDER = listOf(
        FingerSlot(HandSide.RIGHT, Finger.INDEX),
        FingerSlot(HandSide.RIGHT, Finger.MIDDLE),
        FingerSlot(HandSide.RIGHT, Finger.RING),
        FingerSlot(HandSide.RIGHT, Finger.PINKY),
    )

    val ALL_FINGER_SLOTS: List<FingerSlot> = LEFT_HAND_ORDER + RIGHT_HAND_ORDER

    /**
     * Progressive center-out badge physical dimensions in meters matching Stitch spatial glassmorphism.
     */
    fun badgeDimensionsMeters(finger: Finger): FloatSize2d = when (finger) {
        Finger.INDEX -> FloatSize2d(0.038f, 0.050f)
        Finger.MIDDLE -> FloatSize2d(0.033f, 0.044f)
        Finger.RING -> FloatSize2d(0.030f, 0.040f)
        Finger.PINKY -> FloatSize2d(0.027f, 0.036f)
    }

    /**
     * Supersampled pixel backing-surface dimensions preserving each badge's exact aspect ratio so
     * Canvas letters, cues (`⌄ SPC`/`⌄ DEL`), and glow stay razor-sharp at arm's length (~0.4m)
     * before scaling down to [badgeDimensionsMeters].
     */
    fun badgePixelSize(finger: Finger): IntSize2d = when (finger) {
        Finger.INDEX -> IntSize2d(240, 316)
        Finger.MIDDLE -> IntSize2d(208, 278)
        Finger.RING -> IntSize2d(190, 254)
        Finger.PINKY -> IntSize2d(172, 228)
    }

    /**
     * Computes the uniform scale factor needed to shrink a supersampled `IntSize2d` [PanelEntity]
     * from its SceneCore natural width [naturalWidthMeters] to exact physical [targetWidthMeters].
     */
    fun computePanelScale(targetWidthMeters: Float, naturalWidthMeters: Float): Float {
        if (targetWidthMeters <= 0f || naturalWidthMeters <= 0f) return 1f
        return targetWidthMeters / naturalWidthMeters
    }

    /**
     * Computes the unspread floating position directly above a single tracked fingertip in `ActivitySpace`.
     */
    fun computeSingleBadgePosition(
        tipInActivity: Pose,
        verticalOffsetM: Float = FINGER_VERTICAL_OFFSET_M,
    ): Vector3 = tipInActivity.translation + Vector3.Up * verticalOffsetM

    /**
     * Computes target 3D badge positions for all currently tracked fingertips, offsetting each
     * above its fingertip by [verticalOffsetM] and applying subtle capped lateral separation when
     * adjacent fingers on the same hand are closer than [minSeparationM].
     */
    fun computeBadgeTargetPositions(
        fingerTipsInActivity: Map<FingerSlot, Pose>,
        verticalOffsetM: Float = FINGER_VERTICAL_OFFSET_M,
        minSeparationM: Float = MIN_ADJACENT_SEPARATION_M,
    ): Map<FingerSlot, Vector3> {
        if (fingerTipsInActivity.isEmpty()) return emptyMap()

        val basePositions = HashMap<FingerSlot, Vector3>(fingerTipsInActivity.size)
        val positions = HashMap<FingerSlot, Vector3>(fingerTipsInActivity.size)
        for ((slot, pose) in fingerTipsInActivity) {
            val base = computeSingleBadgePosition(pose, verticalOffsetM)
            basePositions[slot] = base
            positions[slot] = base
        }

        applySubtleLateralSpread(LEFT_HAND_ORDER, basePositions, positions, minSeparationM)
        applySubtleLateralSpread(RIGHT_HAND_ORDER, basePositions, positions, minSeparationM)

        return positions
    }

    /**
     * Computes the floating position of the warm amber thumb-completion pill centered between
     * both tracked thumbs and elevated by [verticalOffsetM].
     */
    fun computeThumbPillPosition(
        leftThumbInActivity: Pose,
        rightThumbInActivity: Pose,
        verticalOffsetM: Float = THUMB_PILL_VERTICAL_OFFSET_M,
    ): Vector3 {
        val midpoint = Vector3.lerp(leftThumbInActivity.translation, rightThumbInActivity.translation, 0.5f)
        return midpoint + Vector3.Up * verticalOffsetM
    }

    /**
     * Computes a billboard rotation whose local `+Z` front face looks directly toward [headPosition]
     * with upright world `+Y` alignment. Falls back cleanly to facing `Vector3.Backward` (`+Z`)
     * when [headPosition] is unavailable or coincident with [badgePosition].
     */
    fun computeBillboardRotation(
        badgePosition: Vector3,
        headPosition: Vector3?,
    ): Quaternion {
        if (headPosition == null) {
            return Quaternion.fromLookTowards(Vector3.Backward, Vector3.Up)
        }
        val delta = headPosition - badgePosition
        if (delta.lengthSquared < 1e-6f) {
            return Quaternion.fromLookTowards(Vector3.Backward, Vector3.Up)
        }
        val lookDir = delta.toNormalized()
        val upAxis = if (abs(lookDir.dot(Vector3.Up)) > 0.999f) {
            Vector3.Forward
        } else {
            Vector3.Up
        }
        return Quaternion.fromLookTowards(lookDir, upAxis)
    }

    /**
     * Applies an exponential low-pass filter to stabilize floating badge motion while snapping
     * immediately on initial appearance or large re-entry jumps.
     */
    fun smoothPosition(
        previous: Vector3?,
        target: Vector3,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA,
    ): Vector3 {
        if (previous == null) return target
        if (Vector3.distance(previous, target) > TELEPORT_RESET_DISTANCE_M) return target
        return Vector3.lerp(previous, target, alpha.coerceIn(0f, 1f))
    }

    /**
     * Computes the final smoothed and user-billboarded [Pose] in `ActivitySpace`.
     */
    fun computeBadgePose(
        targetPosition: Vector3,
        previousPosition: Vector3?,
        headPosition: Vector3?,
        alpha: Float = DEFAULT_SMOOTHING_ALPHA,
    ): Pose {
        val smoothedPos = smoothPosition(previousPosition, targetPosition, alpha)
        val rotation = computeBillboardRotation(smoothedPos, headPosition)
        return Pose(smoothedPos, rotation)
    }

    private fun applySubtleLateralSpread(
        order: List<FingerSlot>,
        basePositions: Map<FingerSlot, Vector3>,
        positions: MutableMap<FingerSlot, Vector3>,
        minSeparationM: Float,
    ) {
        if (minSeparationM <= 0f) return

        repeat(2) {
            for (i in 0 until order.size - 1) {
                val slotA = order[i]
                val slotB = order[i + 1]
                val posA = positions[slotA] ?: continue
                val posB = positions[slotB] ?: continue

                val delta = posB - posA
                val dist = delta.length
                if (dist < minSeparationM) {
                    val pushDir = if (dist > 1e-4f) delta / dist else Vector3.Right
                    val halfPush = (minSeparationM - dist) * 0.5f
                    val candidateA = clampOffset(basePositions[slotA]!!, posA - pushDir * halfPush)
                    val candidateB = clampOffset(basePositions[slotB]!!, posB + pushDir * halfPush)
                    positions[slotA] = candidateA
                    positions[slotB] = candidateB
                }
            }
        }
    }

    private fun clampOffset(base: Vector3, candidate: Vector3): Vector3 {
        val offset = candidate - base
        val len = offset.length
        return if (len > MAX_LATERAL_SPREAD_M && len > 1e-6f) {
            base + offset * (MAX_LATERAL_SPREAD_M / len)
        } else {
            candidate
        }
    }
}

/**
 * Dedicated Jetpack XR SceneCore 3D floating overlay controller that anchors 8 transparent,
 * non-interactive glassmorphic letter badges directly above the user's tracked fingertips and
 * 1 warm amber word-completion pill between the user's tracked thumbs.
 *
 * Every [PanelEntity] is explicitly parented to `session.scene.activitySpace` (required in
 * SceneCore 1.0.1) and configured with [SpatialPointerIcon.NONE] so gaze and hand rays never
 * hijack or require pointing at the floating letters.
 */
class SpatialFingerBadgeOverlay(
    private val session: Session,
    private val context: Context,
) {

    private val badgeEntities = LinkedHashMap<FingerSlot, PanelEntity>(8)
    private val badgeViews = LinkedHashMap<FingerSlot, FingerBadge3DView>(8)
    private val smoothedFingerPositions = HashMap<FingerSlot, Vector3>(8)
    private val lastBadgeVisible = HashMap<FingerSlot, Boolean>(8)

    private var thumbPillEntity: PanelEntity? = null
    private var thumbPillView: ThumbPill3DView? = null
    private var smoothedThumbPosition: Vector3? = null
    private var lastThumbVisible: Boolean = false

    private var capabilitiesListener: Consumer<Set<SpatialCapability>>? = null
    private var overlayVisible: Boolean = true
    private var isAttached: Boolean = false
    private var isDisposed: Boolean = false

    /**
     * Enables full passthrough (when permitted) and creates all 9 transparent, non-interactive
     * SceneCore [PanelEntity] badges parented to `session.scene.activitySpace`.
     */
    fun attach() {
        if (isAttached || isDisposed) return

        val scene = runCatching { session.scene }.getOrNull() ?: return
        applyPassthroughPreference(scene.spatialCapabilities)

        val listener = Consumer<Set<SpatialCapability>> { capabilities ->
            if (!isDisposed) {
                applyPassthroughPreference(capabilities)
            }
        }
        capabilitiesListener = listener
        runCatching { scene.addSpatialCapabilitiesChangedListener(listener) }

        val activitySpace = scene.activitySpace

        for (slot in FingerBadgePoseMath.ALL_FINGER_SLOTS) {
            val view = FingerBadge3DView(context, slot)
            val pixelSize = FingerBadgePoseMath.badgePixelSize(slot.finger)
            val targetDimensionsM = FingerBadgePoseMath.badgeDimensionsMeters(slot.finger)
            val entityName = "finger_badge_${slot.hand.name.lowercase()}_${slot.finger.name.lowercase()}"
            val entity = runCatching {
                PanelEntity.create(
                    session,
                    view,
                    pixelSize,
                    entityName,
                    Pose.Identity,
                    activitySpace,
                )
            }.getOrNull() ?: continue

            configureNonInteractivePanel(entity, targetDimensionsM)
            badgeViews[slot] = view
            badgeEntities[slot] = entity
            lastBadgeVisible[slot] = false
        }

        val pillView = ThumbPill3DView(context)
        val pillEntity = runCatching {
            PanelEntity.create(
                session,
                pillView,
                FingerBadgePoseMath.THUMB_PILL_PIXEL_SIZE,
                "thumb_completion_pill",
                Pose.Identity,
                activitySpace,
            )
        }.getOrNull()
        if (pillEntity != null) {
            configureNonInteractivePanel(pillEntity, FingerBadgePoseMath.THUMB_PILL_DIMENSIONS_M)
            thumbPillView = pillView
            thumbPillEntity = pillEntity
            lastThumbVisible = false
        }

        isAttached = true
    }

    /**
     * Updates all 8 fingertip badge poses/visuals and the amber thumb-completion pill for the
     * current tracking frame. Custom [View]s only redraw when their letter/word/pinch state changes.
     */
    fun update(
        spatialFrame: SpatialOverlayFrame,
        prediction: PredictionState,
        gesture: GestureUiState,
    ) {
        if (!isAttached || isDisposed) return

        if (!overlayVisible) {
            hideAllEntities()
            return
        }

        val headPosition = spatialFrame.headPoseInActivity?.translation
        val targetPositions = FingerBadgePoseMath.computeBadgeTargetPositions(
            fingerTipsInActivity = spatialFrame.fingerTipsInActivity,
        )

        for (slot in FingerBadgePoseMath.ALL_FINGER_SLOTS) {
            val entity = badgeEntities[slot] ?: continue
            val view = badgeViews[slot] ?: continue
            val targetPos = targetPositions[slot]
            val letter = prediction.fingerLetters[slot]

            val shouldShow = targetPos != null && letter != null
            if (shouldShow) {
                view.updateContent(
                    letter = letter!!,
                    isPinchActive = gesture.activePinch == slot,
                )
                val pose = FingerBadgePoseMath.computeBadgePose(
                    targetPosition = targetPos!!,
                    previousPosition = smoothedFingerPositions[slot],
                    headPosition = headPosition,
                )
                smoothedFingerPositions[slot] = pose.translation
                runCatching {
                    entity.setPose(pose)
                    if (lastBadgeVisible[slot] != true) {
                        entity.setEnabled(true)
                        lastBadgeVisible[slot] = true
                    }
                }
            } else {
                smoothedFingerPositions.remove(slot)
                if (lastBadgeVisible[slot] != false) {
                    runCatching { entity.setEnabled(false) }
                    lastBadgeVisible[slot] = false
                }
            }
        }

        val pillEntity = thumbPillEntity
        val pillView = thumbPillView
        if (pillEntity != null && pillView != null) {
            val leftThumb = spatialFrame.leftThumbInActivity
            val rightThumb = spatialFrame.rightThumbInActivity
            val topWord = prediction.topWord?.takeIf { it.isNotBlank() }

            val showThumbPill = leftThumb != null && rightThumb != null && topWord != null
            if (showThumbPill) {
                pillView.updateContent(
                    word = topWord!!,
                    thumbsTouching = gesture.thumbsTouching,
                )
                val targetPos = FingerBadgePoseMath.computeThumbPillPosition(
                    leftThumbInActivity = leftThumb!!,
                    rightThumbInActivity = rightThumb!!,
                )
                val pose = FingerBadgePoseMath.computeBadgePose(
                    targetPosition = targetPos,
                    previousPosition = smoothedThumbPosition,
                    headPosition = headPosition,
                )
                smoothedThumbPosition = pose.translation
                runCatching {
                    pillEntity.setPose(pose)
                    if (!lastThumbVisible) {
                        pillEntity.setEnabled(true)
                        lastThumbVisible = true
                    }
                }
            } else {
                smoothedThumbPosition = null
                if (lastThumbVisible) {
                    runCatching { pillEntity.setEnabled(false) }
                    lastThumbVisible = false
                }
            }
        }
    }

    /**
     * Shows or hides all 9 spatial badges (e.g., hidden during QWERTY/Symbols fallback or mock mode).
     */
    fun setVisible(visible: Boolean) {
        if (overlayVisible == visible) return
        overlayVisible = visible
        if (!visible) {
            hideAllEntities()
        }
    }

    /**
     * Disposes all 9 SceneCore [PanelEntity] instances and removes capability listeners.
     */
    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        isAttached = false

        capabilitiesListener?.let { listener ->
            runCatching { session.scene.removeSpatialCapabilitiesChangedListener(listener) }
        }
        capabilitiesListener = null

        for (entity in badgeEntities.values) {
            runCatching { entity.dispose() }
        }
        badgeEntities.clear()
        badgeViews.clear()
        smoothedFingerPositions.clear()
        lastBadgeVisible.clear()

        thumbPillEntity?.let { entity ->
            runCatching { entity.dispose() }
        }
        thumbPillEntity = null
        thumbPillView = null
        smoothedThumbPosition = null
        lastThumbVisible = false
    }

    private fun applyPassthroughPreference(capabilities: Set<SpatialCapability>) {
        if (SpatialCapability.PASSTHROUGH_CONTROL in capabilities) {
            runCatching {
                session.scene.spatialEnvironment.preferredPassthroughOpacity = 1f
            }
        }
    }

    private fun configureNonInteractivePanel(
        entity: PanelEntity,
        targetDimensionsM: FloatSize2d,
    ) {
        runCatching {
            val naturalWidthM = entity.size.width
            if (naturalWidthM > 0f) {
                val scale = FingerBadgePoseMath.computePanelScale(
                    targetWidthMeters = targetDimensionsM.width,
                    naturalWidthMeters = naturalWidthM,
                )
                entity.setScale(scale)
            }
        }
        runCatching { entity.cornerRadius = 0f }
        runCatching {
            val pointerComponent = SpatialPointerComponent.create(session)
            if (entity.addComponent(pointerComponent)) {
                pointerComponent.spatialPointerIcon = SpatialPointerIcon.NONE
            }
        }
        runCatching { entity.setEnabled(false) }
    }

    private fun hideAllEntities() {
        for ((slot, entity) in badgeEntities) {
            if (lastBadgeVisible[slot] != false) {
                runCatching { entity.setEnabled(false) }
                lastBadgeVisible[slot] = false
            }
        }
        smoothedFingerPositions.clear()

        val pillEntity = thumbPillEntity
        if (pillEntity != null && lastThumbVisible) {
            runCatching { pillEntity.setEnabled(false) }
            lastThumbVisible = false
        }
        smoothedThumbPosition = null
    }
}

/**
 * Lightweight transparent Canvas [View] rendering one floating Stitch Material 3 glassmorphic
 * letter badge, optional index flick cue (`⌄ SPC` / `⌄ DEL`), vertical glowing cyan tether stem,
 * and fingertip anchor ring. Performs zero allocations during [onDraw].
 */
internal class FingerBadge3DView(
    context: Context,
    private val slot: FingerSlot,
) : View(context) {

    private var currentLetter: Char = ' '
    private var currentPinchActive: Boolean = false

    private val isIndex: Boolean = slot.finger == Finger.INDEX
    private val indexCueText: String? = when {
        slot.finger == Finger.INDEX && slot.hand == HandSide.RIGHT -> "⌄ SPC"
        slot.finger == Finger.INDEX && slot.hand == HandSide.LEFT -> "⌄ DEL"
        else -> null
    }

    private val cardRect = RectF()
    private val innerSheenRect = RectF()

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val glassFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_ACTIVE_CYAN_FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COLOR_TOP_SHEEN
    }
    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val cuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val stemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val anchorRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val anchorDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var cardCornerRadius: Float = 0f
    private var anchorCenterX: Float = 0f
    private var anchorCenterY: Float = 0f
    private var anchorRadius: Float = 0f
    private var haloRadius: Float = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateContent(letter: Char, isPinchActive: Boolean) {
        val displayChar = letter.uppercaseChar()
        if (displayChar == currentLetter && isPinchActive == currentPinchActive) {
            return
        }
        currentLetter = displayChar
        currentPinchActive = isPinchActive
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onHoverEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()
        val padX = wf * 0.10f
        val padTop = hf * 0.06f
        val cardBottom = hf * 0.72f

        cardRect.set(padX, padTop, wf - padX, cardBottom)
        val cardW = cardRect.width()
        val cardH = cardRect.height()
        cardCornerRadius = cardW * 0.28f

        val strokeW = (wf * 0.032f).coerceAtLeast(1.2f)
        borderPaint.strokeWidth = strokeW
        sheenPaint.strokeWidth = (strokeW * 0.65f).coerceAtLeast(1f)
        innerSheenRect.set(
            cardRect.left + strokeW,
            cardRect.top + strokeW,
            cardRect.right - strokeW,
            cardRect.bottom - strokeW,
        )

        glassFillPaint.shader = LinearGradient(
            0f,
            cardRect.top,
            0f,
            cardRect.bottom,
            COLOR_GLASS_TOP,
            COLOR_GLASS_BOTTOM,
            Shader.TileMode.CLAMP,
        )

        anchorCenterX = wf * 0.5f
        anchorCenterY = hf * 0.90f
        anchorRadius = min(wf, hf) * 0.072f
        haloRadius = maxOf(cardW, cardH) * 0.72f

        haloPaint.shader = RadialGradient(
            cardRect.centerX(),
            cardRect.centerY(),
            haloRadius,
            intArrayOf(COLOR_ACTIVE_HALO_INNER, COLOR_ACTIVE_HALO_MID, Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )

        stemPaint.strokeWidth = (wf * 0.028f).coerceAtLeast(1.1f)
        anchorRingPaint.strokeWidth = (wf * 0.030f).coerceAtLeast(1.2f)

        letterPaint.textSize = if (isIndex) cardW * 0.54f else cardW * 0.60f
        cuePaint.textSize = cardW * 0.175f
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return

        val isActive = currentPinchActive
        val cx = anchorCenterX

        // 1. Active cyan outer radial halo
        if (isActive) {
            canvas.drawCircle(cardRect.centerX(), cardRect.centerY(), haloRadius, haloPaint)
        }

        // 2. Vertical glowing cyan tether stem + fingertip anchor ring
        stemPaint.color = if (isActive) COLOR_ACTIVE_CYAN_SOLID else COLOR_TETHER_CYAN
        val stemEndY = (anchorCenterY - anchorRadius).coerceAtLeast(cardRect.bottom)
        canvas.drawLine(cx, cardRect.bottom, cx, stemEndY, stemPaint)

        anchorRingPaint.color = if (isActive) COLOR_ACTIVE_CYAN_SOLID else COLOR_SPECULAR_CYAN
        canvas.drawCircle(cx, anchorCenterY, anchorRadius, anchorRingPaint)

        anchorDotPaint.color = if (isActive) COLOR_ACTIVE_CYAN_SOLID else COLOR_ANCHOR_DOT_IDLE
        canvas.drawCircle(cx, anchorCenterY, anchorRadius * 0.42f, anchorDotPaint)

        // 3. Frosted glass card fill & specular cyan border
        canvas.drawRoundRect(
            cardRect,
            cardCornerRadius,
            cardCornerRadius,
            if (isActive) activeFillPaint else glassFillPaint,
        )

        if (!isActive) {
            canvas.drawRoundRect(
                innerSheenRect,
                (cardCornerRadius - borderPaint.strokeWidth).coerceAtLeast(0f),
                (cardCornerRadius - borderPaint.strokeWidth).coerceAtLeast(0f),
                sheenPaint,
            )
        }

        borderPaint.color = when {
            isActive -> COLOR_ACTIVE_BORDER
            isIndex -> COLOR_SPECULAR_CYAN
            else -> COLOR_SUBTLE_CYAN_BORDER
        }
        canvas.drawRoundRect(cardRect, cardCornerRadius, cardCornerRadius, borderPaint)

        // 4. Letter glyph
        letterPaint.color = if (isActive) COLOR_ACTIVE_TEXT else COLOR_IDLE_TEXT
        val letterCenterY = if (indexCueText != null) {
            cardRect.top + cardRect.height() * 0.43f
        } else {
            cardRect.centerY()
        }
        val letterBaseline = letterCenterY - (letterPaint.descent() + letterPaint.ascent()) * 0.5f
        canvas.drawText(currentLetter.toString(), cx, letterBaseline, letterPaint)

        // 5. Optional Index flick cue ("⌄ SPC" / "⌄ DEL")
        if (indexCueText != null) {
            cuePaint.color = if (isActive) COLOR_ACTIVE_TEXT else COLOR_SPECULAR_CYAN
            val cueCenterY = cardRect.bottom - cardRect.height() * 0.16f
            val cueBaseline = cueCenterY - (cuePaint.descent() + cuePaint.ascent()) * 0.5f
            canvas.drawText(indexCueText, cx, cueBaseline, cuePaint)
        }
    }

    companion object {
        private const val COLOR_GLASS_TOP = 0xE6262A33.toInt()
        private const val COLOR_GLASS_BOTTOM = 0xD9181C24.toInt()
        private const val COLOR_SPECULAR_CYAN = 0xFF8AEBFF.toInt()
        private const val COLOR_SUBTLE_CYAN_BORDER = 0x998AEBFF.toInt()
        private const val COLOR_TOP_SHEEN = 0x33FFFFFF
        private const val COLOR_TETHER_CYAN = 0xB88AEBFF.toInt()
        private const val COLOR_ANCHOR_DOT_IDLE = 0x808AEBFF.toInt()
        private const val COLOR_IDLE_TEXT = 0xFFDFE2EE.toInt()

        private const val COLOR_ACTIVE_CYAN_FILL = 0xF522D3EE.toInt()
        private const val COLOR_ACTIVE_CYAN_SOLID = 0xFF22D3EE.toInt()
        private const val COLOR_ACTIVE_BORDER = 0xFFD8FAFF.toInt()
        private const val COLOR_ACTIVE_TEXT = 0xFF00363E.toInt()
        private const val COLOR_ACTIVE_HALO_INNER = 0x8022D3EE.toInt()
        private const val COLOR_ACTIVE_HALO_MID = 0x3322D3EE
    }
}

/**
 * Lightweight transparent Canvas [View] rendering the floating warm amber word-completion pill
 * between both tracked thumbs (`#EBFFB147` fill, `#FFD6A7` specular border, `#704500` bold
 * top word, subtle `"Tap Thumbs"` caption, and horizontal amber tether dots).
 */
internal class ThumbPill3DView(
    context: Context,
) : View(context) {

    private var currentWord: String = ""
    private var currentThumbsTouching: Boolean = false

    private val pillRect = RectF()
    private val haloRect = RectF()

    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val tetherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        color = COLOR_AMBER_TEXT
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        color = COLOR_AMBER_CAPTION
    }

    private var pillCornerRadius: Float = 0f
    private var baseWordTextSize: Float = 0f
    private var fittedWordTextSize: Float = 0f
    private var dotRadius: Float = 0f

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun updateContent(word: String, thumbsTouching: Boolean) {
        if (word == currentWord && thumbsTouching == currentThumbsTouching) {
            return
        }
        val wordChanged = word != currentWord
        currentWord = word
        currentThumbsTouching = thumbsTouching
        if (wordChanged) {
            recomputeFittedWordSize()
        }
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun onHoverEvent(event: MotionEvent?): Boolean = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val wf = w.toFloat()
        val hf = h.toFloat()
        val padX = wf * 0.11f
        val padY = hf * 0.14f

        pillRect.set(padX, padY, wf - padX, hf - padY)
        haloRect.set(padX * 0.65f, padY * 0.35f, wf - padX * 0.65f, hf - padY * 0.35f)
        pillCornerRadius = pillRect.height() * 0.5f

        borderPaint.strokeWidth = (hf * 0.042f).coerceAtLeast(1.3f)
        tetherPaint.strokeWidth = (hf * 0.036f).coerceAtLeast(1.1f)
        dotRadius = hf * 0.068f

        haloPaint.shader = RadialGradient(
            pillRect.centerX(),
            pillRect.centerY(),
            wf * 0.5f,
            intArrayOf(COLOR_AMBER_HALO_INNER, COLOR_AMBER_HALO_MID, Color.TRANSPARENT),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )

        baseWordTextSize = pillRect.height() * 0.44f
        captionPaint.textSize = pillRect.height() * 0.21f
        recomputeFittedWordSize()
    }

    private fun recomputeFittedWordSize() {
        val maxTextWidth = pillRect.width() * 0.80f
        if (maxTextWidth <= 0f || currentWord.isEmpty()) {
            fittedWordTextSize = baseWordTextSize
            return
        }
        wordPaint.textSize = baseWordTextSize
        val measured = wordPaint.measureText(currentWord)
        fittedWordTextSize = if (measured > maxTextWidth && measured > 0f) {
            (baseWordTextSize * (maxTextWidth / measured)).coerceAtLeast(baseWordTextSize * 0.55f)
        } else {
            baseWordTextSize
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return

        val isTouching = currentThumbsTouching
        val cy = pillRect.centerY()

        // 1. Brighter outer warm amber glow when thumbs are touching
        if (isTouching) {
            canvas.drawRoundRect(
                haloRect,
                haloRect.height() * 0.5f,
                haloRect.height() * 0.5f,
                haloPaint,
            )
        }

        // 2. Horizontal amber tether dots on both sides of the pill
        val leftDotX = pillRect.left * 0.42f
        val rightDotX = width - pillRect.left * 0.42f
        tetherPaint.color = if (isTouching) COLOR_AMBER_BORDER_ACTIVE else COLOR_AMBER_TETHER
        dotPaint.color = if (isTouching) COLOR_AMBER_FILL_ACTIVE else COLOR_AMBER_BORDER

        canvas.drawLine(leftDotX + dotRadius, cy, pillRect.left, cy, tetherPaint)
        canvas.drawCircle(leftDotX, cy, dotRadius, dotPaint)

        canvas.drawLine(pillRect.right, cy, rightDotX - dotRadius, cy, tetherPaint)
        canvas.drawCircle(rightDotX, cy, dotRadius, dotPaint)

        // 3. Warm amber glass pill + specular border
        pillFillPaint.color = if (isTouching) COLOR_AMBER_FILL_ACTIVE else COLOR_AMBER_FILL
        canvas.drawRoundRect(pillRect, pillCornerRadius, pillCornerRadius, pillFillPaint)

        borderPaint.color = if (isTouching) COLOR_AMBER_BORDER_ACTIVE else COLOR_AMBER_BORDER
        canvas.drawRoundRect(pillRect, pillCornerRadius, pillCornerRadius, borderPaint)

        // 4. Bold completion word
        wordPaint.textSize = fittedWordTextSize
        val wordCenterY = pillRect.top + pillRect.height() * 0.40f
        val wordBaseline = wordCenterY - (wordPaint.descent() + wordPaint.ascent()) * 0.5f
        canvas.drawText(currentWord, pillRect.centerX(), wordBaseline, wordPaint)

        // 5. Subtle "Tap Thumbs" caption
        val captionCenterY = pillRect.top + pillRect.height() * 0.77f
        val captionBaseline = captionCenterY - (captionPaint.descent() + captionPaint.ascent()) * 0.5f
        canvas.drawText(CAPTION_TEXT, pillRect.centerX(), captionBaseline, captionPaint)
    }

    companion object {
        private const val CAPTION_TEXT = "Tap Thumbs"
        private const val COLOR_AMBER_FILL = 0xEBFFB147.toInt()
        private const val COLOR_AMBER_FILL_ACTIVE = 0xFAFFC66D.toInt()
        private const val COLOR_AMBER_BORDER = 0xFFFFD6A7.toInt()
        private const val COLOR_AMBER_BORDER_ACTIVE = 0xFFFFF2DD.toInt()
        private const val COLOR_AMBER_TETHER = 0xB8FFD6A7.toInt()
        private const val COLOR_AMBER_TEXT = 0xFF704500.toInt()
        private const val COLOR_AMBER_CAPTION = 0xD9704500.toInt()
        private const val COLOR_AMBER_HALO_INNER = 0x8CFFB147.toInt()
        private const val COLOR_AMBER_HALO_MID = 0x38FFB147
    }
}
