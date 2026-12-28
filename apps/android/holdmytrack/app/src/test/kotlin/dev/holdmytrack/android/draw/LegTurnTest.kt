package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.DrawnPointJson
import dev.holdmytrack.android.net.PathLegJson
import dev.holdmytrack.android.net.PathLegRequestJson
import org.junit.Assert.assertEquals
import org.junit.Test

/** One path lookup at a time, whichever editor asks. */
class LegTurnTest {
    private val sent = mutableListOf<Pair<PathLegRequestJson, (Result<PathLegJson>) -> Unit>>()
    private val turn = LegTurn { request, onAnswer -> sent += request to onAnswer }
    private val heard = mutableListOf<String>()

    private fun leg(lat: Double) = PathLegRequestJson(DrawnPointJson(lat, 10.0), DrawnPointJson(lat, 10.1), PathKind.TRAILS.wire, 40.0)
    private val found = Result.success(PathLegJson("found", listOf(listOf(10.0, 50.0), listOf(10.1, 50.0))))

    private fun ask(name: String, lat: Double, wanted: () -> Boolean = { true }) = turn.ask(leg(lat), wanted) { heard += name }

    @Test
    fun aRebuiltEditorTakesTheAnswerTheOldOneLeft() {
        var old = true
        ask("old", 50.0) { old }
        old = false
        ask("new", 50.0)
        assertEquals("not asked beside it", 1, sent.size)
        sent[0].second(found)
        assertEquals(listOf("new"), heard)
        assertEquals("nor again", 1, sent.size)
    }

    @Test
    fun anotherLegWaitsForTheOneOut() {
        var old = true
        ask("old", 50.0) { old }
        old = false
        ask("new", 51.0)
        sent[0].second(Result.failure(Exception("lost")))
        assertEquals(leg(51.0), sent[1].first)
        sent[1].second(found)
        assertEquals(listOf("new"), heard)
    }

    @Test
    fun aLegNoLongerWantedIsNeitherSentNorAnswered() {
        ask("first", 50.0) { false }
        ask("gone", 51.0) { false }
        sent[0].second(found)
        assertEquals(1, sent.size)
        assertEquals(emptyList<String>(), heard)
        ask("next", 52.0)
        sent[1].second(found)
        assertEquals(listOf("next"), heard)
    }
}
