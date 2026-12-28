package dev.holdmytrack.android.draw

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldRulesTest {
    @Test
    fun letGoStillItGoesToTheNearerEnd() {
        assertTrue(FoldRules.folds(height = 40, full = 100, velocityDp = 0f))
        assertFalse(FoldRules.folds(height = 60, full = 100, velocityDp = 0f))
    }

    @Test
    fun aFlickDecidesWhereverItIs() {
        assertTrue(FoldRules.folds(height = 95, full = 100, velocityDp = 900f))
        assertFalse(FoldRules.folds(height = 5, full = 100, velocityDp = -900f))
    }
}
