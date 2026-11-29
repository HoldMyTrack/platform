package dev.holdmytrack.android.sync

/**
 * What the Sync tab lists and offers, as values (`apps/docs/SPEC.md` FR-3.2, FR-3.4).
 * Sent and not landed yet ([inFlight]): the server knows such a session and a recording is off
 * the phone, so neither is in [SyncCandidates.listed]; they're listed from [SyncProgress]
 * instead, never tickable, and not drawn, since each is drawn as itself once it lands. A
 * recording is listed while it's on the phone, and never tickable either: it sends itself
 * ([RecordingSends]).
 */
data class SyncList(
    /** Everything waiting, hidden or not, and what's on its way, newest first. */
    val everything: List<Candidate>,
    /** What the list shows: hidden rows only with Show hidden, and only the chosen types. */
    val shown: List<Candidate>,
    /** What the map draws dashed. */
    val drawn: List<Candidate>,
    /** What Select all and the count offer: shown Health Connect sessions, not hidden, not on
     *  their way. */
    val tickable: List<Candidate>,
    /** What Sync sends: tickable and ticked. */
    val sendable: List<Candidate>,
    /** What another row can be a double of: not hidden, not on its way. */
    val offered: List<Candidate>,
) {
    companion object {
        /** Select all: every [tickable] key ticked, or, when every one is already, none of them.
         *  A tick on a row not shown stays (`testdata/client-rules/sync-select-all.json`). */
        fun toggledAll(ticked: Set<String>, tickable: List<String>): Set<String> =
            if (tickable.all { it in ticked }) ticked - tickable.toSet() else ticked + tickable

        fun of(
            sessions: List<Candidate>,
            known: Set<String>,
            recordings: List<Candidate>,
            hidden: Set<String>,
            showHidden: Boolean,
            types: Set<String>,
            inFlight: List<Candidate>,
            ticked: Set<String>,
        ): SyncList {
            val onItsWay = inFlight.mapTo(HashSet()) { it.key }
            fun withInFlight(listed: List<Candidate>) = (listed + inFlight).distinctBy { it.key }.sortedByDescending { it.startedAt }
            val everything = withInFlight(SyncCandidates.listed(sessions, known, recordings, hidden, showHidden = true))
            val shown = withInFlight(SyncCandidates.listed(sessions, known, recordings, hidden, showHidden))
                .filter { types.isEmpty() || it.trackType in types }
            val tickable = shown.filter { !it.isRecording && it.key !in hidden && it.key !in onItsWay }
            return SyncList(
                everything = everything,
                shown = shown,
                drawn = shown.filterNot { it.key in onItsWay },
                tickable = tickable,
                sendable = tickable.filter { it.key in ticked },
                offered = everything.filter { it.key !in hidden && it.key !in onItsWay },
            )
        }
    }
}