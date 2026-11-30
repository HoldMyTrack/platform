package dev.holdmytrack.android.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** MapLibre's own margins, kept through a rotation so the chrome's moves don't add up (#957). */
class BaseMarginsTest {

    @Test
    fun `a margin is the one first seen, not MapLibre's moved one after`() {
        val base = BaseMargins()
        assertEquals(4, base.of("compass_margin_right", 4))
        assertEquals(4, base.of("compass_margin_right", 4 + 126))
    }

    @Test
    fun `a rotation keeps the margins first seen`() {
        val before = BaseMargins()
        before.of("compass_margin_right", 4)
        val after = BaseMargins()
        after.restore(before.saved())
        // MapLibre restores its settings with the side inset already added.
        assertEquals(4, after.of("compass_margin_right", 4 + 126))
    }

    @Test
    fun `a margin an older release didn't save is read from MapLibre`() {
        val base = BaseMargins()
        base.restore(mapOf("logo_margin" to 200))
        assertEquals(200, base.of("logo_margin", 300))
        assertEquals(8, base.of("logo_margin_left", 8))
    }
}