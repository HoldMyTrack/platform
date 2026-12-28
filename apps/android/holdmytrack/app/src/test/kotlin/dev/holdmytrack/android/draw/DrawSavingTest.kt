package dev.holdmytrack.android.draw

import dev.holdmytrack.android.draw.DraftStore.toDraft
import dev.holdmytrack.android.draw.DraftStore.toFile
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.DrawnLegJson
import dev.holdmytrack.android.net.DrawnPointJson
import dev.holdmytrack.android.net.PathLegJson
import dev.holdmytrack.android.net.PlanWithDrawingJson
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Save sends and refuses, what a draft keeps, and what a lookup's answer means. */
class DrawSavingTest {
    private val a = Place(10.0, 50.0)
    private val b = Place(10.01, 50.0)
    private val c = Place(10.02, 50.0)
    private val path = Leg.Along(PathKind.BIKE, listOf(a, b))
    private val line = Drawing(listOf(a, b, c), listOf(path, Leg.Straight))
    private val today = "2026-12-27"

    private fun block(kind: DrawKind, form: DrawForm, d: Drawing = line) = DrawSaving.block(kind, d, form, today)

    @Test
    fun saveSaysWhatIsMissing() {
        assertEquals(SaveBlock.NEEDS_LINE, block(DrawKind.PLAN, DrawForm("Loop"), Drawing(listOf(a))))
        assertEquals(SaveBlock.NEEDS_NAME, block(DrawKind.PLAN, DrawForm("  ")))
        assertNull(block(DrawKind.PLAN, DrawForm("Loop")))
        assertEquals(SaveBlock.NEEDS_DATE, block(DrawKind.TRACK, DrawForm()))
        assertEquals(SaveBlock.DATE_RANGE, block(DrawKind.TRACK, DrawForm(date = "2026-12-28")))
        assertEquals(SaveBlock.DATE_RANGE, block(DrawKind.TRACK, DrawForm(date = "1969-12-31")))
        assertNull("a track needs no name", block(DrawKind.TRACK, DrawForm(date = today)))
        val waiting = Drawing(listOf(a, b), listOf(Leg.Along(PathKind.BIKE)))
        assertEquals(SaveBlock.FINDING_PATHS, block(DrawKind.PLAN, DrawForm("Loop"), waiting))
        assertEquals("what the person has to do comes first", SaveBlock.NEEDS_NAME, block(DrawKind.PLAN, DrawForm(), waiting))
    }

    @Test
    fun aLegWithNoPathGoesAsFreehand() {
        val missed = Drawing(listOf(a, b, c), listOf(path, Leg.Along(PathKind.BIKE, miss = Miss.NO_PATH)))
        assertEquals(listOf("paths", "freehand"), DrawSaving.plan(missed, DrawForm("Loop")).legs.map { it.mode })
    }

    @Test
    fun theSameDrawingHasTheSameId() {
        val id = DrawSaving.plan(line, DrawForm("Loop")).externalId
        assertTrue(Regex("^[A-Za-z0-9_-]{1,64}$").matches(id))
        assertEquals(id, DrawSaving.plan(line, DrawForm(" Loop ")).externalId)
        assertNotEquals(id, DrawSaving.plan(line.remove(2), DrawForm("Loop")).externalId)
        assertNull(DrawSaving.track(line, DrawForm(" ", date = today)).name)
    }

    private val saved = PlanWithDrawingJson(
        "id", "Loop", "walk", 1.0, emptyList(), "2026-12-01T00:00:00Z",
        listOf(a, b, c).map { DrawnPointJson(it.lat, it.lon) },
        listOf(DrawnLegJson("paths", listOf(listOf(a.lon, a.lat), listOf(b.lon, b.lat))), DrawnLegJson("gap")),
    )

    @Test
    fun anEditSendsTheDrawingOnlyWhenItChanged() {
        val d = DrawSaving.drawing(saved)
        assertEquals(Leg.Gap, d.legs[1])
        assertNull(DrawSaving.change(saved, d, DrawForm("Loop", "walk"), over = false))
        val renamed = DrawSaving.change(saved, d, DrawForm("Long loop", "walk"), over = false)!!
        assertEquals("Long loop", renamed.name)
        assertNull(renamed.points)
        assertNull("a rename goes over a drawing saved elsewhere", renamed.baseUpdatedAt)
        val redrawn = DrawSaving.change(saved, d.move(2, Place(10.03, 50.0)), DrawForm("Loop", "walk"), over = false)!!
        assertNull(redrawn.name)
        assertEquals(listOf("paths", "gap"), redrawn.legs!!.map { it.mode })
        assertEquals(saved.updatedAt, redrawn.baseUpdatedAt)
        assertNull(DrawSaving.change(saved, d.remove(2), DrawForm("Loop", "walk"), over = true)!!.baseUpdatedAt)
    }

    @Test
    fun aSaveWhoseAnswerWasLostIsKnownByWhatItLeft() {
        val d = DrawSaving.drawing(saved).move(2, Place(10.03, 50.0))
        val form = DrawForm(" Loop ", "walk")
        val sent = DrawSaving.change(saved, d, form, over = false)!!
        val now = saved.copy(points = sent.points!!, legs = sent.legs!!, updatedAt = "2026-12-02T00:00:00Z")
        assertTrue(DrawSaving.landed(now, d, form))
        assertFalse("another drawing", DrawSaving.landed(saved, d, form))
        assertFalse("another name", DrawSaving.landed(now.copy(name = "Ring"), d, form))
        assertFalse("other legs", DrawSaving.landed(now.copy(legs = now.legs.reversed()), d, form))
    }

    @Test
    fun aDraftComesBackAsItWas() {
        val draft = Draft(
            Drawing(listOf(a, b, c, a), listOf(path, Leg.Along(PathKind.ROADS, miss = Miss.LIMITED), Leg.Gap)),
            DrawForm("Loop", "run", today), Joining(null), mapOf(a to 600.0, c to 12.5),
        )
        val text = DraftStore.encode(DraftStore.DraftsFile("me", track = draft.toFile()))
        assertEquals(draft, DraftStore.decode(text, "me").track!!.toDraft())
        assertNull("another account's", DraftStore.decode(text, "you").track)
        assertNull(DraftStore.decode("not json", "me").plan)
    }

    @Test
    fun anAnswerIsAPathOrAReason() {
        val two = listOf(listOf(10.0, 50.0), listOf(10.01, 50.0))
        assertEquals(PathAnswer.Found(listOf(a, b)), LegPaths.answer(Result.success(PathLegJson("found", two))))
        assertEquals(PathAnswer.Missed(Miss.NO_PATH), LegPaths.answer(Result.success(PathLegJson("no_path", emptyList()))))
        fun refused(e: Throwable) = (LegPaths.answer(Result.failure(e)) as PathAnswer.Missed).miss
        assertEquals(Miss.LIMITED, refused(ApiException(429, "", null)))
        assertEquals(Miss.TOO_LONG, refused(ApiException(400, "", "path_leg_too_long")))
        assertEquals(Miss.UNAVAILABLE, refused(IOException()))
    }
}
