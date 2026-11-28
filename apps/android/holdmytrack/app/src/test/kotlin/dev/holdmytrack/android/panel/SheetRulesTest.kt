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
    fun halfIsHalfTheMapWhereThatShowsARow() = assertEquals(0.5f, SheetRules.halfRatio(2000, 600, 100), 0.0001f)

    @Test
    fun halfGrowsToShowARowOnAShortMap() = assertEquals(0.75f, SheetRules.halfRatio(800, 600, 50), 0.0001f)

    @Test
    fun halfStaysShortOfTheOpenSheet() = assertEquals(699f / 800, SheetRules.halfRatio(800, 790, 100), 0.0001f)

    @Test
    fun halfKeepsItsShareWhenTheOpenSheetIsNoTaller() = assertEquals(0.5f, SheetRules.halfRatio(800, 790, 500), 0.0001f)
}
