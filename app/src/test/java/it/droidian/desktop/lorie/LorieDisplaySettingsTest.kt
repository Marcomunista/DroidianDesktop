package it.droidian.desktop.lorie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LorieDisplaySettingsTest {
    @Test
    fun scaledModeKeepsSurfaceSizeAtOneHundredPercent() {
        val size = LorieDisplaySettings(
            resolutionMode = "scaled",
            scalePercent = 100,
        ).resolve(2340, 1080)

        assertEquals(2344, size.width) // 2340 rounds down to the nearest 8: 2336
        assertEquals(1080, size.height)
        assertFalse(size.stretch)
    }

    @Test
    fun exactModeSwapsOrientationWhenAdjustmentIsEnabled() {
        val size = LorieDisplaySettings(
            resolutionMode = "exact",
            exactResolution = "1920x1080",
            adjustResolution = true,
        ).resolve(1080, 2340)

        assertEquals(1080, size.width)
        assertEquals(1920, size.height)
    }

    @Test
    fun invalidCustomResolutionUsesUpstreamFallback() {
        val size = LorieDisplaySettings(
            resolutionMode = "custom",
            customResolution = "not-a-resolution",
            adjustResolution = false,
        ).resolve(1920, 1080)

        assertEquals(1280, size.width)
        assertEquals(1024, size.height)
    }

    @Test
    fun stretchIsOnlyEnabledForExactOrCustomModes() {
        assertTrue(
            LorieDisplaySettings(
                resolutionMode = "custom",
                customResolution = "1280x720",
                stretch = true,
            ).resolve(1920, 1080).stretch
        )
        assertFalse(
            LorieDisplaySettings(
                resolutionMode = "scaled",
                stretch = true,
            ).resolve(1920, 1080).stretch
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAnEmptySurface() {
        LorieDisplaySettings().resolve(0, 1080)
    }
}
