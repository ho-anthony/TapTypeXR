package com.xrkeyboard.xr

import android.content.Context
import androidx.xr.runtime.Session
import androidx.xr.runtime.math.FloatSize2d
import androidx.xr.runtime.math.IntSize2d
import androidx.xr.runtime.math.Pose
import androidx.xr.scenecore.ActivitySpace
import androidx.xr.scenecore.PanelEntity
import androidx.xr.scenecore.Scene
import androidx.xr.scenecore.SpatialCapability
import androidx.xr.scenecore.SpatialEnvironment
import androidx.xr.scenecore.SpatialPointerComponent
import androidx.xr.scenecore.SpatialPointerIcon
import androidx.xr.scenecore.scene
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SpatialFingerBadgeOverlayTest {

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `attach creates 9 supersampled IntSize2d panels scaled to meters and attaches pointer component before NONE`() {
        mockkObject(PanelEntity.Companion)
        mockkObject(SpatialPointerComponent.Companion)
        mockkStatic("androidx.xr.scenecore.SessionExt")

        val session = mockk<Session>(relaxed = true)
        val context = mockk<Context>(relaxed = true)
        val scene = mockk<Scene>(relaxed = true)
        val activitySpace = mockk<ActivitySpace>(relaxed = true)
        val spatialEnv = mockk<SpatialEnvironment>(relaxed = true)

        every { session.scene } returns scene
        every { scene.activitySpace } returns activitySpace
        every { scene.spatialEnvironment } returns spatialEnv
        every { scene.spatialCapabilities } returns setOf(SpatialCapability.PASSTHROUGH_CONTROL)

        val createdEntities = mutableListOf<PanelEntity>()
        val createdPointerComponents = mutableListOf<SpatialPointerComponent>()
        val createdPixelSizes = mutableListOf<IntSize2d>()

        every {
            PanelEntity.create(
                session,
                any(),
                any<IntSize2d>(),
                any(),
                Pose.Identity,
                activitySpace,
            )
        } answers {
            val pixelSize = arg<IntSize2d>(2)
            createdPixelSizes += pixelSize
            val panel = mockk<PanelEntity>(relaxed = true)
            // Simulate SceneCore defaultPixelsPerMeter = 1152f
            every { panel.size } returns FloatSize2d(pixelSize.width / 1152f, pixelSize.height / 1152f)
            every { panel.addComponent(any()) } returns true
            createdEntities += panel
            panel
        }

        every { SpatialPointerComponent.create(session) } answers {
            val comp = mockk<SpatialPointerComponent>(relaxed = true)
            createdPointerComponents += comp
            comp
        }

        val overlay = SpatialFingerBadgeOverlay(session, context)
        overlay.attach()

        // 8 finger badges + 1 thumb completion pill
        assertEquals(9, createdEntities.size)
        assertEquals(9, createdPointerComponents.size)
        assertEquals(FingerBadgePoseMath.THUMB_PILL_PIXEL_SIZE, createdPixelSizes.last())

        // Passthrough enabled
        verify(exactly = 1) { spatialEnv.preferredPassthroughOpacity = 1f }

        // Every panel MUST attach SpatialPointerComponent BEFORE setting SpatialPointerIcon.NONE
        // and MUST be scaled down from supersampled pixel texture to exact physical meters.
        for (i in createdEntities.indices) {
            val entity = createdEntities[i]
            val comp = createdPointerComponents[i]
            verifyOrder {
                entity.setScale(match<Float> { it > 0f && it < 0.5f })
                entity.cornerRadius = 0f
                entity.addComponent(comp)
                comp.spatialPointerIcon = SpatialPointerIcon.NONE
                entity.setEnabled(false)
            }
        }

        overlay.dispose()
        for (entity in createdEntities) {
            verify(exactly = 1) { entity.dispose() }
        }
    }
}
