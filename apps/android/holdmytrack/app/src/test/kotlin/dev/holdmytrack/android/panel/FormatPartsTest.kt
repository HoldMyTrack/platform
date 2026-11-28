package dev.holdmytrack.android.panel

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatPartsTest {

    @Test
    fun `a figure's spaces don't break`() {
        assertEquals("9h 46m", FormatParts.whole("9h 46m"))
        assertEquals("1,234 tracks", FormatParts.whole("1,234 tracks"))
        assertEquals("58 km", FormatParts.whole("58 km"))
    }

    @Test
    fun `a figure with no space is left as it is`() {
        assertEquals("43m", FormatParts.whole("43m"))
    }
}
