package com.xrkeyboard.xr

import android.app.Activity
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.runtime.math.Vector3
import com.xrkeyboard.domain.model.BothHandsFrame
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.HandPose
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.Vec3
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf

/**
 * Current status of ARCore for Jetpack XR hand tracking.
 */
sealed interface HandTrackingStatus {
    data object Idle : HandTrackingStatus
    data object Active : HandTrackingStatus
    data class Unavailable(val reason: String) : HandTrackingStatus
}

/**
 * Result of attempting to configure and attach to a live Jetpack XR [Session].
 */
data class HandTrackingConnection(
    val status: HandTrackingStatus,
    val frames: Flow<BothHandsFrame>,
)

/**
 * Configures an ARCore for Jetpack XR [Session] for dual-hand and head-pose tracking and
 * transforms raw [Hand.State] + [ArDevice.State] streams into domain [BothHandsFrame] emissions.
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
     * Configures [session] with [HandTrackingMode.BOTH] and [DeviceTrackingMode.SPATIAL_LAST_KNOWN].
     * Degrades cleanly to [HandTrackingStatus.Unavailable] if unsupported or lacking permissions.
     */
    fun configureSession(session: Session): HandTrackingStatus {
        return try {
            val result = session.configure(
                session.config.copy(
                    handTracking = HandTrackingMode.BOTH,
                    deviceTracking = DeviceTrackingMode.SPATIAL_LAST_KNOWN,
                ),
            )
            if (result is SessionConfigureSuccess) {
                HandTrackingStatus.Active
            } else {
                HandTrackingStatus.Unavailable(
                    "XR hand tracking configuration failed (${result::class.simpleName})",
                )
            }
        } catch (se: SecurityException) {
            HandTrackingStatus.Unavailable(
                se.message ?: "HAND_TRACKING permission required for XR hand tracking",
            )
        } catch (t: Throwable) {
            HandTrackingStatus.Unavailable(
                t.message ?: "XR hand tracking unavailable on this device",
            )
        }
    }

    /**
     * Configures [session] and returns a [HandTrackingConnection] with the resulting status and
     * a cold [Flow] of [BothHandsFrame] updates. If configuration or tracker lookup fails,
     * returns [HandTrackingStatus.Unavailable] with an empty flow so callers can switch to mock mode.
     */
    fun startTracking(session: Session): HandTrackingConnection {
        val status = configureSession(session)
        if (status !is HandTrackingStatus.Active) {
            return HandTrackingConnection(status = status, frames = emptyFlow())
        }

        return try {
            val leftHand = runCatching { Hand.left(session) }.getOrNull()
            val rightHand = runCatching { Hand.right(session) }.getOrNull()
            if (leftHand == null && rightHand == null) {
                return HandTrackingConnection(
                    status = HandTrackingStatus.Unavailable("No XR hand trackers reported by session"),
                    frames = emptyFlow(),
                )
            }

            val arDevice = runCatching { ArDevice.getInstance(session) }.getOrNull()
            val leftFlow: Flow<Hand.State?> = leftHand?.state ?: flowOf(null)
            val rightFlow: Flow<Hand.State?> = rightHand?.state ?: flowOf(null)
            val deviceFlow: Flow<ArDevice.State?> = arDevice?.state ?: flowOf(null)

            val combinedFlow = combine(leftFlow, rightFlow, deviceFlow) { leftState, rightState, deviceState ->
                val (headForward, headUp) = extractHeadOrientation(deviceState)
                BothHandsFrame(
                    timestampMs = clockMs(),
                    left = leftState.toHandPose(HandSide.LEFT),
                    right = rightState.toHandPose(HandSide.RIGHT),
                    headForward = headForward,
                    headUp = headUp,
                )
            }.catch {
                // Gracefully terminate stream if XR runtime disconnects mid-session.
            }

            HandTrackingConnection(
                status = HandTrackingStatus.Active,
                frames = combinedFlow,
            )
        } catch (t: Throwable) {
            HandTrackingConnection(
                status = HandTrackingStatus.Unavailable(
                    t.message ?: "Failed to attach ARCore hand observers",
                ),
                frames = emptyFlow(),
            )
        }
    }

    /**
     * Convenience helper that directly returns a [Flow] of [BothHandsFrame] for an already-configured
     * [session], or an empty flow if hand tracking is unavailable.
     */
    fun observeHands(session: Session): Flow<BothHandsFrame> = startTracking(session).frames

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

    private fun Vector3.toVec3(): Vec3 = Vec3(x = x, y = y, z = z)

    companion object {
        val DEFAULT_HEAD_FORWARD = Vec3(0f, 0f, -1f)
        val DEFAULT_HEAD_UP = Vec3(0f, 1f, 0f)
    }
}
