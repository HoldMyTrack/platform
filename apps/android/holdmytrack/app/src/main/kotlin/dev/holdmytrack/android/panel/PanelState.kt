package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.Track

/**
 * What the Tracks panel and the map agree on: the date range's tracks, the two
 * filters, the checked group, the one selected (focused) track, and the tracks hidden for
 * the session. The web keeps the same state in `apps/web/src/map/MapView.tsx`, its rules in
 * `selection.ts`. Plain data and rules, no views, so it's what the unit tests exercise.
 *
 * Selection and the checked group take turns (`apps/docs/SPEC.md` FR-2.7):
 * outside selecting, tapping a row or a track *selects* it — at most one, bold on the map, flown
 * to. Checking a row — its tile, or a long press — starts selecting, the selected one joining
 * the group, and the list is selecting for exactly as long as anything is checked.
 */
class PanelState {

    var tracks: List<Track> = emptyList()
        private set

    var checked: Set<String> = emptySet()
        private set

    /** The selected track, if any. */
    var focused: String? = null
        private set

    /** Tracks the user hid from the map with the toolbar's Show/Hide — this session only, as
     *  on the web: never sent to the server, and cleared by a new date range. */
    var hidden: Set<String> = emptySet()
        private set

    var excludedTypes: Set<String> = emptySet()
        private set

    var distanceFilter: DistanceRange? = null
        private set

    /** Whether the list is selecting: anything checked. Off, a row's tap selects it, as the
     *  map's tap on its track does; on, a tap checks or unchecks it. */
    val selecting: Boolean
        get() = checked.isNotEmpty()

    /** What the map draws bold ([PanelRules.boldIds]). */
    val highlighted: Set<String>
        get() = PanelRules.boldIds(checked, focused)

    /** A fresh list for the same range — after a sync or an edit. Selection, the group and the
     *  hidden set keep whatever of theirs still exists. */
    fun setTracks(next: List<Track>) {
        tracks = next
        val ids = next.mapTo(HashSet()) { it.id }
        checked = checked intersect ids
        hidden = hidden intersect ids
        if (focused !in ids) focused = null
    }

    /** A Trip opened or closed changes which rows exist, so everything built against the old ones
     *  goes; a stale Distance band in particular could exclude everything. */
    fun startOver() {
        checked = emptySet()
        focused = null
        hidden = emptySet()
        excludedTypes = emptySet()
        distanceFilter = null
    }

    /** A list that didn't load leaves the rows there were: a group or selection restored with no
     *  rows yet goes, so Back and the toolbar don't act on tracks nobody can see. */
    fun listFailed() {
        val ids = tracks.mapTo(HashSet()) { it.id }
        checked = checked intersect ids
        if (focused !in ids) focused = null
    }

    /** What a recreation carries: everything but the tracks, which the next list brings
     *  back and prunes these against ([setTracks]). */
    data class Saved(
        val checked: Set<String>,
        val focused: String?,
        val hidden: Set<String>,
        val excludedTypes: Set<String>,
        val distanceFilter: DistanceRange?,
    ) {
        /** Without a Checked or Hidden set over [MAX_SAVED_IDS]: the saved state crosses Binder,
         *  whose transaction limit a group of thousands of ids, beside MapLibre's own, can pass. */
        fun capped(): Saved = copy(
            checked = checked.takeIf { it.size <= MAX_SAVED_IDS }.orEmpty(),
            hidden = hidden.takeIf { it.size <= MAX_SAVED_IDS }.orEmpty(),
        )

        companion object {
            const val MAX_SAVED_IDS = 500

            /** From a saved state's values; null when [checked] is, as a state without the panel's
             *  has, and a Distance band only with both ends. */
            fun of(
                checked: List<String>?,
                focused: String?,
                hidden: List<String>?,
                excludedTypes: List<String>?,
                distanceMin: Double?,
                distanceMax: Double?,
            ): Saved? {
                checked ?: return null
                val band = if (distanceMin != null && distanceMax != null) DistanceRange(distanceMin, distanceMax) else null
                return Saved(checked.toSet(), focused, hidden.orEmpty().toSet(), excludedTypes.orEmpty().toSet(), band)
            }
        }
    }

    fun save() = Saved(checked, focused, hidden, excludedTypes, distanceFilter)

