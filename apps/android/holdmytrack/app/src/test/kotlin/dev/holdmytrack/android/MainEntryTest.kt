package dev.holdmytrack.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Another app can open the main window but not steer it. */
class MainEntryTest {

    @Test
    fun `a launch through the app's own alias is acted on`() {
        assertTrue(MainEntry.fromApp(MainEntry.ALIAS))
    }

    @Test
    fun `a launch of the exported activity is not`() {
        assertFalse(MainEntry.fromApp(MainActivity::class.java.name))
        assertFalse(MainEntry.fromApp(null))
    }

    private val main = "android.intent.action.MAIN"
    private val launcher = setOf("android.intent.category.LAUNCHER")

    @Test
    fun `the icon over an open task closes itself`() {
        assertTrue(MainEntry.joinsOpenTask(isTaskRoot = false, main, launcher))
    }

    @Test
    fun `the icon starting the task opens the map`() {
        assertFalse(MainEntry.joinsOpenTask(isTaskRoot = true, main, launcher))
    }

    @Test
    fun `the app's own launches over the task are kept`() {
        assertFalse(MainEntry.joinsOpenTask(isTaskRoot = false, null, null))
        assertFalse(MainEntry.joinsOpenTask(isTaskRoot = false, main, null))
        assertFalse(MainEntry.joinsOpenTask(isTaskRoot = false, "android.intent.action.VIEW", launcher))
    }
}
