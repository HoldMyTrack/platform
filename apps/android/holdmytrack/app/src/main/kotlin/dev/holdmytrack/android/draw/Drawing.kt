package dev.holdmytrack.android.draw

import dev.holdmytrack.android.map.Geo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** A place on the map. */
data class Place(val lon: Double, val lat: Double)

/** What a leg along paths follows; [wire] is the server's name for it. */
enum class PathKind(val wire: String) { TRAILS("trails"), BIKE("bike"), ROADS("roads") }

/** Why a leg along paths has no path, and is drawn and saved straight; [wire] is its name in a draft. */
enum class Miss(val wire: String) {
    NO_PATH("no_path"), TOO_LONG("too_long"), UNAVAILABLE("unavailable"), LIMITED("limited");

    /** Whether asking again may find a path. */
    val transient: Boolean get() = this == UNAVAILABLE || this == LIMITED
}

/** What joins a point to the next. */
sealed interface Leg {
    data object Straight : Leg

    /** With neither [path] nor [miss] it waits for the server's answer. */
    data class Along(val kind: PathKind, val path: List<Place>? = null, val miss: Miss? = null) : Leg

    /** No part of the route: only a plan drawn on the web can have one. */
    data object Gap : Leg

    val waits: Boolean get() = this is Along && path == null && miss == null

    /** The leg to be looked up again, or as it is when it follows no paths. */
    fun again(): Leg = if (this is Along) Along(kind) else this
}

/** One leg's way, as the server is asked for it. */
data class PathAsk(val from: Place, val to: Place, val kind: PathKind)

sealed interface PathAnswer {
    data class Found(val path: List<Place>) : PathAnswer
    data class Missed(val miss: Miss) : PathAnswer
}

/** A place on the route: on leg [leg], after [before] of its line's positions. */
data class Spot(val leg: Int, val before: Int, val at: Place)

/**
 * A route being drawn: its points and the leg between each two, `legs[i]` joining point i to
 * point i + 1. The web's `drawing.ts`: values in, values out.
 */
data class Drawing(val points: List<Place> = emptyList(), val legs: List<Leg> = emptyList()) {

    /** The same line drawn the other way. */
    fun reversed(): Drawing =
        Drawing(points.reversed(), legs.reversed().map { if (it is Leg.Along) it.copy(path = it.path?.reversed()) else it })

    /** [point] at the end, joined by [leg]; nothing when it's where the last one is. */
    fun add(point: Place, leg: Leg): Drawing = when {
        points.lastOrNull() == point -> this
        points.isEmpty() -> Drawing(listOf(point))
        else -> Drawing(points + point, legs + leg)
    }

    /** A new point at [spot], the route's shape kept: a path found is shared between the halves. Half
     *  of a leg with none may have one, so it's looked up again. */
    fun insert(spot: Spot): Drawing {
        val leg = legs.getOrNull(spot.leg) ?: return this
        val halves = if (leg is Leg.Along && leg.path != null) {
            val line = legLine(spot.leg).map { Place(shortWay(it.lon), it.lat) }
            listOf(leg.copy(path = line.take(spot.before) + spot.at), leg.copy(path = listOf(spot.at) + line.drop(spot.before)))
        } else {
            listOf(leg.again(), leg.again())
        }
        return Drawing(
            points.take(spot.leg + 1) + spot.at + points.drop(spot.leg + 1),
            legs.take(spot.leg) + halves + legs.drop(spot.leg + 1),
        )
    }

    /** The place on the route nearest [to], its gaps left out; where the route runs over itself, on
     *  the leg nearest point [index]. Null with no leg, or where a point already is. */
    fun onRoute(to: Place, index: Int): Spot? {
        val nearest = legs.indices.filter { legs[it] != Leg.Gap }.map { nearestOn(it, to) }
        val least = nearest.minOfOrNull { it.second } ?: return null
        val spot = nearest.filter { it.second <= least + SAME_LINE }.minBy { abs(it.first.leg - index) }.first
        return spot.takeIf { it.at != points[it.leg] && it.at != points[it.leg + 1] }
    }

    /** The place on leg [i] nearest [to], and how far off it is in degrees of latitude. */
    private fun nearestOn(i: Int, to: Place): Pair<Spot, Double> {
        val k = cos(Math.toRadians(to.lat))
        val line = legLine(i)
        var best = Spot(i, 1, points[i])
        var least = Double.MAX_VALUE
        for (v in 1..line.lastIndex) {
            val a = line[v - 1]
            val x = shortWay(a.lon - to.lon) * k
            val y = a.lat - to.lat
            val dx = (line[v].lon - a.lon) * k
            val dy = line[v].lat - a.lat
            val length = dx * dx + dy * dy
            val f = if (length == 0.0) 0.0 else (-(x * dx + y * dy) / length).coerceIn(0.0, 1.0)
            val off = hypot(x + f * dx, y + f * dy)
            if (off < least) {
                least = off
                best = Spot(i, v, Place(shortWay(round6(a.lon + (line[v].lon - a.lon) * f)), round6(a.lat + dy * f)))
            }
        }
        return best to least
    }

    /** Point [index] at [point], the legs it touches looked up again. */
    fun move(index: Int, point: Place): Drawing {
        if (index !in points.indices || points[index] == point) return this
        return Drawing(
            points.mapIndexed { i, p -> if (i == index) point else p },
            legs.mapIndexed { i, leg -> if (i == index || i == index - 1) leg.again() else leg },
        )
    }

