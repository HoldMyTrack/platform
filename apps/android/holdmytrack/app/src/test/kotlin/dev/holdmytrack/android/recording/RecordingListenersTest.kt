package dev.holdmytrack.android.recording

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingListenersTest {

    @Test
    fun `an old map leaving doesn't unhook the new one`() {
        val told = mutableListOf<String>()
        val old: () -> Unit = { told += "old" }
        val new: () -> Unit = { told += "new" }
        val listeners = RecordingListeners()
        listeners.add(old)
        // The new map binds before the old one stops.
        listeners.add(new)
        listeners.remove(old)
        listeners.tell()
        assertEquals(listOf("new"), told)
    }

    @Test
    fun `every bound map is told, and none once all have gone`() {
        var told = 0
        val one: () -> Unit = { told++ }
        val two: () -> Unit = { told++ }
        val listeners = RecordingListeners()
        listeners.add(one)
        listeners.add(two)
        listeners.tell()
        assertEquals(2, told)
        listeners.remove(one)
        listeners.remove(two)
        listeners.tell()
        assertEquals(2, told)
    }

    @Test
    fun `a listener removing itself as it's told doesn't stop the others`() {
        val listeners = RecordingListeners()
        var second = 0
        lateinit var first: () -> Unit
        first = { listeners.remove(first) }
        listeners.add(first)
        listeners.add { second++ }
        listeners.tell()
        assertEquals(1, second)
    }
}
