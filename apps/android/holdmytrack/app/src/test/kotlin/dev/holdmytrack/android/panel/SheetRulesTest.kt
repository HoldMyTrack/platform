package dev.holdmytrack.android.panel

import dev.holdmytrack.android.panel.SheetRules.Detent
import org.junit.Assert.assertEquals
import org.junit.Test

class SheetRulesTest {
    @Test
    fun aRowTapBringsAnOpenSheetDownToHalf() = assertEquals(Detent.HALF, SheetRules.afterRowTap(Detent.EXPANDED))

    @Test
    fun aRowTapLeavesAHalfOrCollapsedSheetWhereItIs() {
        assertEquals(Detent.HALF, SheetRules.afterRowTap(Detent.HALF))
        assertEquals(Detent.COLLAPSED, SheetRules.afterRowTap(Detent.COLLAPSED))
    }

    @Test
    fun halfIsHalfTheMapWhereThatShowsARow() = assertEquals(1000, SheetRules.halfTop(2000, 600, 100))

    @Test
    fun halfRisesToShowARowOnAShortMap() = assertEquals(200, SheetRules.halfTop(800, 600, 50))

    @Test
    fun halfStaysAPixelBelowTheOpenSheet() = assertEquals(101, SheetRules.halfTop(800, 790, 100))

    @Test
    fun halfKeepsItsShareWhenTheOpenSheetIsNoTaller() = assertEquals(400, SheetRules.halfTop(800, 790, 500))

    @Test
    fun theRatioLandsOnTheHalfTopInWholePixels() {
        for (height in listOf(400, 800, 1080, 1999, 2400)) {
            for (top in listOf(1, 101, height / 3, height / 2, height - 1)) {
                assertEquals("$height/$top", top, (height * (1 - SheetRules.halfRatio(height, top))).toInt())
            }
        }
    }
}
