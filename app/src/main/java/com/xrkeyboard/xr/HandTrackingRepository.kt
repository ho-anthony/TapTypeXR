package com.xrkeyboard.xr

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Scene
import androidx.xr.scenecore.scene
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.Vec3
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * Current status of ARCore for Jetpack XR hand tracking.
 */
sealed interface HandTrackingStatus {
    data object Idle : HandTrackingStatus
    data object Active : HandTrackingStatus
    data class Unavailable(val reason: String) : HandTrackingStatus
}

/**
 * Per-frame 3D poses transformed into SceneCore [androidx.xr.scenecore.ActivitySpace] for rendering
 * true 3D fingertip-anchored badges and the thumb-completion pill.
 */
data class SpatialOverlayFrame(
    val fingerTipsInActivity: Map<FingerSlot, Pose>,
    val leftThumbInActivity: Pose?,
    val rightThumbInActivity: Pose?,
    val headPoseInActivity: Pose?,
    val leftTracking: Boolean,
    val rightTracking: Boolean,
) {
    companion object {
        val EMPTY = SpatialOverlayFrame(
            fingerTipsInActivity = emptyMap(),
            leftThumbInActivity = null,
            rightThumbInActivity = null,
            headPoseInActivity = null,
            leftTracking = false,
            rightTracking = false,
        )
    }
}

/**
 * Result of attempting to configure and attach to a live Jetpack XR [Session].
 *
 * Callers that consume both gesture frames and 3D overlay frames should prefer collecting
 * [combinedFrames] to share a single upstream `combine` subscription per frame.
 */
data class HandTrackingConnection(
    val status: HandTrackingStatus,
    val frames: Flow<BothHandsFrame>,
    val spatialFrames: Flow<SpatialOverlayFrame> = emptyFlow(),
    val hasHeadTracking: Boolean = false,
    val combinedFrames: Flow<Pair<BothHandsFrame, SpatialOverlayFrame>> = emptyFlow(),
)

/**
 * Configures an ARCore for Jetpack XR [Session] for dual-hand (and optional head-pose) tracking
 * and transforms raw [Hand.State] + [ArDevice.State] streams into:
 * - Perception-space [BothHandsFrame] emissions for pinch/flick/thumb-tap gesture recognition
 *   (works in both Activity Full Space sessions and perception-only IME sessions).
 * - ActivitySpace [SpatialOverlayFrame] emissions for 3D SceneCore finger-floating badges.
 */
