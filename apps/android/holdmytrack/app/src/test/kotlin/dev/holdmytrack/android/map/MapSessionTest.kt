package dev.holdmytrack.android.map

import dev.holdmytrack.android.panel.PanelState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What `testdata/client-rules/web-session.json` leaves out: when Dates' answer moves the camera. */
class MapSessionTest {

    private val session = MapSession(PanelState())
    private val day = DateFilter("2026-10-05", "2026-10-05")

    @Test
    fun `Dates set by hand leave a camera moved before their answer`() {
        session.setDates(day, fly = true)
        assertTrue(session.fliesToDates(moved = false))
        assertFalse(session.fliesToDates(moved = true))
    }

    @Test
    fun `a View on map's day is flown to however the camera moved, until Dates are set by hand`() {
        session.viewDay("2026-10-05")
        assertTrue(session.fliesToDates(moved = true))
        session.setDates(day, fly = true)
        assertFalse(session.fliesToDates(moved = true))
    }
}