    fun restore(saved: Saved) {
        checked = saved.checked
        focused = saved.focused
        hidden = saved.hidden
        excludedTypes = saved.excludedTypes
        distanceFilter = saved.distanceFilter
    }

    /** The rows the panel lists: the range's tracks narrowed by TYPE and DISTANCE. */
    val listed: List<Track>
        get() = tracks.filter { TrackFacets.passesFilters(it, excludedTypes, distanceFilter) }

    /** Every track the map shouldn't paint: filtered out, hidden, or Pending — all the same
     *  answer for the map (don't draw it, don't fly to it). Pending isn't folded into [hidden],
     *  so the user's own Show/Hide survives the reprocess. */
    /** What the map leaves out on the Tracks tab, whose rows and list the camera moves start
     *  from; the map itself asks [mapHidden] with the tab's answer. */
    val mapHidden: Set<String>
        get() = mapHidden(filtered = true)

    /** What the map leaves out: Pending and Hidden tracks, and with [filtered] those the Type and
     *  Distance filters take out (MapChromeRules.tracksFiltersApply). */
    fun mapHidden(filtered: Boolean): Set<String> = tracks.filter {
        it.pending || it.id in hidden || (filtered && !TrackFacets.passesFilters(it, excludedTypes, distanceFilter))
    }.mapTo(HashSet()) { it.id }

    /** What the toolbar acts on ([PanelRules.targetIds]). */
    val targetIds: Set<String>
        get() = PanelRules.targetIds(checked, focused)

    /** [targetIds]' rows among the ones listed — none when every one is filtered out, which
     *  disables the toolbar the same as having no target at all. */
    val targets: List<Track>
        get() {
            val ids = targetIds
            return listed.filter { it.id in ids }
        }

    /** Selects [id] alone — which ends selecting, as the two never show at once. */
    fun focus(id: String) {
        checked = emptySet()
        focused = id
    }

    fun clearFocus() {
        focused = null
    }

    /** Checks [id], or unchecks it; true when it's now checked. The first check starts
     *  selecting, and the selected track, if any, joins the group rather than vanishing. */
    fun toggleChecked(id: String): Boolean {
        if (id in checked) {
            checked = checked - id
            return false
        }
        if (checked.isEmpty()) focused?.let { checked = checked + it }
        focused = null
        checked = checked + id
        return true
    }

    /** The master checkbox from unchecked or partial: every row listed — not the ones
     *  filtered out of sight. */
    fun checkAll() {
        checked = listed.mapTo(HashSet()) { it.id }
    }

    fun clearChecked() {
        checked = emptySet()
    }

    /** Checks every listed row that isn't and unchecks every one that is; a checked row
     *  filtered out of sight is dropped rather than kept checked where it can't be seen. */
    fun invertChecked() {
        checked = listed.filter { it.id !in checked }.mapTo(HashSet()) { it.id }
    }

    /** The toolbar's Show/Hide over its target ([PanelRules.toggledVisibility]). */
    fun toggleTargetVisibility() {
        hidden = PanelRules.toggledVisibility(hidden, targetIds)
    }

    /** A toggle, so a type is always one tap from coming back without "Reset filters". */
    fun toggleType(type: String) {
        excludedTypes = if (type in excludedTypes) excludedTypes - type else excludedTypes + type
        dropFilteredChecks()
    }

    /** The TYPE dropdown's "All types": only ever re-includes everything. */
    fun includeAllTypes() {
        excludedTypes = emptySet()
    }

    /** Null is "any distance" — the band at the list's own ends is stored as null, so it
     *  doesn't count as an active filter. */
    fun setDistanceFilter(next: DistanceRange?) {
        distanceFilter = next
        dropFilteredChecks()
    }

    /** A checked row the filters now hide is unchecked, as Invert drops one: the toolbar acts
     *  only on rows the list shows. */
    private fun dropFilteredChecks() {
        val ids = listed.mapTo(HashSet()) { it.id }
        checked = checked intersect ids
    }

    fun resetFilters() {
        excludedTypes = emptySet()
        distanceFilter = null
    }

    val hasActiveFilters: Boolean
        get() = excludedTypes.isNotEmpty() || distanceFilter != null
}
