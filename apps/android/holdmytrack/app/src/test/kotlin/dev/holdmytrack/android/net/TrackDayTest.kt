package dev.holdmytrack.android.net

import org.junit.Assert.assertEquals
import org.junit.Test

/** Covers root `docs/SPEC.md` FR-3.7: a track's day is the one where it was recorded. */
class TrackDayTest {
    @Test
    fun `a track and an overlap are on the day the server dates them`() {
        // Midnight in Oslo in 1965, which the phone's own zone data can put on the 3rd.
        assertEquals("1965-07-04", TrackOverlap("a", "", "walking", "1965-07-04T00:00:00").day)
        val track = Track(
            id = "a", startedLocal = "1965-07-04T00:00:00", trackType = "walking", timezone = "Europe/Oslo", name = null, distanceMeters = null,
            movingSeconds = null, description = null, bbox = null, pending = false, edited = false,
        )
        assertEquals("1965-07-04", track.day)
    }
}
