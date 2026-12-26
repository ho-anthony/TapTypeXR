package com.xrkeyboard.xr

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.xr.arcore.ArDevice
import androidx.xr.arcore.Hand
import androidx.xr.arcore.HandJointType
import androidx.xr.arcore.TrackingState
import androidx.xr.runtime.Config
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionConfigureSuccess
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.ActivitySpace
import androidx.xr.scenecore.PerceptionSpace
import androidx.xr.scenecore.Scene
import androidx.xr.scenecore.scene
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class HandTrackingRepositoryTest {

    private val repository = HandTrackingRepository(clockMs = { 1234L })

    @BeforeEach
    fun setUp() {
        mockkStatic(ContextCompat::class)
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `configureSession returns Unavailable when HAND_TRACKING permission is denied`() {
        val session = mockk<Session>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
        } returns PackageManager.PERMISSION_DENIED

        val (status, hasHead) = repository.configureSession(session, context)

        assertTrue(status is HandTrackingStatus.Unavailable)
        assertEquals("HAND_TRACKING permission not granted", (status as HandTrackingStatus.Unavailable).reason)
        assertFalse(hasHead)
        verify(exactly = 0) { session.configure(any()) }
    }

    @Test
    fun `configureSession falls back to DeviceTrackingMode DISABLED when HEAD_TRACKING is denied`() {
        val session = mockk<Session>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { session.config } returns Config()
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
        } returns PackageManager.PERMISSION_GRANTED
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
        } returns PackageManager.PERMISSION_DENIED
        every {
            session.configure(
                match {
                    it.handTracking == HandTrackingMode.BOTH &&
                        it.deviceTracking == DeviceTrackingMode.DISABLED
                },
            )
        } returns SessionConfigureSuccess()

        val (status, hasHead) = repository.configureSession(session, context)

        assertEquals(HandTrackingStatus.Active, status)
        assertFalse(hasHead)
        verify(exactly = 0) {
            session.configure(match { it.deviceTracking == DeviceTrackingMode.SPATIAL })
        }
        verify(exactly = 1) {
            session.configure(
                match {
                    it.handTracking == HandTrackingMode.BOTH &&
                        it.deviceTracking == DeviceTrackingMode.DISABLED
                },
            )
        }
    }

    @Test
    fun `configureSession falls back to DISABLED when SPATIAL head tracking throws SecurityException`() {
        val session = mockk<Session>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { session.config } returns Config()
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
        } returns PackageManager.PERMISSION_GRANTED
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
        } returns PackageManager.PERMISSION_GRANTED
        every {
            session.configure(match { it.deviceTracking == DeviceTrackingMode.SPATIAL })
        } throws SecurityException("HEAD_TRACKING missing at runtime")
        every {
            session.configure(
                match {
                    it.handTracking == HandTrackingMode.BOTH &&
                        it.deviceTracking == DeviceTrackingMode.DISABLED
                },
            )
        } returns SessionConfigureSuccess()

        val (status, hasHead) = repository.configureSession(session, context)

        assertEquals(HandTrackingStatus.Active, status)
        assertFalse(hasHead)
    }

    @Test
    fun `configureSession enables both hand and spatial head tracking when both permissions granted`() {
        val session = mockk<Session>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        every { session.config } returns Config()
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
        } returns PackageManager.PERMISSION_GRANTED
        every {
            ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
        } returns PackageManager.PERMISSION_GRANTED
        every {
            session.configure(
                match {
                    it.handTracking == HandTrackingMode.BOTH &&
                        it.deviceTracking == DeviceTrackingMode.SPATIAL
                },
            )
        } returns SessionConfigureSuccess()

        val (status, hasHead) = repository.configureSession(session, context)

        assertEquals(HandTrackingStatus.Active, status)
        assertTrue(hasHead)
    }

    @Test
    fun `startTracking in perception-only mode emits frames without touching session scene`() = runTest {
        mockkObject(Hand.Companion)
        mockkStatic("androidx.xr.scenecore.SessionExt")

        val session = mockk<Session>(relaxed = true)
        every { session.config } returns Config()
        every { session.configure(any()) } returns SessionConfigureSuccess()
        every { session.scene } throws NoSuchElementException("No Scene on Service session")

        val leftState = mockk<Hand.State>()
        every { leftState.trackingState } returns TrackingState.TRACKING
        every { leftState.handJoints } returns mapOf(
            HandJointType.THUMB_TIP to Pose(Vector3(-0.08f, -0.18f, -0.40f)),
            HandJointType.INDEX_TIP to Pose(Vector3(-0.10f, -0.12f, -0.42f)),
        )
        val leftHand = mockk<Hand>()
        every { leftHand.state } returns MutableStateFlow(leftState)

        every { Hand.left(session) } returns leftHand
        every { Hand.right(session) } throws IllegalStateException("Right hand unavailable")

        val connection = repository.startTracking(
            session = session,
            context = null,
            enableActivitySpaceTransforms = false,
        )

        assertEquals(HandTrackingStatus.Active, connection.status)
        assertFalse(connection.hasHeadTracking)

        val frame = connection.frames.first { it.left != null }
        assertNotNull(frame.left)
        assertEquals(1234L, frame.timestampMs)
        assertEquals(-0.10f, frame.left!!.fingerTips.getValue(Finger.INDEX).x, 1e-4f)
        verify(exactly = 0) { session.scene }
    }

    @Test
    fun `startTracking transforms fingertips thumbs and head pose into ActivitySpace`() = runTest {
        mockkObject(Hand.Companion)
        mockkObject(ArDevice.Companion)
        mockkStatic("androidx.xr.scenecore.SessionExt")

        val session = mockk<Session>(relaxed = true)
        every { session.config } returns Config()
        every { session.configure(any()) } returns SessionConfigureSuccess()

        val perceptionSpace = mockk<PerceptionSpace>()
        val activitySpace = mockk<ActivitySpace>()
        val scene = mockk<Scene>()
        every { session.scene } returns scene
        every { scene.perceptionSpace } returns perceptionSpace
        every { scene.activitySpace } returns activitySpace

        // Shift +1.0m on Y to prove transformPoseTo was actually applied
        every { perceptionSpace.transformPoseTo(any(), activitySpace) } answers {
            val input = firstArg<Pose>()
            Pose(input.translation + Vector3(0f, 1.0f, 0f), input.rotation)
        }

        val rightState = mockk<Hand.State>()
        every { rightState.trackingState } returns TrackingState.TRACKING
        every { rightState.handJoints } returns mapOf(
            HandJointType.THUMB_TIP to Pose(Vector3(0.08f, -0.20f, -0.40f)),
            HandJointType.INDEX_TIP to Pose(Vector3(0.10f, -0.10f, -0.40f)),
        )
        val rightHand = mockk<Hand>()
        every { rightHand.state } returns MutableStateFlow(rightState)

        val deviceState = mockk<ArDevice.State>()
        every { deviceState.trackingState } returns TrackingState.TRACKING
        every { deviceState.devicePose } returns Pose(Vector3(0f, 0.2f, 0f))
        val arDevice = mockk<ArDevice>()
        every { arDevice.state } returns MutableStateFlow(deviceState)

        every { Hand.left(session) } throws IllegalStateException("Left hand unavailable")
        every { Hand.right(session) } returns rightHand
        every { ArDevice.getInstance(session) } returns arDevice

        val connection = repository.startTracking(
            session = session,
            context = null,
            enableActivitySpaceTransforms = true,
        )

        assertEquals(HandTrackingStatus.Active, connection.status)
        assertTrue(connection.hasHeadTracking)

        val (handsFrame, spatialFrame) = connection.combinedFrames.first { it.second.rightTracking }
        assertNotNull(handsFrame.right)
        assertTrue(spatialFrame.rightTracking)
        assertFalse(spatialFrame.leftTracking)

        val rightIndexActivity = spatialFrame.fingerTipsInActivity[FingerSlot(HandSide.RIGHT, Finger.INDEX)]
        assertNotNull(rightIndexActivity)
        assertEquals(0.90f, rightIndexActivity!!.translation.y, 1e-4f)
        assertEquals(0.80f, spatialFrame.rightThumbInActivity!!.translation.y, 1e-4f)
        assertEquals(1.20f, spatialFrame.headPoseInActivity!!.translation.y, 1e-4f)
    }

    @Test
    fun `startTracking reports stream errors via onStreamError instead of swallowing`() = runTest {
        mockkObject(Hand.Companion)

        val session = mockk<Session>(relaxed = true)
        every { session.config } returns Config()
        every { session.configure(any()) } returns SessionConfigureSuccess()

        val failingFlow = flow<Hand.State> {
            throw IllegalStateException("OpenXR session lost")
        }
        val failingStateFlow = mockk<StateFlow<Hand.State>>()
        coEvery { failingStateFlow.collect(any()) } coAnswers {
            failingFlow.collect(firstArg())
            error("unreachable")
        }

        val leftHand = mockk<Hand>()
        every { leftHand.state } returns failingStateFlow
        every { Hand.left(session) } returns leftHand
        every { Hand.right(session) } throws IllegalStateException("Right hand unavailable")

        var capturedError: String? = null
        val connection = repository.startTracking(
            session = session,
            context = null,
            enableActivitySpaceTransforms = false,
            onStreamError = { capturedError = it },
        )

        connection.frames.toList()
        assertEquals("OpenXR session lost", capturedError)
    }
}
