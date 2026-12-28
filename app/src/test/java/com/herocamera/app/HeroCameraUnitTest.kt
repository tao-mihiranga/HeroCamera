package com.herocamera.app

import com.herocamera.app.ai.NightHdrMerger
import com.herocamera.app.ai.SceneDetector
import com.herocamera.app.camera.PhotographicStyle
import com.herocamera.app.domain.FrameStats
import com.herocamera.app.domain.SceneType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeroCameraUnitTest {

    @Test
    fun photographicStyles_includeRequirediPhoneStyles() {
        val labels = PhotographicStyle.entries.map { it.label }
        val required = listOf(
            "Vivid", "Vivid Warm", "Vivid Cool", "Rich Contrast", "Vibrant",
            "Warm Golden", "Cool Crisp", "Dramatic", "Dramatic Warm", "Dramatic Cool",
            "Mono", "Silvertone", "Noir", "Cinematic Film", "Vintage"
        )
        for (label in required) {
            assertTrue("Missing style $label", labels.contains(label))
        }
        assertEquals("Styles must be unique", labels.size, labels.toSet().size)
    }

    @Test
    fun monoStyles_areGenuinelyMonochrome() {
        assertEquals(1f, PhotographicStyle.MONO.params.monoMix, 0.001f)
        assertEquals(1f, PhotographicStyle.NOIR.params.monoMix, 0.001f)
        assertEquals(1f, PhotographicStyle.SILVERTONE.params.monoMix, 0.001f)
        assertTrue(PhotographicStyle.NOIR.params.contrast > PhotographicStyle.MONO.params.contrast)
    }

    @Test
    fun hdrWeight_peaksAtMidGrey() {
        val mid = NightHdrMerger.hdrWeight(0.5f)
        val dark = NightHdrMerger.hdrWeight(0.05f)
        val bright = NightHdrMerger.hdrWeight(0.95f)
        assertTrue(mid > dark)
        assertTrue(mid > bright)
        assertTrue(mid <= 1.0)
    }

    @Test
    fun sceneDetector_identifiesNightFromStats() {
        val stats = FrameStats(meanLuminance = 0.08f, shadowPercent = 0.9f)
        val result = SceneDetector.fromStats(stats, faceDetected = false)
        assertEquals(SceneType.NIGHT, result.type)
    }

    @Test
    fun sceneDetector_identifiesFoodFromWarmSaturatedStats() {
        val stats = FrameStats(
            meanLuminance = 0.5f,
            saturationApprox = 0.55f,
            warmRatio = 0.45f,
            skinRatio = 0.02f
        )
        val result = SceneDetector.fromStats(stats, faceDetected = false)
        assertEquals(SceneType.FOOD, result.type)
    }

    @Test
    fun sceneDetector_faceWinsOverOtherSignals() {
        val stats = FrameStats(meanLuminance = 0.1f, skinRatio = 0.4f)
        assertEquals(SceneType.PORTRAIT, SceneDetector.fromStats(stats, faceDetected = true).type)
    }
}
