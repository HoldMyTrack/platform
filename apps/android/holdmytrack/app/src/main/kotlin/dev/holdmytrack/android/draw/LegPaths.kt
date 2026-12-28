package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.DrawnPointJson
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.PathLegJson
import dev.holdmytrack.android.net.PathLegRequestJson

/**
 * Finds the paths a drawing's legs wait for, one at a time, since the server works on one leg per
 * account and turns away one that waits (root `docs/IMPLEMENTATION.md` §4.38). A server that can't
 * look paths up now is asked no more until [retry]: every waiting leg gets its refusal.
 */
internal class LegPaths(
    /** How far off a path a point may be at the map's zoom, in meters. */
    private val snapMeters: () -> Double,
    /** Something was found or refused: [known] has it. */
    private val onAnswer: () -> Unit,
) {
    var known: Map<PathAsk, PathAnswer> = emptyMap()
        private set
    private var asking = false

    /** The drawing's asks, read again after each answer. */
    private var wanted: List<PathAsk> = emptyList()

    /** How far off each point may be: by the zoom it was placed at, not the one it's asked for at. */
    var snaps: Map<Place, Double> = emptyMap()
        private set

    /** Bumped when the drawing goes, so a late answer changes nothing. */
    private var round = 0

    fun placed(at: Place) {
        snaps = snaps + (at to snapMeters())
    }

    /** The points at [from] were put onto a path, at [to]. */
    fun moved(from: List<Place>, to: List<Place>) {
        snaps = carried(snaps, from, to)
    }

    fun want(asks: List<PathAsk>) {
        wanted = asks
        next()
    }

    fun retry() {
        known = known.filterValues { !(it is PathAnswer.Missed && it.miss.transient) }
    }

    /** Starts over, with the [kept] snaps of a drawing opened again. */
    fun clear(kept: Map<Place, Double> = emptyMap()) {
        round++
        asking = false
        wanted = emptyList()
        known = emptyMap()
        snaps = kept
    }

    private fun next() {
        val ask = wanted.firstOrNull { it !in known } ?: return
        if (asking) return
        asking = true
        val mine = round
        val snap = maxOf(snaps[ask.from] ?: 0.0, snaps[ask.to] ?: 0.0)
        HoldMyTrackApi.pathLeg(
            PathLegRequestJson(DrawnPointJson(ask.from.lat, ask.from.lon), DrawnPointJson(ask.to.lat, ask.to.lon), ask.kind.wire, snap),
        ) { result ->
            if (mine != round) return@pathLeg
            asking = false
            val answer = answer(result)
            known = known + (ask to answer)
            if (answer is PathAnswer.Missed && answer.miss.transient) known = known + wanted.filter { it !in known }.associateWith { answer }
            onAnswer()
            next()
        }
    }

    companion object {
        /** [snaps] with each point an answer moved, from its place in [from] to the one in [to], as
         *  loose as it was: the next leg from it is looked up as far off as it was placed. */
        fun carried(snaps: Map<Place, Double>, from: List<Place>, to: List<Place>): Map<Place, Double> =
            snaps + from.zip(to).filter { (old, new) -> old != new && new !in snaps }.mapNotNull { (old, new) -> snaps[old]?.let { new to it } }

        /** Never a failure: a leg that can't be looked up is drawn straight. */
        fun answer(result: Result<PathLegJson>): PathAnswer {
            val leg = result.getOrElse { failure ->
                val refusal = failure as? ApiException
                return PathAnswer.Missed(
                    when {
                        refusal?.code == 429 -> Miss.LIMITED
                        refusal?.errorCode == "path_leg_too_long" -> Miss.TOO_LONG
                        else -> Miss.UNAVAILABLE
                    },
                )
            }
            return when {
                leg.result == "found" && leg.path.size >= 2 -> PathAnswer.Found(leg.path.map { Place(it[0], it[1]) })
                leg.result == "no_path" -> PathAnswer.Missed(Miss.NO_PATH)
                else -> PathAnswer.Missed(Miss.UNAVAILABLE)
            }
        }
    }
}
