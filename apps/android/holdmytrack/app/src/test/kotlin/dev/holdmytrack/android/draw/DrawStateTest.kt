package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Test

/** What an editor waiting to come back takes meanwhile. */
class DrawStateTest {
    private fun state(saving: Boolean) =
        DrawState(DrawKind.TRACK, null, DrawSession(Drawing()), DrawForm(date = "2026-12-28"), section = null, under = null, snaps = emptyMap(), saving = saving)

    @Test
    fun aDayPickedIsKept() {
        assertEquals("2026-11-15", state(saving = false).dated("2026-11-15").form.date)
        assertEquals("2026-12-28", state(saving = true).dated("2026-11-15").form.date)
    }
}