class HandTrackingRepository(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    /**
     * Safely attempts to create an XR [Session] for [activity] when Compose's `LocalSession`
     * is not already available. Returns null on non-XR devices/emulators or on failure.
     */
    fun tryCreateSession(activity: Activity): Session? {
        return try {
            when (val result = Session.create(activity)) {
                is SessionCreateSuccess -> result.session
                else -> null
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Backward-compatible overload that configures [session] without a [Context] permission check,
     * returning only the resulting [HandTrackingStatus].
     */
    fun configureSession(session: Session): HandTrackingStatus {
        return configureSession(session = session, context = null, enableHeadTracking = true).first
    }

    /**
     * Configures [session] for [HandTrackingMode.BOTH] and (optionally) [DeviceTrackingMode.SPATIAL].
     *
     * Never allows missing `HEAD_TRACKING` permission or unsupported [DeviceTrackingMode.SPATIAL]
     * to roll back hand tracking: if spatial head tracking is denied or throws
     * [SecurityException] / [UnsupportedOperationException], automatically falls back to
     * `HandTrackingMode.BOTH` with `DeviceTrackingMode.DISABLED`.
     *
     * @return Pair of `(status, hasHeadTracking)`.
     */
    fun configureSession(
        session: Session,
        context: Context?,
        enableHeadTracking: Boolean = true,
    ): Pair<HandTrackingStatus, Boolean> {
        if (context != null && !hasPermission(context, PERMISSION_HAND_TRACKING)) {
            return HandTrackingStatus.Unavailable("HAND_TRACKING permission not granted") to false
        }

        val shouldTrySpatialHead = enableHeadTracking && (
            context == null || hasPermission(context, PERMISSION_HEAD_TRACKING)
        )

        if (shouldTrySpatialHead) {
            val spatialResult = try {
                session.configure(
                    session.config.copy(
                        handTracking = HandTrackingMode.BOTH,
                        deviceTracking = DeviceTrackingMode.SPATIAL,
                    ),
                )
            } catch (_: SecurityException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }

            if (spatialResult is SessionConfigureSuccess) {
                return HandTrackingStatus.Active to true
            }
        }

        // Fall back to hand tracking alone so head-tracking failure NEVER kills hand tracking.
        return try {
            val handOnlyResult = session.configure(
                session.config.copy(
                    handTracking = HandTrackingMode.BOTH,
                    deviceTracking = DeviceTrackingMode.DISABLED,
                ),
            )
            if (handOnlyResult is SessionConfigureSuccess) {
                HandTrackingStatus.Active to false
            } else {
                HandTrackingStatus.Unavailable(
                    "XR hand tracking configuration failed (${handOnlyResult::class.simpleName})",
                ) to false
            }
        } catch (se: SecurityException) {
            HandTrackingStatus.Unavailable(
                se.message?.takeIf { it.isNotBlank() }
                    ?: "HAND_TRACKING permission required for XR hand tracking",
            ) to false
        } catch (t: Throwable) {
            HandTrackingStatus.Unavailable(
                t.message?.takeIf { it.isNotBlank() }
                    ?: "XR hand tracking unavailable on this device",
            ) to false
        }
    }

    /**
     * Configures [session] and returns a [HandTrackingConnection] with the resulting status,
     * perception-space [BothHandsFrame] flow, optional ActivitySpace [SpatialOverlayFrame] flow,
     * and single-subscription [HandTrackingConnection.combinedFrames] flow.
     *
     * @param enableActivitySpaceTransforms When `true`, transforms tracked joints and head pose
     *   into `session.scene.activitySpace` (safely wrapped in `runCatching` so perception-only
     *   sessions never throw `NoSuchElementException`). Pass `false` for perception-only IME
     *   sessions.
     * @param onStreamError Invoked with a human-readable message if the underlying XR stream fails
     *   mid-session.
     */
    fun startTracking(
        session: Session,
        context: Context? = null,
        enableActivitySpaceTransforms: Boolean = true,
        onStreamError: ((String) -> Unit)? = null,
    ): HandTrackingConnection {
        val (status, hasHeadTracking) = configureSession(
            session = session,
            context = context,
            enableHeadTracking = enableActivitySpaceTransforms,
        )
        if (status !is HandTrackingStatus.Active) {
            return HandTrackingConnection(
                status = status,
                frames = emptyFlow(),
                spatialFrames = emptyFlow(),
                hasHeadTracking = false,
                combinedFrames = emptyFlow(),
            )
        }

        return try {
            val leftHand = runCatching { Hand.left(session) }.getOrNull()
            val rightHand = runCatching { Hand.right(session) }.getOrNull()
            if (leftHand == null && rightHand == null) {
                return HandTrackingConnection(
                    status = HandTrackingStatus.Unavailable("No XR hand trackers reported by session"),
                    frames = emptyFlow(),
                    spatialFrames = emptyFlow(),
                    hasHeadTracking = hasHeadTracking,
                    combinedFrames = emptyFlow(),
                )
            }

            val arDevice = if (hasHeadTracking) {
                runCatching { ArDevice.getInstance(session) }.getOrNull()
            } else {
                null
            }
            val scene: Scene? = if (enableActivitySpaceTransforms) {
                runCatching { session.scene }.getOrNull()
            } else {
                null
            }

            // Guard every upstream with onStart { emit(null) } so combine() never stalls when
            // one hand or head tracker has not emitted yet.
            val leftFlow: Flow<Hand.State?> = (leftHand?.state ?: flowOf(null)).onStart { emit(null) }
            val rightFlow: Flow<Hand.State?> = (rightHand?.state ?: flowOf(null)).onStart { emit(null) }
            val deviceFlow: Flow<ArDevice.State?> = (arDevice?.state ?: flowOf(null)).onStart { emit(null) }

            val pairedFlow: Flow<Pair<BothHandsFrame, SpatialOverlayFrame>> =
                combine(leftFlow, rightFlow, deviceFlow) { leftState, rightState, deviceState ->
                    val (headForward, headUp) = extractHeadOrientation(deviceState)
                    val handsFrame = BothHandsFrame(
                        timestampMs = clockMs(),
                        left = leftState.toHandPose(HandSide.LEFT),
                        right = rightState.toHandPose(HandSide.RIGHT),
                        headForward = headForward,
                        headUp = headUp,
                    )
                    val spatialFrame = buildSpatialOverlayFrame(
                        leftState = leftState,
                        rightState = rightState,
                        deviceState = deviceState,
                        scene = scene,
                    )
                    handsFrame to spatialFrame
                }.catch { throwable ->
                    if (throwable is CancellationException) throw throwable
                    val reason = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "XR hand tracking stream interrupted (${throwable::class.simpleName})"
                    onStreamError?.invoke(reason)
                }

            HandTrackingConnection(
                status = HandTrackingStatus.Active,
                frames = pairedFlow.map { it.first },
                spatialFrames = pairedFlow.map { it.second },
                hasHeadTracking = hasHeadTracking,
                combinedFrames = pairedFlow,
            )
        } catch (t: Throwable) {
            HandTrackingConnection(
                status = HandTrackingStatus.Unavailable(
                    t.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to attach ARCore hand observers",
                ),
                frames = emptyFlow(),
                spatialFrames = emptyFlow(),
                hasHeadTracking = hasHeadTracking,
                combinedFrames = emptyFlow(),
            )
        }
    }

    /**
     * Convenience helper that directly returns a [Flow] of [BothHandsFrame] for [session],
     * or an empty flow if hand tracking is unavailable.
     */
    fun observeHands(session: Session): Flow<BothHandsFrame> = startTracking(session).frames

    private fun hasPermission(context: Context, permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun extractHeadOrientation(deviceState: ArDevice.State?): Pair<Vec3, Vec3> {
        if (deviceState != null && deviceState.trackingState == TrackingState.TRACKING) {
            val pose = deviceState.devicePose
            return pose.forward.toVec3() to pose.up.toVec3()
        }
        return DEFAULT_HEAD_FORWARD to DEFAULT_HEAD_UP
    }

    private fun Hand.State?.toHandPose(side: HandSide): HandPose? {
        if (this == null || trackingState != TrackingState.TRACKING) return null

        val joints = handJoints
        val thumbTip = joints[HandJointType.THUMB_TIP]?.translation?.toVec3() ?: return null

        val fingerTips = buildMap {
            joints[HandJointType.INDEX_TIP]?.translation?.toVec3()?.let { put(Finger.INDEX, it) }
            joints[HandJointType.MIDDLE_TIP]?.translation?.toVec3()?.let { put(Finger.MIDDLE, it) }
            joints[HandJointType.RING_TIP]?.translation?.toVec3()?.let { put(Finger.RING, it) }
            joints[HandJointType.LITTLE_TIP]?.translation?.toVec3()?.let { put(Finger.PINKY, it) }
        }
        if (fingerTips.isEmpty()) return null

        return HandPose(
            side = side,
            thumbTip = thumbTip,
            fingerTips = fingerTips,
        )
    }

    private fun buildSpatialOverlayFrame(
        leftState: Hand.State?,
        rightState: Hand.State?,
        deviceState: ArDevice.State?,
        scene: Scene?,
    ): SpatialOverlayFrame {
        val leftTracking = leftState?.trackingState == TrackingState.TRACKING
        val rightTracking = rightState?.trackingState == TrackingState.TRACKING

        if (scene == null) {
            return SpatialOverlayFrame(
                fingerTipsInActivity = emptyMap(),
                leftThumbInActivity = null,
                rightThumbInActivity = null,
                headPoseInActivity = null,
                leftTracking = leftTracking,
                rightTracking = rightTracking,
            )
        }

        val perceptionSpace = runCatching { scene.perceptionSpace }.getOrNull()
        val activitySpace = runCatching { scene.activitySpace }.getOrNull()
        if (perceptionSpace == null || activitySpace == null) {
            return SpatialOverlayFrame(
                fingerTipsInActivity = emptyMap(),
                leftThumbInActivity = null,
                rightThumbInActivity = null,
                headPoseInActivity = null,
                leftTracking = leftTracking,
                rightTracking = rightTracking,
            )
        }

        fun toActivity(perceptionPose: Pose?): Pose? {
            if (perceptionPose == null) return null
            return runCatching {
                perceptionSpace.transformPoseTo(perceptionPose, activitySpace)
            }.getOrNull()
        }

        val fingerTipsInActivity = LinkedHashMap<FingerSlot, Pose>(8)

        fun collectHand(state: Hand.State?, side: HandSide): Pose? {
            if (state == null || state.trackingState != TrackingState.TRACKING) return null
            val joints = state.handJoints
            toActivity(joints[HandJointType.INDEX_TIP])?.let {
                fingerTipsInActivity[FingerSlot(side, Finger.INDEX)] = it
            }
            toActivity(joints[HandJointType.MIDDLE_TIP])?.let {
                fingerTipsInActivity[FingerSlot(side, Finger.MIDDLE)] = it
            }
            toActivity(joints[HandJointType.RING_TIP])?.let {
                fingerTipsInActivity[FingerSlot(side, Finger.RING)] = it
            }
            toActivity(joints[HandJointType.LITTLE_TIP])?.let {
                fingerTipsInActivity[FingerSlot(side, Finger.PINKY)] = it
            }
            return toActivity(joints[HandJointType.THUMB_TIP])
        }

        val leftThumb = collectHand(leftState, HandSide.LEFT)
        val rightThumb = collectHand(rightState, HandSide.RIGHT)
        val headPose = if (deviceState != null && deviceState.trackingState == TrackingState.TRACKING) {
            toActivity(deviceState.devicePose)
        } else {
            null
        }

        return SpatialOverlayFrame(
            fingerTipsInActivity = fingerTipsInActivity,
            leftThumbInActivity = leftThumb,
            rightThumbInActivity = rightThumb,
            headPoseInActivity = headPose,
            leftTracking = leftTracking,
            rightTracking = rightTracking,
        )
    }

    private fun Vector3.toVec3(): Vec3 = Vec3(x = x, y = y, z = z)

    companion object {
        const val PERMISSION_HAND_TRACKING = "android.permission.HAND_TRACKING"
        const val PERMISSION_HEAD_TRACKING = "android.permission.HEAD_TRACKING"

        val DEFAULT_HEAD_FORWARD = Vec3(0f, 0f, -1f)
        val DEFAULT_HEAD_UP = Vec3(0f, 1f, 0f)
    }
}
