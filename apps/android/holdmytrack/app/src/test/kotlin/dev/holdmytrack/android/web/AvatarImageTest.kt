package dev.holdmytrack.android.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [AvatarImage]'s choice of format: a see-through avatar keeps its alpha as PNG (#999). */
class AvatarImageTest {

    @Test
    fun `an opaque image goes as JPEG`() {
        assertFalse(AvatarImage.seeThrough(intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF336699.toInt())))
        assertEquals("avatar.jpg", AvatarImage.fileName(png = false))
    }

    @Test
    fun `one pixel less than opaque makes it PNG`() {
        assertTrue(AvatarImage.seeThrough(intArrayOf(0xFF000000.toInt(), 0x00000000, 0xFF336699.toInt())))
        assertTrue(AvatarImage.seeThrough(intArrayOf(0xFEFFFFFF.toInt())))
        assertEquals("avatar.png", AvatarImage.fileName(png = true))
    }
}
