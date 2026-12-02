package dev.holdmytrack.android.sync

import dev.holdmytrack.android.map.Geo
import dev.holdmytrack.android.recording.RecordedPoint

/**
 * A route's stretches on the phone, before it's sent (ADR-0050): where each starts among its
 * points, 0 first. The server measures and draws each on its own, so the Sync tab's rows do too.
 */
object Stretches {

    /**
     * Where a health service's route starts each stretch, from its points' [times] (epoch ms,
     * never falling) and its [pauses] ([start, end], epoch ms, any order): the first point after
     * a pause's start and the first at or after its end each start one, so points recorded
     * during a pause are a stretch of their own. iOS's `Stretches.fromPauses`; both run
     * `testdata/client-rules/pause-stretches.json`.
     */
    fun fromPauses(times: LongArray, pauses: List<Pair<Long, Long>>): List<Int> {
        val starts = sortedSetOf(0)
        fun firstFrom(include: (Long) -> Boolean) = times.indexOfFirst(include).takeIf { it > 0 }
        for ((start, end) in pauses) {
            firstFrom { it > start }?.let(starts::add)
            firstFrom { it >= end }?.let(starts::add)
        }
        return starts.toList()
    }

    /** The route's length in meters, each stretch's own: nothing across a gap. */
    fun lengthM(lats: DoubleArray, lons: DoubleArray, starts: List<Int>): Double {
        val gap = starts.toHashSet()
        var total = 0.0
        for (i in 1 until lats.size) if (i !in gap) total += Geo.haversineM(lats[i - 1], lons[i - 1], lats[i], lons[i])
        return total
    }

    /** Each stretch's first and last index among [count] points. */
    fun runs(starts: List<Int>, count: Int): List<IntRange> =
        starts.filter { it < count }.mapIndexed { i, from -> from until (starts.getOrNull(i + 1)?.coerceAtMost(count) ?: count) }

    /** [points] cut where each point marked [RecordedPoint.startsStretch] begins, so no line
     *  crosses a pause; a stretch of fewer than two points has no line. */
    fun lines(points: List<RecordedPoint>): List<List<RecordedPoint>> =
        runs(starts(points), points.size).filter { it.last > it.first }.map { points.subList(it.first, it.last + 1) }

    /** Where each stretch starts in [points]: 0, and each point marked [RecordedPoint.startsStretch]. */
    fun starts(points: List<RecordedPoint>): List<Int> = listOf(0) + points.indices.filter { it > 0 && points[it].startsStretch }
}
