package dev.holdmytrack.android.recording

import dev.holdmytrack.android.panel.PanelTab
import dev.holdmytrack.android.recording.FollowRules.Event
import dev.holdmytrack.android.recording.FollowRules.Gesture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowRulesTest {

    @Test
    fun `a recording starting follows, whichever tab shows`() {
        for (tab in PanelTab.entries) assertTrue(FollowRules.next(false, Event.STARTED, tab))
    }

    @Test
    fun `on Tracks a gesture, a flight or Export frees the camera, and Find my location follows again`() {
        for (event in listOf(Event.GESTURE, Event.FLOWN, Event.EXPORT)) assertFalse(FollowRules.next(true, event, PanelTab.TRACKS))
        assertTrue(FollowRules.next(false, Event.LOCATE, PanelTab.TRACKS))
    }

    @Test
    fun `another tab leaves the choice for the way back to Tracks`() {
        for (tab in listOf(PanelTab.TRIPS, PanelTab.LIBRARY, PanelTab.SYNC)) {
            for (event in listOf(Event.GESTURE, Event.FLOWN, Event.EXPORT, Event.LOCATE)) {
                assertTrue(FollowRules.next(true, event, tab))
                assertFalse(FollowRules.next(false, event, tab))
            }
        }
    }

    @Test
    fun `the camera follows only on Tracks, while recording and following`() {
        assertTrue(FollowRules.follows(recording = true, following = true, tab = PanelTab.TRACKS))
        assertFalse(FollowRules.follows(recording = true, following = false, tab = PanelTab.TRACKS))
        assertFalse(FollowRules.follows(recording = false, following = true, tab = PanelTab.TRACKS))
        for (tab in listOf(PanelTab.TRIPS, PanelTab.LIBRARY, PanelTab.SYNC)) assertFalse(FollowRules.follows(true, true, tab))
    }

    @Test
    fun `Find my location is the toggle only on Tracks while recording`() {
        assertTrue(FollowRules.locateIsToggle(recording = true, tab = PanelTab.TRACKS))
        assertFalse("it takes the dot there", FollowRules.locateIsToggle(recording = true, tab = PanelTab.TRACKS, drawing = true))
        assertFalse("nor does the map leave the dot", FollowRules.follows(recording = true, following = true, tab = PanelTab.TRACKS, drawing = true))
        assertFalse(FollowRules.locateIsToggle(recording = false, tab = PanelTab.TRACKS))
        assertFalse(FollowRules.locateIsToggle(recording = true, tab = PanelTab.TRIPS))
    }

    @Test
    fun `a one-finger drag or a rotation frees, and a pinch, its drift and a tilt don't`() {
        assertEquals(true, FollowRules.gestureFrees(Gesture.MOVE, pointers = 1))
        assertEquals(false, FollowRules.gestureFrees(Gesture.MOVE, pointers = 2))
        assertEquals(true, FollowRules.gestureFrees(Gesture.ROTATE, pointers = 2))
        assertEquals(false, FollowRules.gestureFrees(Gesture.SCALE, pointers = 2))
        assertEquals(false, FollowRules.gestureFrees(Gesture.SHOVE, pointers = 2))
    }
}