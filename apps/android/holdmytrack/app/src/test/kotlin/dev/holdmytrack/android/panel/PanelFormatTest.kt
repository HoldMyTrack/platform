package dev.holdmytrack.android.panel

import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelFormatTest {

    private val newYork = ZoneId.of("America/New_York")

    private fun moment(iso: String, dateOnly: Boolean) =
        PanelFormat.moment(iso, newYork, Locale.US, dateOnly).replace('\u202F', ' ')

    @Test
    fun `a start is its date and time in the track's zone`() {
        assertEquals("Jul 4, 2009, 12:00 AM", moment("2009-07-04T04:00:00Z", dateOnly = false))
    }

    @Test
    fun `a start nobody gave a time is its date alone, in the track's zone`() {
        assertEquals("Jul 4, 2009", moment("2009-07-04T04:00:00Z", dateOnly = true))
        assertEquals("Jul 3, 2009", moment("2009-07-04T03:59:00Z", dateOnly = true))
    }

    @Test
    fun `a start that doesn't read is shown as sent`() {
        assertEquals("yesterday", moment("yesterday", dateOnly = true))
    }
}
