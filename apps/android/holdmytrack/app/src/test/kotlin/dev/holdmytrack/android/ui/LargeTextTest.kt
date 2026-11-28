package dev.holdmytrack.android.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LargeTextTest {
    @Test
    fun smallTextGrowsByTheWholeScale() = assertEquals(13f, LargeText.fullyScaled(10f, 1.3f), 0.0001f)

    @Test
    fun theDefaultScaleLeavesItAsIs() = assertEquals(10f, LargeText.fullyScaled(10f, 1f), 0.0001f)
}