    /** Without point [index]: an end loses its leg, and the two legs of a point between become one
     *  joined as the leg arriving at it was. */
    fun remove(index: Int): Drawing {
        if (index !in points.indices) return this
        val left = points.filterIndexed { i, _ -> i != index }
        val joined = when {
            left.size < 2 -> emptyList()
            index == 0 -> legs.drop(1)
            index == points.lastIndex -> legs.dropLast(1)
            else -> legs.subList(0, index - 1) + legs[index - 1].again() + legs.subList(index + 1, legs.size)
        }
        return Drawing(left, joined)
    }

    /** Leg [i]'s line from point to point, through its path if it has one. Longitudes run on past
     *  180 across the antimeridian, so the line goes the short way. */
    fun legLine(i: Int): List<Place> {
        val leg = legs[i]
        val line = listOf(points[i]) + (leg as? Leg.Along)?.path.orEmpty() + points[i + 1]
        var previous = line.first().lon
        return line.map { p ->
            previous += shortWay(p.lon - previous)
            if (previous == p.lon) p else Place(previous, p.lat)
        }
    }

    /** The whole route as one line, its longitudes running on over the antimeridian: what a box around it is made of. */
    fun line(): List<Place> {
        val all = if (legs.isEmpty()) points else legs.indices.flatMap(::legLine)
        var previous = all.firstOrNull()?.lon ?: return all
        return all.map { p ->
            previous += shortWay(p.lon - previous)
            if (previous == p.lon) p else Place(previous, p.lat)
        }
    }

    /** Where halfway along the leg after point [index] is, or null with no leg there. */
    fun halfway(index: Int): Place? {
        if (index !in legs.indices) return null
        val line = legLine(index)
        var left = meters(line) / 2
        for ((a, b) in line.zipWithNext()) {
            val step = meters(a, b)
            if (step > 0 && left <= step) {
                val f = left / step
                return Place(shortWay(a.lon + (b.lon - a.lon) * f), a.lat + (b.lat - a.lat) * f)
            }
            left -= step
        }
        return points[index]
    }

    /** The route's length to point [index], its gaps left out. */
    fun metersTo(index: Int): Double = (0 until index.coerceAtMost(legs.size)).sumOf { if (legs[it] == Leg.Gap) 0.0 else meters(legLine(it)) }

    val meters: Double get() = metersTo(points.lastIndex.coerceAtLeast(0))

    /** What to ask for the waiting legs, in order. */
    val asks: List<PathAsk>
        get() = legs.mapIndexedNotNull { i, leg -> if (leg.waits) PathAsk(points[i], points[i + 1], (leg as Leg.Along).kind) else null }

    /** The waiting legs with what [answers] has for them. A point placed for a path goes onto it, or
     *  every point beside a path would be a spur out and back: an end of a found path moves its
     *  point unless the point's other leg is a line already drawn. */
    fun answered(answers: Map<PathAsk, PathAnswer>): Drawing {
        if (legs.none { it.waits }) return this
        val points = points.toMutableList()
        val legs = legs.toMutableList()
        for (i in legs.indices) {
            val leg = legs[i] as? Leg.Along ?: continue
            if (!leg.waits) continue
            when (val answer = answers[PathAsk(points[i], points[i + 1], leg.kind)] ?: continue) {
                is PathAnswer.Missed -> legs[i] = leg.copy(miss = answer.miss)
                is PathAnswer.Found -> {
                    legs[i] = leg.copy(path = answer.path)
                    if (i == 0) points[i] = answer.path.first()
                    if (i == legs.lastIndex || legs[i + 1].waits) points[i + 1] = answer.path.last()
                }
            }
        }
        return if (legs == this.legs) this else Drawing(points, legs)
    }

    /** With the legs the server couldn't look up waiting again. */
    fun retried(): Drawing {
        val next = legs.map { if (it is Leg.Along && it.miss?.transient == true) it.again() else it }
        return if (next == legs) this else copy(legs = next)
    }

    /** Why a leg is straight, of those that should follow paths: the last one's, or null. */
    val miss: Miss? get() = legs.asReversed().firstNotNullOfOrNull { (it as? Leg.Along)?.miss }

    /** The point nearest [to], longitude scaled by the cosine of the latitude, or null with none. */
    fun nearest(to: Place): Int? {
        val k = cos(Math.toRadians(to.lat))
        return points.indices.minByOrNull { i ->
            val x = shortWay(points[i].lon - to.lon) * k
            val y = points[i].lat - to.lat
            x * x + y * y
        }
    }

    companion object {
        /** How much farther than the nearest a leg may be and still run over it: about a meter, in degrees. */
        private const val SAME_LINE = 1e-5

        /** The 1e-6° (~0.1 m) the server keeps points to. */
        fun round6(v: Double) = Math.round(v * 1e6) / 1e6

        /** A difference of longitudes, or a longitude, the short way around. */
        fun shortWay(degrees: Double): Double =
            if (abs(degrees) <= 180) degrees else degrees - 360 * floor(degrees / 360 + 0.5)

        fun meters(a: Place, b: Place): Double = Geo.haversineM(a.lat, a.lon, b.lat, b.lon)

        fun meters(line: List<Place>): Double = line.zipWithNext().sumOf { (a, b) -> meters(a, b) }
    }
}
