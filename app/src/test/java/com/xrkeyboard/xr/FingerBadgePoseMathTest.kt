package com.xrkeyboard.xr

import androidx.xr.runtime.math.Pose
import androidx.xr.runtime.math.Quaternion
import androidx.xr.runtime.math.Vector3
import com.xrkeyboard.domain.model.Finger
import com.xrkeyboard.domain.model.FingerSlot
import com.xrkeyboard.domain.model.HandSide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FingerBadgePoseMathTest {

    @Test
    fun `single badge position is offset 3_2 cm above fingertip along world up`() {
        val tip = Pose(translation = Vector3(0.12f, -0.15f, -0.42f), rotation = Quaternion.Identity)

        val badgePos = FingerBadgePoseMath.computeSingleBadgePosition(tip)

        assertEquals(0.12f, badgePos.x, EPSILON)
        assertEquals(-0.15f + FingerBadgePoseMath.FINGER_VERTICAL_OFFSET_M, badgePos.y, EPSILON)
        assertEquals(-0.42f, badgePos.z, EPSILON)
    }

    @Test
    fun `well-spaced fingers keep exact vertical offset without lateral displacement`() {
        val tips = mapOf(
            FingerSlot(HandSide.RIGHT, Finger.INDEX) to Pose(Vector3(0.10f, -0.12f, -0.40f)),
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to Pose(Vector3(0.15f, -0.10f, -0.40f)),
            FingerSlot(HandSide.RIGHT, Finger.RING) to Pose(Vector3(0.20f, -0.11f, -0.40f)),
            FingerSlot(HandSide.RIGHT, Finger.PINKY) to Pose(Vector3(0.25f, -0.14f, -0.40f)),
        )

        val positions = FingerBadgePoseMath.computeBadgeTargetPositions(tips)

        for ((slot, pose) in tips) {
            val expected = pose.translation + Vector3.Up * FingerBadgePoseMath.FINGER_VERTICAL_OFFSET_M
            val actual = positions.getValue(slot)
            assertEquals(expected.x, actual.x, EPSILON)
            assertEquals(expected.y, actual.y, EPSILON)
            assertEquals(expected.z, actual.z, EPSILON)
        }
    }

    @Test
    fun `closely clustered adjacent fingers receive capped lateral separation`() {
        val indexTip = Pose(Vector3(0.100f, -0.120f, -0.400f))
        val middleTip = Pose(Vector3(0.110f, -0.120f, -0.400f)) // only 1.0 cm apart
        val tips = mapOf(
            FingerSlot(HandSide.RIGHT, Finger.INDEX) to indexTip,
            FingerSlot(HandSide.RIGHT, Finger.MIDDLE) to middleTip,
        )

        val positions = FingerBadgePoseMath.computeBadgeTargetPositions(tips)
        val indexPos = positions.getValue(FingerSlot(HandSide.RIGHT, Finger.INDEX))
        val middlePos = positions.getValue(FingerSlot(HandSide.RIGHT, Finger.MIDDLE))

        val separatedDist = Vector3.distance(indexPos, middlePos)
        assertTrue(separatedDist > 0.025f, "Expected close fingers to spread apart, got $separatedDist")
        assertTrue(indexPos.x < indexTip.translation.x, "Index should nudge left")
        assertTrue(middlePos.x > middleTip.translation.x, "Middle should nudge right")

        val indexBase = FingerBadgePoseMath.computeSingleBadgePosition(indexTip)
        val middleBase = FingerBadgePoseMath.computeSingleBadgePosition(middleTip)
        assertTrue(
            Vector3.distance(indexPos, indexBase) <= FingerBadgePoseMath.MAX_LATERAL_SPREAD_M + EPSILON,
            "Lateral offset must remain capped",
        )
        assertTrue(
            Vector3.distance(middlePos, middleBase) <= FingerBadgePoseMath.MAX_LATERAL_SPREAD_M + EPSILON,
            "Lateral offset must remain capped",
        )
    }

    @Test
    fun `billboard rotation points panel front +Z directly toward head position`() {
        val badgePos = Vector3(0.18f, -0.20f, -0.45f)
        val headPos = Vector3(0.02f, 0.10f, 0.05f)

        val rot = FingerBadgePoseMath.computeBillboardRotation(badgePos, headPos)
        val panelFront = (rot * Vector3(0f, 0f, 1f)).toNormalized()
        val expectedDir = (headPos - badgePos).toNormalized()

        val alignment = panelFront.dot(expectedDir)
        assertTrue(alignment > 0.999f, "Expected panel +Z to face head, dot=$alignment")
    }

    @Test
    fun `billboard rotation falls back cleanly to +Z when head position is null or degenerate`() {
        val badgePos = Vector3(0.10f, -0.15f, -0.40f)

        val nullHeadRot = FingerBadgePoseMath.computeBillboardRotation(badgePos, headPosition = null)
        val frontNull = (nullHeadRot * Vector3(0f, 0f, 1f)).toNormalized()
        assertEquals(0f, frontNull.x, EPSILON)
        assertEquals(0f, frontNull.y, EPSILON)
        assertEquals(1f, frontNull.z, EPSILON)

        val straightAboveRot = FingerBadgePoseMath.computeBillboardRotation(
            badgePos,
            headPosition = badgePos + Vector3(0f, 0.40f, 0f),
        )
        assertFalse(straightAboveRot.x.isNaN())
        assertFalse(straightAboveRot.y.isNaN())
        assertFalse(straightAboveRot.z.isNaN())
        assertFalse(straightAboveRot.w.isNaN())
    }

    @Test
    fun `thumb pill position sits at midpoint of both thumbs plus 2_8 cm up`() {
        val leftThumb = Pose(Vector3(-0.08f, -0.20f, -0.38f))
        val rightThumb = Pose(Vector3(0.06f, -0.18f, -0.42f))

        val pillPos = FingerBadgePoseMath.computeThumbPillPosition(leftThumb, rightThumb)

        assertEquals(-0.01f, pillPos.x, EPSILON)
        assertEquals(-0.19f + FingerBadgePoseMath.THUMB_PILL_VERTICAL_OFFSET_M, pillPos.y, EPSILON)
        assertEquals(-0.40f, pillPos.z, EPSILON)
    }

    @Test
    fun `smoothPosition applies low-pass alpha and snaps on initial or teleport jumps`() {
        val target = Vector3(0.20f, 0.10f, -0.40f)

        // Initial appearance snaps directly
        val initial = FingerBadgePoseMath.smoothPosition(previous = null, target = target)
        assertEquals(target.x, initial.x, EPSILON)
        assertEquals(target.y, initial.y, EPSILON)
        assertEquals(target.z, initial.z, EPSILON)

        // Small step interpolates with alpha = 0.48
        val previous = Vector3(0.10f, 0.10f, -0.40f)
        val smoothed = FingerBadgePoseMath.smoothPosition(previous = previous, target = target)
        assertEquals(0.10f + 0.10f * FingerBadgePoseMath.DEFAULT_SMOOTHING_ALPHA, smoothed.x, EPSILON)

        // Large jump (> 25 cm) snaps immediately rather than dragging across space
        val farPrevious = Vector3(-0.50f, 0.10f, -0.40f)
        val snapped = FingerBadgePoseMath.smoothPosition(previous = farPrevious, target = target)
        assertEquals(target.x, snapped.x, EPSILON)
    }

    @Test
    fun `progressive center-out badge sizes scale down from index to pinky`() {
        val index = FingerBadgePoseMath.badgeDimensionsMeters(Finger.INDEX)
        val middle = FingerBadgePoseMath.badgeDimensionsMeters(Finger.MIDDLE)
        val ring = FingerBadgePoseMath.badgeDimensionsMeters(Finger.RING)
        val pinky = FingerBadgePoseMath.badgeDimensionsMeters(Finger.PINKY)

        assertTrue(index.width > middle.width && middle.width > ring.width && ring.width > pinky.width)
        assertTrue(index.height > middle.height && middle.height > ring.height && ring.height > pinky.height)
    }

    @Test
    fun `supersampled pixel dimensions preserve physical aspect ratios and scale to exact meters`() {
        for (finger in Finger.entries) {
            val meters = FingerBadgePoseMath.badgeDimensionsMeters(finger)
            val pixels = FingerBadgePoseMath.badgePixelSize(finger)

            assertTrue(pixels.width >= 170, "Expected crisp >=170px width for $finger, got ${pixels.width}")
            val meterAspect = meters.width / meters.height
            val pixelAspect = pixels.width.toFloat() / pixels.height.toFloat()
            assertEquals(meterAspect, pixelAspect, 0.01f)

            // Typical SceneCore defaultPixelsPerMeter (~1152 px/m)
            val naturalWidthM = pixels.width / 1152f
            val scale = FingerBadgePoseMath.computePanelScale(meters.width, naturalWidthM)
            assertEquals(meters.width, naturalWidthM * scale, EPSILON)
        }

        val thumbMeterAspect =
            FingerBadgePoseMath.THUMB_PILL_DIMENSIONS_M.width / FingerBadgePoseMath.THUMB_PILL_DIMENSIONS_M.height
        val thumbPixelAspect =
            FingerBadgePoseMath.THUMB_PILL_PIXEL_SIZE.width.toFloat() /
                FingerBadgePoseMath.THUMB_PILL_PIXEL_SIZE.height.toFloat()
        assertEquals(thumbMeterAspect, thumbPixelAspect, 0.01f)
        assertEquals(1f, FingerBadgePoseMath.computePanelScale(0.038f, 0f), EPSILON)
    }

    companion object {
        private const val EPSILON = 1e-4f
    }
}
