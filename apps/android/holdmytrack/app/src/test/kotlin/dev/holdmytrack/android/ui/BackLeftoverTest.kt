package dev.holdmytrack.android.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackLeftoverTest {
    private val leftover = BackLeftover()

    @Test
    fun nothingIsClearedUntilAScreenIsLeft() {
        assertFalse(leftover.startClearing(typing = false))
        leftover.screenLeft(rotating = true)
        assertFalse(leftover.startClearing(typing = false))
    }

    @Test
    fun aWindowIsClearedOnce() {
        leftover.screenLeft(rotating = false)
        assertTrue(leftover.startClearing(typing = false))
        assertFalse("already clearing", leftover.startClearing(typing = false))
        leftover.cleared(done = true)
        assertFalse(leftover.startClearing(typing = false))
    }

    @Test
    fun theFocusGoneToAnotherAppCountsAsLeftEachTime() {
        repeat(2) {
            leftover.focusLeft()
            assertTrue(leftover.startClearing(typing = false))
            leftover.cleared(done = true)
            assertFalse(leftover.startClearing(typing = false))
        }
    }

    @Test
    fun aFieldInUseLeavesItToTheNextWindow() {
        leftover.screenLeft(rotating = false)
        assertFalse(leftover.startClearing(typing = true))
        assertTrue(leftover.startClearing(typing = false))
    }

    @Test
    fun aWindowThatLostTheFocusLeavesItToTheNext() {
        leftover.screenLeft(rotating = false)
        assertTrue(leftover.startClearing(typing = false))
        leftover.cleared(done = false)
        assertTrue(leftover.startClearing(typing = false))
    }
}
