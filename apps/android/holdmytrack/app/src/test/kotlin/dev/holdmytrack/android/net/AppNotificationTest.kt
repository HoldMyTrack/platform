package dev.holdmytrack.android.net

import java.time.OffsetDateTime
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a notification sits in the list: by when it ended, to the microsecond, as the server pages it. */
class AppNotificationTest {
    private fun ended(at: String) = AppNotification(
        id = 1, at = OffsetDateTime.parse(at).toInstant(), announcedAt = at, text = "", failed = false,
        read = false, new = false, quiet = false, target = null, items = emptyList(),
    )

    @Test
    fun `two that end in one millisecond keep the server's order`() {
        val earlier = ended("2026-12-17T20:00:00.000200Z").atMicros
        val later = ended("2026-12-17T20:00:00.000900Z").atMicros
        assertTrue(later - earlier == 700L)
    }
}
