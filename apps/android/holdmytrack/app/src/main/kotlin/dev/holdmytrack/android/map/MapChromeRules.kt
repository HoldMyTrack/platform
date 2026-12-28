package dev.holdmytrack.android.map

import dev.holdmytrack.android.panel.PanelTab

/** The map's notices, most important first: when two apply, the earlier stays up. */
enum class MapNotice { MAP_FAILED, UNREACHABLE, BASEMAP_UNREACHABLE, SATELLITE_FAILED, CHECKING, EMPTY, CAPPED }

/**
 * Which of the map's controls and notices show, as plain values `MapFragment` renders.
 * `sessionReady` is the session confirmed and the mode toggle shown once (`syncSession`).
 */
object MapChromeRules {
    /** Normal mode, session ready: when the sheet and its editors have the map. Plans doesn't wait
     *  for the session, since its list is kept on the phone to open without signal. */
    fun normalMode(sessionReady: Boolean, mode: MapMode, tab: PanelTab): Boolean =
        (sessionReady || tab == PanelTab.PLANS) && mode == MapMode.NORMAL

    /** The mode toggle: the Tracks tab's, hidden while editing. */
    fun modeBarShown(editOpen: Boolean, tab: PanelTab): Boolean =
        tab == PanelTab.TRACKS && !editOpen

    /** The mode the map shows: the one picked on the Tracks tab there, Normal on the others,
     *  whose sheet and tracks are Normal mode's; back on Tracks, the pick comes back. */
    fun tabMode(picked: MapMode, tab: PanelTab): MapMode = if (tab == PanelTab.TRACKS) picked else MapMode.NORMAL

    /** Whether a tap on [tapped]'s button while [current] is on opens Fog's level menu: a tap on
     *  Fog while it's on. */
    fun fogMenuOnTap(tapped: MapMode, current: MapMode): Boolean = tapped == MapMode.FOG && current == MapMode.FOG

    /** The tab the bottom bar's [asked] switches the panel to from [current], or null for none:
     *  Tracks on Tracks changes nothing, so a sheet left open stays open. */
    fun tabRequest(current: PanelTab, asked: PanelTab): PanelTab? =
        if (asked == PanelTab.TRACKS && current == PanelTab.TRACKS) null else asked

    /** The mode carried through a recreation, by name; Normal for none or one this build lacks. */
    fun restoredMode(saved: String?): MapMode = MapMode.entries.firstOrNull { it.name == saved } ?: MapMode.NORMAL

    /** "Your map is still being updated…" (`docs/SPEC.md` FR-4.2), in Fog while coverage
     *  is rendering. */
    fun coverageNoticeShown(rendering: Boolean, mode: MapMode, sessionReady: Boolean): Boolean =
        rendering && mode != MapMode.NORMAL && sessionReady

    /** The rail (Layers, Find my location) and the place search, hidden while an editor is open,
     *  but for one [drawing] or editing a route, which finds its way by them. */
    fun railShown(editing: Boolean, drawing: Boolean = false): Boolean = !editing || drawing

    /** The bottom bar and the record button over it, gone while the Edit window, the Private
     *  location editor or the image export has the screen: a tab or a recording would start
     *  under it. */
    fun bottomBarShown(editOpen: Boolean, privacyEditing: Boolean, exportOpen: Boolean): Boolean =
        !editOpen && !privacyEditing && !exportOpen

    /** Whether rows are being checked in view, so Back unchecks them: the sheet up on the Tracks
     *  tab, no Edit window. */
    fun selectionShown(sheetVisible: Boolean, selecting: Boolean, tab: PanelTab, editOpen: Boolean): Boolean =
        sheetVisible && selecting && tab == PanelTab.TRACKS && !editOpen

    /** The list's summary at the sheet's head: the Tracks tab's, in Normal mode, unless the
     *  toolbar has the head. */
    fun summaryShown(normal: Boolean, tab: PanelTab, showsActions: Boolean): Boolean =
        normal && tab == PanelTab.TRACKS && !showsActions

    /** The sheet: Normal mode's, hidden while an editor has the screen. */
    fun sheetShown(normal: Boolean, editing: Boolean): Boolean = normal && !editing

    /** Whether [next] may replace the notice up: a less important one never replaces a more important one. */
    fun noticeReplaces(current: MapNotice?, next: MapNotice): Boolean = current == null || current.ordinal >= next.ordinal

    /** The empty notice points a real account with nothing on the map at Sync, until this phone
     *  closes it for the account. The demo account has history and can't sync. */
    fun emptyNoticeShown(empty: Boolean, demo: Boolean, closed: Boolean): Boolean = empty && !demo && !closed

    /** Whether the map draws the routes through the Tracks tab's filters on [tab]: not on
     *  Library, its Sync or Plans, where it shows every track (`testdata/client-rules/map-tracks-filters.json`). */
    fun tracksFiltersApply(tab: PanelTab): Boolean = tab == PanelTab.TRACKS || tab == PanelTab.TRIPS

    /** Whether the map draws the Focused and Checked tracks bold on [tab]: not on Plans, where
     *  the tracks keep their usual look under the plans. */
    fun tracksBold(tab: PanelTab): Boolean = tab != PanelTab.PLANS

    /** Whether the map draws the Focused track's pace bands on [tab]: not on Sync, whose picked
     *  recording has its own, nor on Plans. */
    fun bandsShown(tab: PanelTab): Boolean = tab != PanelTab.SYNC && tab != PanelTab.PLANS

    /** Whether a tap on the map focuses or checks tracks on [tab], and clears the focus off
     *  them: not on Library, where it would change the Tracks tab's unseen, nor on Sync or
     *  Plans, whose taps pick recordings and plans (`testdata/client-rules/map-tap-focuses-track.json`). */
    fun tapFocusesTrack(tab: PanelTab): Boolean = tab == PanelTab.TRACKS || tab == PanelTab.TRIPS

    /** The track whose photos the map shows on [tab], of the Focused one: none on Plans, where no
     *  track is Focused. */
    fun photosFocus(tab: PanelTab, focused: String?): String? = focused.takeIf { tracksBold(tab) }

    /** The empty and capped notices step aside on Library, Sync and Plans, whose lists aren't the
     *  area's; failures stay up. */
    fun noticeShown(kind: MapNotice?, tab: PanelTab): Boolean =
        kind != null && ((kind != MapNotice.EMPTY && kind != MapNotice.CAPPED) || tab == PanelTab.TRACKS || tab == PanelTab.TRIPS)
}
