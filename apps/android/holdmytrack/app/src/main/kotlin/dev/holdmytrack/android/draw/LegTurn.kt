package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.PathLegJson
import dev.holdmytrack.android.net.PathLegRequestJson

/**
 * Lets one path lookup out at a time across editors: the server works on one leg per account, on
 * past its caller's leaving, and turns away one kept waiting. An editor rebuilt by a rotation, or
 * opened again, waits here for the lookup the one before it left, and takes its answer when it's
 * the one wanted.
 */
internal class LegTurn(private val send: (PathLegRequestJson, (Result<PathLegJson>) -> Unit) -> Unit) {
    private class Ask(val request: PathLegRequestJson, val wanted: () -> Boolean, val onAnswer: (Result<PathLegJson>) -> Unit)

    private var out = false

    /** The one editor on screen asks one at a time, so the latest replaces any before it. */
    private var waiting: Ask? = null

    /** Looks [request] up in its turn, unless it's no longer [wanted] by then. */
    fun ask(request: PathLegRequestJson, wanted: () -> Boolean, onAnswer: (Result<PathLegJson>) -> Unit) {
        val ask = Ask(request, wanted, onAnswer)
        if (out) waiting = ask else go(ask)
    }

    private fun go(ask: Ask) {
        out = true
        send(ask.request) { result ->
            out = false
            val next = waiting?.takeIf { it.wanted() }
            waiting = null
            when {
                next == null -> if (ask.wanted()) ask.onAnswer(result)
                next.request == ask.request -> next.onAnswer(result)
                else -> go(next)
            }
        }
    }

    companion object {
        val shared = LegTurn { request, onAnswer -> HoldMyTrackApi.pathLeg(request, onAnswer) }
    }
}
