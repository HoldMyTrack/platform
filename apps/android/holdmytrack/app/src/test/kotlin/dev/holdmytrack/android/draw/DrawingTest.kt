package dev.holdmytrack.android.draw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The drawing's rules, the web's `drawing.ts`. */
class DrawingTest {
    private val a = Place(10.0, 50.0)
    private val b = Place(10.01, 50.0)
    private val c = Place(10.02, 50.0)
    private val d = Place(10.03, 50.0)
    private val trails = Leg.Along(PathKind.TRAILS)
    private val roads = Leg.Along(PathKind.ROADS)
    private fun found(vararg p: Place) = PathAnswer.Found(p.toList())

    private val three = Drawing().add(a, trails).add(b, trails).add(c, Leg.Straight)

    @Test
    fun anAddedPointIsJoinedAsPicked() {
        assertEquals(listOf(trails, Leg.Straight), three.legs)
        assertEquals("the first joins nothing", Drawing(listOf(a)), Drawing().add(a, trails))
        assertSame("the same place twice is one point", three, three.add(c, trails))
    }

    @Test
    fun anInsertedPointKeepsTheRoutesShape() {
        val corner = Place(10.01, 50.02)
        val drawn = Drawing(listOf(a, c), listOf(roads.copy(path = listOf(a, corner, c))))
        val spot = drawn.onRoute(Place(10.004, 50.011), 0)!!
        val split = drawn.insert(spot)
        assertEquals(listOf(a, spot.at, c), split.points)
        assertTrue("the path is shared, not looked up again", split.asks.isEmpty())
        assertEquals("no longer or shorter", drawn.meters, split.meters, 0.5)
        assertTrue(corner in split.legLine(1))
        assertEquals("a leg with no path is looked up again", listOf(roads, roads), Drawing(listOf(a, c), listOf(roads)).run { insert(onRoute(b, 0)!!) }.legs)
    }

    @Test
    fun aPlaceOnTheRouteIsTheNearestOnALeg() {
        assertEquals(Spot(1, 1, Place(10.013, 50.0)), three.onRoute(Place(10.013, 50.005), 0))
        assertNull("past the end is the last point", three.onRoute(Place(10.05, 50.0), 0))
        assertNull(Drawing(listOf(a)).onRoute(b, 0))
        assertNull("a gap is no route", Drawing(listOf(a, c), listOf(Leg.Gap)).onRoute(b, 0))
        val back = Drawing(listOf(a, c, a), listOf(Leg.Straight, Leg.Straight))
        assertEquals("out and back, on the leg by the point", listOf(0, 1), listOf(0, 1).map { back.onRoute(b, it)!!.leg })
        val over = Drawing(listOf(Place(179.9, 0.0), Place(-179.9, 0.0)), listOf(Leg.Straight))
        assertEquals(-179.95, over.onRoute(Place(-179.95, 0.01), 0)!!.at.lon, 1e-6)
    }

    @Test
    fun aMoveLooksItsOwnLegsUpAgain() {
        val path = roads.copy(path = listOf(a, b))
        val moved = Drawing(listOf(a, b, c, d), listOf(path, path, path)).move(1, Place(10.01, 50.01))
        assertEquals(listOf(roads, roads, path), moved.legs)
        assertSame(three, three.move(1, b))
    }

    @Test
    fun aRemovedPointJoinsItsNeighbours() {
        val drawn = Drawing(listOf(a, b, c, d), listOf(roads.copy(path = listOf(a, b)), Leg.Straight, trails))
        assertEquals(Drawing(listOf(a, c, d), listOf(roads, trails)), drawn.remove(1))
        assertEquals(listOf(Leg.Straight, trails), drawn.remove(0).legs)
        assertEquals(drawn.legs.dropLast(1), drawn.remove(3).legs)
        assertEquals(Drawing(listOf(b)), Drawing(listOf(a, b), listOf(trails)).remove(0))
    }

    @Test
    fun aFoundPathMovesItsPointsUnlessTheOtherLegIsDrawn() {
        val (onA, onB) = Place(10.0, 50.001) to Place(10.01, 50.001)
        val asked = three.answered(mapOf(PathAsk(a, b, PathKind.TRAILS) to found(onA, onB)))
        assertEquals("b's other leg is drawn already", listOf(onA, b, c), asked.points)
        assertTrue(asked.asks.isEmpty())

        val both = Drawing(listOf(a, b, c), listOf(trails, trails)).answered(mapOf(PathAsk(a, b, PathKind.TRAILS) to found(onA, onB)))
        assertEquals(listOf(onA, onB, c), both.points)
        assertEquals("the next leg is asked for from there", listOf(PathAsk(onB, c, PathKind.TRAILS)), both.asks)
    }

    @Test
    fun aMissedLegIsStraightAndOnlyATransientOneIsTriedAgain() {
        fun missed(miss: Miss) = Drawing(listOf(a, b), listOf(trails)).answered(mapOf(PathAsk(a, b, PathKind.TRAILS) to PathAnswer.Missed(miss)))
        assertEquals(Miss.NO_PATH, missed(Miss.NO_PATH).miss)
        assertTrue(missed(Miss.NO_PATH).retried().asks.isEmpty())
        assertEquals(1, missed(Miss.LIMITED).retried().asks.size)
    }

    @Test
    fun aLineCrossesTheAntimeridianTheShortWay() {
        val over = Drawing(listOf(Place(179.9, 0.0), Place(-179.9, 0.0)), listOf(Leg.Straight))
        assertEquals(180.1, over.legLine(0).last().lon, 1e-9)
        assertEquals(22_239.0, over.meters, 5.0)
        assertEquals(180.0, kotlin.math.abs(over.halfway(0)!!.lon), 1e-6)
    }

    @Test
    fun aRouteOverTheAntimeridianStaysInOnePiece() {
        val fiji = Drawing(listOf(Place(179.9, -17.0), Place(-179.9, -17.0), Place(-179.8, -17.1)), listOf(Leg.Straight, Leg.Straight))
        val lons = fiji.line().map { it.lon }
        assertEquals(179.9, lons.min(), 1e-9)
        assertEquals(180.2, lons.max(), 1e-9)
        assertEquals(listOf(a), Drawing(listOf(a)).line())
        assertEquals(emptyList<Place>(), Drawing().line())
    }

    @Test
    fun aGapHasNoLength() {
        val gapped = Drawing(listOf(a, b, c), listOf(Leg.Straight, Leg.Gap))
        assertEquals(gapped.metersTo(1), gapped.meters, 0.0)
    }

    @Test
    fun halfwayFollowsThePath() {
        val far = Place(10.01, 50.02)
        val half = Drawing(listOf(a, b), listOf(roads.copy(path = listOf(Place(10.0, 50.02), far)))).halfway(0)!!
        assertEquals(50.02, half.lat, 1e-4)
        assertNull(three.halfway(2))
    }

    @Test
    fun nearestIsMeasuredOnTheGround() {
        assertEquals(1, three.nearest(Place(10.011, 50.002)))
        assertNull(Drawing().nearest(a))
    }
}
