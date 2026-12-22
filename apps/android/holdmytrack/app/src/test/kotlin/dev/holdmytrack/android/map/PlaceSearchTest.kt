package dev.holdmytrack.android.map

import dev.holdmytrack.android.net.Place
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map's place search (`apps/docs/SPEC.md` FR-2.14), what the app decides of it beyond the
 *  shared rules (ClientRulesTest). */
class PlaceSearchTest {
    private val berea = Place("Berea", "Ohio, United States", 41.366, -81.854, listOf(-81.9, 41.3, -81.8, 41.4))

    private fun done(q: String, n: Int, outlines: Boolean = false) =
        PlaceSearch.Answer(q, PlaceSearch.Answer.State.Done(List(n) { berea }, outlines))

    @Test
    fun theViewGoesAsWestSouthEastNorth() {
        assertEquals("12.4800,41.8800,12.5000,41.9000", PlaceSearch.viewParam(12.48, 41.88, 12.5, 41.9))
    }

    @Test
    fun anAnswerShowsOnlyWhileTheFieldSaysWhatItAskedForSpaceAside() {
        val answer = done("Berea", 1)
        assertEquals(answer, PlaceSearch.current(answer, " Berea "))
        assertNull(PlaceSearch.current(answer, "Bere"))
        assertNull(PlaceSearch.current(null, "Berea"))
    }

    @Test
    fun talkBackHearsTheSearchNoneHowManyOrWhyItFailed() {
        assertEquals(PlaceSearch.Announcement.Searching, PlaceSearch.announcement(PlaceSearch.Answer("x", PlaceSearch.Answer.State.Loading)))
        assertEquals(PlaceSearch.Announcement.None, PlaceSearch.announcement(done("x", 0, outlines = true)))
        assertEquals(PlaceSearch.Announcement.Found(2), PlaceSearch.announcement(done("x", 2)))
        assertEquals(PlaceSearch.Announcement.Failed("down"), PlaceSearch.announcement(PlaceSearch.Answer("x", PlaceSearch.Answer.State.Failed("down"))))
    }

    @Test
    fun theSearchClearsTheKeyboardLessTheBottomBarUnderIt() {
        assertEquals(120, PlaceSearch.overKeyboard(keyboard = 200, below = 80))
        assertEquals(0, PlaceSearch.overKeyboard(keyboard = 0, below = 80))
    }

    @Test
    fun thePinIsThePlacesPointOrNothing() {
        val point = PlaceSearch.pinFeatures(berea).features()!!.single().geometry() as org.maplibre.geojson.Point
        assertEquals(-81.854, point.longitude(), 0.0)
        assertEquals(41.366, point.latitude(), 0.0)
        assertTrue(PlaceSearch.pinFeatures(null).features()!!.isEmpty())
    }

    @Test
    fun thePinsColorsAreTheServersLayersDocuments() {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        val path = "services/server/internal/mapstyle/layers/light.json"
        while (dir != null && !File(dir, path).isFile) dir = dir.parentFile
        val doc = MapLayersDoc.parse(File(dir!!, path).readText())!!
        val pin = PlaceSearch.pinColors(doc)
        assertNotNull(pin)

        assertTrue(pin!!.fill.startsWith("#") && pin.ring.startsWith("#"))
    }

    @Test
    fun aKeyboardPutAwayIsNotWantedBack() {
        assertFalse(PlaceSearch.wantsKeyboard(wanted = true, was = true, shown = false, focused = true))
        assertTrue(PlaceSearch.wantsKeyboard(wanted = false, was = false, shown = true, focused = true))
    }

    @Test
    fun aKeyboardGoneWithTheFocusIsStillWanted() {
        assertTrue(PlaceSearch.wantsKeyboard(wanted = true, was = true, shown = false, focused = false))
        assertFalse(PlaceSearch.wantsKeyboard(wanted = false, was = false, shown = true, focused = false))
    }

    @Test
    fun aKeyboardNotYetUpIsStillWanted() {
        assertTrue(PlaceSearch.wantsKeyboard(wanted = true, was = false, shown = false, focused = true))
    }
}
