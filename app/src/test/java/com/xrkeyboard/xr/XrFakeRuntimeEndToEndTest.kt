package com.xrkeyboard.xr

import android.content.Context
import android.content.pm.PackageManager
import android.view.inputmethod.InputConnection
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.xr.arcore.PerceptionStateExtender
import androidx.xr.arcore.runtime.HandJointType as RuntimeHandJointType
import androidx.xr.arcore.runtime.TrackingState as RuntimeTrackingState
import androidx.xr.arcore.testing.FakePerceptionManager
import androidx.xr.arcore.testing.FakePerceptionRuntime
import androidx.xr.arcore.testing.FakeRuntimeHand
import androidx.xr.runtime.DeviceTrackingMode
import androidx.xr.runtime.HandTrackingMode
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import androidx.xr.scenecore.Scene
import androidx.xr.scenecore.testing.FakeSceneRuntime
import com.xrkeyboard.domain.gesture.PinchGestureStateMachine
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import com.xrkeyboard.domain.model.KeyAction
import com.xrkeyboard.domain.prediction.TrieBigramEngine
import com.xrkeyboard.ime.ImeKeyActionHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.FloatBuffer
import java.util.concurrent.Executor

/**
 * End-to-end integration tests running against the REAL Jetpack XR runtime classes:
 * - [androidx.xr.runtime.Session]
 * - [androidx.xr.arcore.PerceptionStateExtender]
 * - [androidx.xr.arcore.testing.FakePerceptionRuntime] + [FakePerceptionManager] + [FakeRuntimeHand]
 * - [androidx.xr.scenecore.Scene] + [androidx.xr.scenecore.testing.FakeSceneRuntime]
 *
 * Verifies real XR joint-buffer decoding, permission fallback, direct pinch-to-type without pointing,
 * thumb-to-thumb word completion, index flick-down Space/Backspace, and 3D fingertip badge placement.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class XrFakeRuntimeEndToEndTest {

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle
            get() = registry

        fun moveToResumed() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun destroy() {
            if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            }
        }
    }

    private data class FakeXrHarness(
        val session: Session,
        val perceptionRuntime: FakePerceptionRuntime,
        val perceptionManager: FakePerceptionManager,
        val leftHand: FakeRuntimeHand,
        val rightHand: FakeRuntimeHand,
        val sceneRuntime: FakeSceneRuntime,
        val lifecycleOwner: TestLifecycleOwner,
        val sessionScope: CoroutineScope,
    ) {
        suspend fun pumpFrame(advanceScheduler: () -> Unit) {
            advanceScheduler()
            perceptionRuntime.allowOneMoreCallToUpdate()
            advanceScheduler()
        }

        fun close() {
            lifecycleOwner.destroy()
            sessionScope.cancel()
        }
    }

    private var clockMs = 1_000L

    @BeforeEach
    fun setUp() {
        clockMs = 1_000L
        mockkStatic(ContextCompat::class)
        mockkStatic(android.graphics.Bitmap::class)
        val fakeBitmap = mockk<android.graphics.Bitmap>(relaxed = true).apply {
            every { config } returns android.graphics.Bitmap.Config.ARGB_8888
            every { width } returns 1
            every { height } returns 1
        }
        every {
            android.graphics.Bitmap.createBitmap(any<Int>(), any<Int>(), any())
        } returns fakeBitmap
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    private fun createHarness(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        includeScene: Boolean = true,
    ): FakeXrHarness {
        val context = mockk<Context>(relaxed = true)
        val perceptionManager = FakePerceptionManager()
        val perceptionRuntime = FakePerceptionRuntime(perceptionManager)
        val directExecutor = Executor { it.run() }
        val sceneRuntime = FakeSceneRuntime(directExecutor)
        val lifecycleOwner = TestLifecycleOwner()
        val sessionScope = CoroutineScope(SupervisorJob() + dispatcher)

        val connectors = if (includeScene) listOf(Scene()) else emptyList()
        val runtimes = if (includeScene) {
            listOf(perceptionRuntime, sceneRuntime)
        } else {
            listOf(perceptionRuntime)
        }

        val session = Session(
            context = context,
            stateExtenders = listOf(PerceptionStateExtender()),
            sessionConnectors = connectors,
            runtimes = runtimes,
            coroutineScope = sessionScope,
            lifecycleOwner = lifecycleOwner,
        )

        perceptionRuntime.initialize()
        val lifecycleObserver = session.javaClass
            .getMethod("getLifecycleObserver\$runtime")
            .invoke(session) as androidx.lifecycle.LifecycleEventObserver
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        lifecycleOwner.moveToResumed()

        val leftHand = perceptionManager.leftHand as FakeRuntimeHand
        val rightHand = perceptionManager.rightHand as FakeRuntimeHand

        return FakeXrHarness(
            session = session,
            perceptionRuntime = perceptionRuntime,
            perceptionManager = perceptionManager,
            leftHand = leftHand,
            rightHand = rightHand,
            sceneRuntime = sceneRuntime,
            lifecycleOwner = lifecycleOwner,
            sessionScope = sessionScope,
        )
    }

    private fun buildHandJointsBuffer(overrides: Map<RuntimeHandJointType, Vector3>): FloatBuffer {
        val entries = RuntimeHandJointType.entries
        val buf = FloatBuffer.allocate(entries.size * 7)
        for (joint in entries) {
            val pos = overrides[joint] ?: Vector3.Zero
            // Quaternion (x, y, z, w) = Identity (0, 0, 0, 1)
            buf.put(0f)
            buf.put(0f)
            buf.put(0f)
            buf.put(1f)
            // Translation (x, y, z)
            buf.put(pos.x)
            buf.put(pos.y)
            buf.put(pos.z)
        }
        buf.rewind()
        return buf
    }

    private fun neutralLeftHandJoints(
        thumbTip: Vector3 = Vector3(-0.08f, -0.18f, -0.40f),
        indexTip: Vector3 = Vector3(-0.10f, -0.10f, -0.40f),
        middleTip: Vector3 = Vector3(-0.14f, -0.09f, -0.40f),
        ringTip: Vector3 = Vector3(-0.18f, -0.10f, -0.40f),
        pinkyTip: Vector3 = Vector3(-0.22f, -0.12f, -0.40f),
    ): FloatBuffer = buildHandJointsBuffer(
        mapOf(
            RuntimeHandJointType.HAND_JOINT_TYPE_THUMB_TIP to thumbTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_INDEX_TIP to indexTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_MIDDLE_TIP to middleTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_RING_TIP to ringTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_LITTLE_TIP to pinkyTip,
        ),
    )

    private fun neutralRightHandJoints(
        thumbTip: Vector3 = Vector3(0.08f, -0.18f, -0.40f),
        indexTip: Vector3 = Vector3(0.10f, -0.10f, -0.40f),
        middleTip: Vector3 = Vector3(0.14f, -0.09f, -0.40f),
        ringTip: Vector3 = Vector3(0.18f, -0.10f, -0.40f),
        pinkyTip: Vector3 = Vector3(0.22f, -0.12f, -0.40f),
    ): FloatBuffer = buildHandJointsBuffer(
        mapOf(
            RuntimeHandJointType.HAND_JOINT_TYPE_THUMB_TIP to thumbTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_INDEX_TIP to indexTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_MIDDLE_TIP to middleTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_RING_TIP to ringTip,
            RuntimeHandJointType.HAND_JOINT_TYPE_LITTLE_TIP to pinkyTip,
        ),
    )

    private fun fakeInputConnection(buffer: StringBuilder): InputConnection {
        val ic = mockk<InputConnection>(relaxed = true)
        every { ic.commitText(any(), any()) } answers {
            buffer.append(firstArg<CharSequence>())
            true
        }
        every { ic.deleteSurroundingText(any(), any()) } answers {
            val before = firstArg<Int>()
            val drop = before.coerceAtMost(buffer.length)
            if (drop > 0) buffer.delete(buffer.length - drop, buffer.length)
            true
        }
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            val count = firstArg<Int>()
            val start = (buffer.length - count).coerceAtLeast(0)
            buffer.substring(start)
        }
        return ic
    }

    @Test
    fun `real Jetpack XR Session activates HandTrackingMode BOTH even when HEAD_TRACKING is denied`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher, includeScene = true)
        try {
            val context = mockk<Context>(relaxed = true)
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
            } returns PackageManager.PERMISSION_GRANTED
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
            } returns PackageManager.PERMISSION_DENIED

            val repository = HandTrackingRepository(clockMs = { clockMs })
            val connection = repository.startTracking(
                session = harness.session,
                context = context,
                enableActivitySpaceTransforms = true,
            )

            assertEquals(HandTrackingStatus.Active, connection.status)
            assertFalse(connection.hasHeadTracking)
            assertEquals(HandTrackingMode.BOTH, harness.session.config.handTracking)
            assertEquals(DeviceTrackingMode.DISABLED, harness.session.config.deviceTracking)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `end-to-end real FakeRuntimeHand pinch types #1 predicted letter and thumb-tap completes topWord without UI clicks`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher, includeScene = false)
        try {
            val context = mockk<Context>(relaxed = true)
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
            } returns PackageManager.PERMISSION_GRANTED
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
            } returns PackageManager.PERMISSION_DENIED

            val repository = HandTrackingRepository(clockMs = { clockMs })
            val connection = repository.startTracking(
                session = harness.session,
                context = context,
                enableActivitySpaceTransforms = false,
            )
            assertEquals(HandTrackingStatus.Active, connection.status)

            val engine = TrieBigramEngine.defaultFallback()
            val actionHandler = ImeKeyActionHandler(engine)
            val gestureSm = PinchGestureStateMachine()
            val committed = StringBuilder()
            val ic = fakeInputConnection(committed)

            val rightIndexSlot = FingerSlot(HandSide.RIGHT, Finger.INDEX)
            val expectedFirstChar = actionHandler.predictionState.fingerLetters.getValue(rightIndexSlot)

            suspend fun emitHandPoses(leftBuf: FloatBuffer, rightBuf: FloatBuffer, stepMs: Long): KeyAction? {
                clockMs += stepMs
                harness.leftHand.trackingState = RuntimeTrackingState.TRACKING
                harness.leftHand.handJointsBuffer = leftBuf
                harness.rightHand.trackingState = RuntimeTrackingState.TRACKING
                harness.rightHand.handJointsBuffer = rightBuf
                harness.pumpFrame { advanceUntilIdle() }
                val frame = connection.frames.first { it.left != null && it.right != null }
                val action = gestureSm.processFrame(frame, actionHandler.predictionState.fingerLetters)
                if (action != null) {
                    actionHandler.handleAction(action, ic)
                }
                return action
            }

            // 1. Neutral open hands
            emitHandPoses(neutralLeftHandJoints(), neutralRightHandJoints(), 20L)
            assertEquals("", committed.toString())

            // 2. Pinch right index finger to right thumb (1.2 cm separation) and hold past debounce (25ms)
            val rightThumb = Vector3(0.08f, -0.18f, -0.40f)
            val rightIndexPinch = Vector3(0.08f, -0.168f, -0.40f) // 1.2 cm from thumb
            emitHandPoses(neutralLeftHandJoints(), neutralRightHandJoints(thumbTip = rightThumb, indexTip = rightIndexPinch), 16L)
            emitHandPoses(neutralLeftHandJoints(), neutralRightHandJoints(thumbTip = rightThumb, indexTip = rightIndexPinch), 32L)
            assertEquals(rightIndexSlot, gestureSm.uiState.activePinch)

            // 3. Release right index pinch -> commits #1 predicted letter directly via InputConnection
            val pinchAction = emitHandPoses(neutralLeftHandJoints(), neutralRightHandJoints(), 32L)
            assertEquals(KeyAction.CharInput(expectedFirstChar), pinchAction)
            assertEquals(expectedFirstChar.toString(), committed.toString())

            // 4. Touch both thumbs together (1.2 cm apart) -> hold past debounce -> release -> completes topWord!
            val expectedTopWord = actionHandler.predictionState.topWord
            assertNotNull(expectedTopWord, "Prediction engine should suggest a topWord after first letter")
            val leftThumbTouch = Vector3(-0.006f, -0.18f, -0.40f)
            val rightThumbTouch = Vector3(0.006f, -0.18f, -0.40f) // 1.2 cm between thumbs
            emitHandPoses(
                neutralLeftHandJoints(thumbTip = leftThumbTouch),
                neutralRightHandJoints(thumbTip = rightThumbTouch),
                20L,
            )
            emitHandPoses(
                neutralLeftHandJoints(thumbTip = leftThumbTouch),
                neutralRightHandJoints(thumbTip = rightThumbTouch),
                35L,
            )
            assertTrue(gestureSm.uiState.thumbsTouching)

            val completeAction = emitHandPoses(neutralLeftHandJoints(), neutralRightHandJoints(), 32L)
            assertEquals(KeyAction.CompleteWord, completeAction)
            assertEquals("$expectedTopWord ", committed.toString())
        } finally {
            harness.close()
        }
    }

    @Test
    fun `end-to-end real FakeRuntimeHand index flick-down emits Space on right hand and Backspace on left hand`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher, includeScene = false)
        try {
            val repository = HandTrackingRepository(clockMs = { clockMs })
            val connection = repository.startTracking(
                session = harness.session,
                context = null,
                enableActivitySpaceTransforms = false,
            )
            val engine = TrieBigramEngine.defaultFallback()
            val gestureSm = PinchGestureStateMachine()
            val letters = engine.predict(prefix = "").fingerLetters

            suspend fun step(leftBuf: FloatBuffer, rightBuf: FloatBuffer, dtMs: Long): KeyAction? {
                clockMs += dtMs
                harness.leftHand.trackingState = RuntimeTrackingState.TRACKING
                harness.leftHand.handJointsBuffer = leftBuf
                harness.rightHand.trackingState = RuntimeTrackingState.TRACKING
                harness.rightHand.handJointsBuffer = rightBuf
                harness.pumpFrame { advanceUntilIdle() }
                val frame = connection.frames.first { it.left != null && it.right != null }
                return gestureSm.processFrame(frame, letters)
            }

            // Neutral start
            step(neutralLeftHandJoints(), neutralRightHandJoints(), 20L)

            // Right index pinch + 6 cm downward flick along gravity-up -> Space
            val rThumbStart = Vector3(0.08f, -0.18f, -0.40f)
            val rIndexStart = Vector3(0.08f, -0.168f, -0.40f)
            step(neutralLeftHandJoints(), neutralRightHandJoints(thumbTip = rThumbStart, indexTip = rIndexStart), 16L)
            step(neutralLeftHandJoints(), neutralRightHandJoints(thumbTip = rThumbStart, indexTip = rIndexStart), 32L)

            val rThumbDown = Vector3(0.08f, -0.245f, -0.40f)
            val rIndexDown = Vector3(0.08f, -0.233f, -0.40f) // -6.5 cm downward
            val spaceAction = step(neutralLeftHandJoints(), neutralRightHandJoints(thumbTip = rThumbDown, indexTip = rIndexDown), 32L)
            assertEquals(KeyAction.Space, spaceAction)

            // Release right hand back to neutral
            step(neutralLeftHandJoints(), neutralRightHandJoints(), 32L)

            // Left index pinch + 6.5 cm downward flick -> Backspace
            val lThumbStart = Vector3(-0.08f, -0.18f, -0.40f)
            val lIndexStart = Vector3(-0.08f, -0.168f, -0.40f)
            step(neutralLeftHandJoints(thumbTip = lThumbStart, indexTip = lIndexStart), neutralRightHandJoints(), 16L)
            step(neutralLeftHandJoints(thumbTip = lThumbStart, indexTip = lIndexStart), neutralRightHandJoints(), 32L)

            val lThumbDown = Vector3(-0.08f, -0.245f, -0.40f)
            val lIndexDown = Vector3(-0.08f, -0.233f, -0.40f)
            val backspaceAction = step(neutralLeftHandJoints(thumbTip = lThumbDown, indexTip = lIndexDown), neutralRightHandJoints(), 32L)
            assertEquals(KeyAction.Backspace, backspaceAction)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `end-to-end 8 finger badges float +0_032m above tracked fingertips and billboard toward head pose in SceneCore`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = createHarness(dispatcher, includeScene = true)
        try {
            val context = mockk<Context>(relaxed = true)
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HAND_TRACKING)
            } returns PackageManager.PERMISSION_GRANTED
            every {
                ContextCompat.checkSelfPermission(context, HandTrackingRepository.PERMISSION_HEAD_TRACKING)
            } returns PackageManager.PERMISSION_GRANTED

            val repository = HandTrackingRepository(clockMs = { clockMs })
            val connection = repository.startTracking(
                session = harness.session,
                context = context,
                enableActivitySpaceTransforms = true,
            )
            assertEquals(HandTrackingStatus.Active, connection.status)
            assertTrue(connection.hasHeadTracking)
            assertEquals(DeviceTrackingMode.SPATIAL, harness.session.config.deviceTracking)

            // Feed real 3D poses for all 8 fingertips, both thumbs, and head pose into FakePerceptionManager
            harness.leftHand.trackingState = RuntimeTrackingState.TRACKING
            harness.leftHand.handJointsBuffer = neutralLeftHandJoints()
            harness.rightHand.trackingState = RuntimeTrackingState.TRACKING
            harness.rightHand.handJointsBuffer = neutralRightHandJoints()
            harness.perceptionManager.arDevice.trackingState = RuntimeTrackingState.TRACKING
            harness.perceptionManager.arDevice.devicePose = Pose(Vector3(0f, 0.15f, 0.10f), Quaternion.Identity)

            harness.pumpFrame { advanceUntilIdle() }

            val (_, spatialFrame) = connection.combinedFrames.first {
                it.second.leftTracking && it.second.rightTracking && it.second.headPoseInActivity != null
            }

            assertEquals(8, spatialFrame.fingerTipsInActivity.size)
            assertNotNull(spatialFrame.leftThumbInActivity)
            assertNotNull(spatialFrame.rightThumbInActivity)
            val headPos = spatialFrame.headPoseInActivity!!.translation

            // Verify every finger badge floats exactly +0.032m above its fingertip and billboards toward head
            val targetPositions = FingerBadgePoseMath.computeBadgeTargetPositions(spatialFrame.fingerTipsInActivity)
            assertEquals(8, targetPositions.size)

            for ((slot, tipPose) in spatialFrame.fingerTipsInActivity) {
                val badgePos = targetPositions.getValue(slot)
                assertEquals(
                    tipPose.translation.y + FingerBadgePoseMath.FINGER_VERTICAL_OFFSET_M,
                    badgePos.y,
                    1e-4f,
                    "Badge for $slot must float +0.032m above fingertip",
                )

                val badgePose = FingerBadgePoseMath.computeBadgePose(
                    targetPosition = badgePos,
                    previousPosition = null,
                    headPosition = headPos,
                )
                // PanelEntity front face is local +Z (Vector3.Backward = (0, 0, 1))
                val frontNormal = (badgePose.rotation * Vector3.Backward).toNormalized()
                val expectedToHead = (headPos - badgePose.translation).toNormalized()
                assertTrue(
                    frontNormal.dot(expectedToHead) > 0.999f,
                    "Badge for $slot front face (+Z) must billboard directly toward user head",
                )
            }

            // Verify thumb completion pill floats +0.028m above midpoint between both thumbs
            val thumbPillPos = FingerBadgePoseMath.computeThumbPillPosition(
                spatialFrame.leftThumbInActivity!!,
                spatialFrame.rightThumbInActivity!!,
            )
            val expectedMidpoint = Vector3.lerp(
                spatialFrame.leftThumbInActivity!!.translation,
                spatialFrame.rightThumbInActivity!!.translation,
                0.5f,
            )
            assertEquals(expectedMidpoint.x, thumbPillPos.x, 1e-4f)
            assertEquals(
                expectedMidpoint.y + FingerBadgePoseMath.THUMB_PILL_VERTICAL_OFFSET_M,
                thumbPillPos.y,
                1e-4f,
            )
            assertEquals(expectedMidpoint.z, thumbPillPos.z, 1e-4f)
        } finally {
            harness.close()
        }
    }
}
