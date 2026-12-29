package dev.holdmytrack.android

import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import android.content.Intent
import android.graphics.RectF
import android.os.Bundle
import android.util.Log
import android.view.View
import dev.holdmytrack.android.draw.AimMap
import dev.holdmytrack.android.draw.DrawController
import dev.holdmytrack.android.draw.DrawKind
import dev.holdmytrack.android.imports.FileImports
import dev.holdmytrack.android.export.ExportController
import dev.holdmytrack.android.map.FogPlaces
import dev.holdmytrack.android.map.BasemapStatus
import dev.holdmytrack.android.map.BasemapWatch
import dev.holdmytrack.android.map.BoxUnion
import dev.holdmytrack.android.map.CameraFramer
import dev.holdmytrack.android.map.CameraMoves
import dev.holdmytrack.android.map.ChromeInsets
import dev.holdmytrack.android.map.CoverageController
import dev.holdmytrack.android.map.DataRefresh
import dev.holdmytrack.android.map.EmptyNoticeDismissal
import dev.holdmytrack.android.map.LayersController
import dev.holdmytrack.android.map.LocateController
import dev.holdmytrack.android.map.MapChromeRules
import dev.holdmytrack.android.map.MapLayers
import dev.holdmytrack.android.map.MapLayersDoc
import dev.holdmytrack.android.map.MapLayersSource
import dev.holdmytrack.android.map.MapMode
import dev.holdmytrack.android.map.MapNotice
import dev.holdmytrack.android.map.MapOverlays
import dev.holdmytrack.android.map.MapSession
import dev.holdmytrack.android.map.ModeBar
import dev.holdmytrack.android.map.ModeBarState
import dev.holdmytrack.android.map.NoticePanel
import dev.holdmytrack.android.map.PaceBands
import dev.holdmytrack.android.map.AreaController
import dev.holdmytrack.android.map.SatelliteStatus
import dev.holdmytrack.android.map.SatelliteWatch
import dev.holdmytrack.android.map.SessionGate
import dev.holdmytrack.android.map.SheetChrome
import dev.holdmytrack.android.map.PlaceSearchController
import dev.holdmytrack.android.map.SpotsController
import dev.holdmytrack.android.map.StyleMetadata
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.Track
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.panel.TracksPanel
import dev.holdmytrack.android.panel.TrackTypes
import dev.holdmytrack.android.panel.EditTrackWindow
import dev.holdmytrack.android.panel.EditController
import dev.holdmytrack.android.panel.PanelState
import dev.holdmytrack.android.panel.PanelStateBundle
import dev.holdmytrack.android.panel.PanelTab
import dev.holdmytrack.android.panel.TrackDownload
import dev.holdmytrack.android.panel.LibraryTab
import dev.holdmytrack.android.panel.PlansTab
import dev.holdmytrack.android.panel.PrivateLocationEditor
import dev.holdmytrack.android.panel.SyncTab
import dev.holdmytrack.android.photos.PhotosController
import dev.holdmytrack.android.plans.PlanRules
import dev.holdmytrack.android.plans.PlanShare
import dev.holdmytrack.android.plans.PlansController
import dev.holdmytrack.android.recording.FollowRules
import dev.holdmytrack.android.recording.RecordedPoint
import dev.holdmytrack.android.recording.RecordingController
import dev.holdmytrack.android.recording.RecordingService
import dev.holdmytrack.android.sync.SyncCandidatesController
import dev.holdmytrack.android.sync.SyncProgress
import dev.holdmytrack.android.tour.TourEvent
import dev.holdmytrack.android.tour.TourMenu
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

/**
 * The map: the served basemap, the session the user layers need, and the Normal / Fog of War
 * toggle floating top-start, as on the web (`apps/web/src/map/MapView.tsx`).
 *
 * In Normal mode the Tracks sheet (`panel/TracksPanel`) lists the visible area's
 * tracks under Dates (`docs/SPEC.md` FR-5.11, FR-5.12, [AreaController]). On the Trips tab
 * one Trip is open, and the tracks and the list are its tracks only
 * ([AreaController.enterTrip]). On those two tabs, tapping a track focuses it and tapping
 * empty map clears the focus. On the Plans tab a tap focuses a plan, and on Tracks the pinned
 * plan's line opens that tab ([PlansController]).
 *
 * GPS recording is controlled from here: the record button in `MainActivity`'s bottom bar taps
 * to start, pause and resume, and a two-second hold stops (`RecordingService` does the rest; its
 * notification's Stop is confirmed here). The live track is drawn over every mode
 * (`MapOverlays.updateLiveTrack`), and on the Tracks tab the camera follows the latest fix until
 * the user moves it (`recording/FollowRules`).
 *
 * `MainActivity` adds it only with a session. MapLibre's `MapView` lifecycle is forwarded from
 * this fragment's callbacks.
 */
class MapFragment : Fragment(R.layout.fragment_map) {

    /**
     * What [onViewCreated] builds on the view, held together: null before it and after
     * [onDestroyView], never half-built. A part built early that calls one built later reaches it
     * through [views], which is set once every part exists, so no call site checks a single part.
     */
    private class Views(
        val mapView: MapView,
        val topChrome: View,
        /** The notice over the top row. */
        val notices: NoticePanel,
        /** Whether the session lets the map show the user's layers. */
        val gate: SessionGate,
        /** The Normal / Fog toggle and what it says about the mode. */
        val modes: ModeBar,
        val fogPlaces: FogPlaces,
        /** The Tracks sheet, the list's summary at its head. */
        val sheet: View,
        /** The map image export's viewfinder, from the rail's camera. */
        val export: ExportController,
        val panel: TracksPanel,
        val camera: CameraFramer,
        /** The list for the session's area under Dates or its Trip, Dates' sheet and the cap. */
        val area: AreaController,
        val refresh: DataRefresh,
        val sheetChrome: SheetChrome,
        /** The Edit window and the Private location editor along the bottom of the map. */
        val edit: EditController,
        /** The drawing editor, there too. */
        val draw: DrawController,
        /** The chrome's and MapLibre's controls' margins against the system bars and the panels. */
        val chrome: ChromeInsets,
        val basemap: BasemapWatch,
        val imagery: SatelliteWatch,
    ) {
        val editWindow: EditTrackWindow get() = edit.window

        /** The map under the dot of the editor open, if it's one with a dot. */
        val aim: AimMap? get() = if (draw.isOpen) draw.aim else edit.aim.takeIf { edit.editingTrackId != null }
    }

    private var views: Views? = null

    private val panelState = PanelState()

    /** Fog and every tile kept current with the account's renders and tile version. */
    private val coverage = CoverageController(
        style = { style?.takeIf { overlaysAttached } },
        dates = { session.dates },
        refetchLayers = ::fetchLayers,
        onRenderingChanged = { views?.modes?.renderCoverage() },
    )

    /** The selected track's pace bands. */
    private val bands = PaceBands(
        panelState,
        style = { style?.takeIf { overlaysAttached } },
        tabShows = { MapChromeRules.bandsShown(tab) },
        mapHidden = { panelState.mapHidden(filtersApply) },
        onShown = { colors, count -> views?.panel?.setBands(colors, count) },
        // A reprocess can move a photo along its track, or take its stretch away.
        onRefetch = { photos.refresh(force = true) },
    )

    /** A View on map ([viewOnMap]), the track and its day, waiting for
     *  the session to be confirmed. */
    private var viewOnMapRequest: Pair<String, String>? = null

    /** Something the Sync tab sent has landed, whichever tab shows: the list, its days and the
     *  tiles catch up. Until then its job is only queued, with no row to show Pending. */
    private val syncProgressListener = SyncProgress.Listener(onChange = {}, onLanded = { onSyncedFromPhone() })

    /** An uploaded file became a track, whichever tab shows: the map and Library catch up, and an
     *  empty map frames it. */
    private val importLanded: () -> Unit = {
        views?.let { v ->
            v.refresh.afterUpload()
            v.panel.libraryTab.refresh()
            if (v.notices.shown == MapNotice.EMPTY) v.camera.openAgain { v.area.followArea() }
        }
    }
    /** The area and Dates or the Trip the list and tracks show, and whether the camera moves next. */
    private val session = MapSession(panelState)
    private var imageryStatus = SatelliteStatus.LOADING
    private val tripId: String? get() = session.tripId

    /** Set on every resume, since Sync or a recording may have added days; `syncSession`
     *  reloads them once the session allows. */
    private var daysStale = false

    private var map: MapLibreMap? = null
    private var style: Style? = null
    /** The mode the map shows ([MapChromeRules.tabMode]): [pickedMode] on the Tracks tab, else Normal. */
    private var mode = MapMode.NORMAL

    /** The mode picked on the Tracks tab, which comes back there after Trips or Sync. */
    private var pickedMode = MapMode.NORMAL

    /** Whether the user layers are on the style (`syncSession`). */
    private var overlaysAttached = false

    /** The layers document for the style's flavor ([MapLayersSource]), once there is one. */
    private var layersDoc: MapLayersDoc.Doc? = null

    /** The style was loaded again because the layers document named another build: once each time
     *  the map comes on screen, so a server answering two builds can't loop. */
    private var styleReloaded = false

    /** Whether [layersDoc] was fetched beside the style now loading or loaded, rather than kept
     *  from before: only a fetched one says the style is old. */
    private var layersFetched = false

    /** Whether the map view is coming back from a recreation (rotation, theme, language) with
     *  the camera MapLibre saved, which the opening world view mustn't replace. */
    private var restoringCamera = false

    /** Whether `syncSession` has shown the mode toggle. Ending a recording mustn't show it
     *  before the session would have. */
    private var modeBarReady = false

    /** GPS recording: the record button, its status pill, the service binding and the camera's follow. */
    private val recording = RecordingController(
        this,
        onChanged = ::onRecordingChanged,
        tab = { tab },
        drawing = ::drawing,
        styleLoaded = { style != null },
        map = { map },
        showMap = { host?.showMap() },
        closeSearch = { closeSearch() },
    )

    /** What the Sync tab has the map draw. */
    private val syncCandidates = SyncCandidatesController(style = { style?.takeIf { overlaysAttached } })

    /** The account's plans: all drawn on the Plans tab, the pinned one on the Tracks tab. */
    private val plans = PlansController(
        context = { context },
        style = { style },
        tab = { tab },
        onChanged = { views?.panel?.plansTab?.render() },
    )

    /** Made with the fragment, whose lifecycle a download waits on. */
    private val planShare = PlanShare(this)

    /** The last tab the bottom bar asked for before the panel was built, shown once it is as if
     *  it had been there ([show]); a tab set on the map since drops it. */
    private var pendingTab: PanelTab? = null

    /** Photos on the map: the scope's markers, their popup and the photo editor's picker. */
    private val photos = PhotosController(
        this,
        focused = { MapChromeRules.photosFocus(tab, panelState.focused) },
        map = { map },
        editWindow = { views?.editWindow },
        mode = { mode },
        tripId = { tripId },
        mapHidden = { panelState.mapHidden(filtersApply) },
        frame = { box, maxZoom -> views?.camera?.flyTo(box, maxZoom) },
        onPopupOpening = {
            spots.closePopup()
            views?.fogPlaces?.close()
        },
    )

    /** Find my location's dot and tracking camera. */
    private val locate = LocateController(
        this,
        map = { map },
        style = { style },
        onMoved = { views?.camera?.moved() },
        onFollow = { recording.onEvent(FollowRules.Event.LOCATE) },
        aim = { views?.aim?.let { it::aimAt } },
    )

    /** Points of interest: the shown places, their badges and popup, and capture mode. */
    private val spots = SpotsController(this, map = { map }, style = { style?.takeIf { overlaysAttached } }, frame = { views?.camera?.flyTo(it) })
    private val search = PlaceSearchController(
        map = { map },
        style = { style?.takeIf { overlaysAttached } },
        fly = { box, landed -> views?.aim?.aimAt(box) ?: views?.camera?.flyTo(box, onLanded = landed) },
        followArea = { views?.area?.followArea() },
        chrome = { listOfNotNull(views?.topChrome, views?.sheet, view?.findViewById(R.id.draw_window), view?.findViewById(R.id.edit_window)) },
    )

    /** The style's flavor and language, the Layers menu's roads, paths and satellite, and the Places menu's places. */
    private val layers = LayersController(this, spots, style = { style }, attached = { overlaysAttached }, mode = { mode }, onSatelliteSwitched = ::onSatelliteSwitched)

    /** The window this map is a tab of; null while the fragment is detached. */
    private val host get() = activity as? MainActivity

    /** The bottom bar's Trips: the panel's Trips tab. */
    fun showTrips() = show(PanelTab.TRIPS)

    /** Library › Sync: the panel's Sync tab, in Normal mode, where the sheet is. */
    fun showSync() = show(PanelTab.SYNC)

    /** The bottom bar's Library: the panel's Library tab. */
    fun showLibrary() = show(PanelTab.LIBRARY)

    /** You › Plans: the panel's Plans tab. */
    fun showPlans() {
        // Past tabRequest, which has nothing to do for the tab already showing.
        views?.panel?.showPlans() ?: show(PanelTab.PLANS)
    }

    /** Library by date added, once its tab shows. */
    fun showRecentlyAdded() {
        views?.panel?.libraryTab?.showRecentlyAdded()
    }

    /** Trips' list and inbox read again: the tab shown again by itself reads nothing. */
    fun refreshTrips() {
        views?.panel?.tripsTab?.refresh()
    }

    /** Whether a track's reprocess is being waited for. */
    val pendingWaited: Boolean get() = views?.area?.pending?.waiting == true

    /** The recordings waiting, as the bar's Library badge counts them, on Library's +. */
    fun setSyncWaiting(waiting: Int) {
        views?.panel?.libraryTab?.setSyncWaiting(waiting)
    }

    /** Download, Library's and the toolbar's, made with the fragment: the save screen's launchers can't be
     *  registered later. */
    private val trackDownload = TrackDownload(this)

    /**
     * The Privacy screen's Add a location ([PrivateLocationEditor.NEW]) or one of its rows: the
     * editor on the map, in Normal mode.
     */
    fun editPrivateLocation(id: String) {
        val edit = views?.edit ?: return
        // The editor brings its place into view, which ends following a recording.
        recording.onEvent(FollowRules.Event.FLOWN)
        if (pickedMode != MapMode.NORMAL) pickMode(MapMode.NORMAL)
        edit.privacy.start(id)
        edit.privacy.onStyleReady()
    }

    /** The place search out of the way of what the map shows next, its text and pin kept. */
    fun closeSearch() = search.close()

    /** The bottom bar's Tracks: the panel's Tracks tab, collapsed. */
    fun showTracks() = show(PanelTab.TRACKS)

    /** The bottom bar's [tab] on the panel ([MapChromeRules.tabRequest]), or queued until the
     *  panel is built. */
    private fun show(tab: PanelTab) {
        val panel = views?.panel ?: run {
            pendingTab = tab
            return
        }
        when (MapChromeRules.tabRequest(panel.tab, tab)) {
            PanelTab.TRACKS -> panel.showTracks()
            PanelTab.TRIPS -> panel.showTrips()
            PanelTab.SYNC -> panel.showSync()
            PanelTab.LIBRARY -> panel.showLibrary()
            PanelTab.PLANS -> panel.showPlans()
            null -> Unit
        }
    }

    /** Which panel tab shows, for the bottom bar's Trips mark. Null without the view. */
    val panelTab: PanelTab? get() = views?.panel?.tab

    /** The tab showing, Tracks without the view. */
    private val tab: PanelTab get() = panelTab ?: PanelTab.TRACKS

    /** Whether the map draws through the Tracks tab's filters on the tab showing. */
    private val filtersApply: Boolean get() = MapChromeRules.tracksFiltersApply(tab)

    /** The tracks the map draws bold on the tab showing. */
    private val highlighted: Set<String> get() = if (MapChromeRules.tracksBold(tab)) panelState.highlighted else emptySet()

    // What the tour (tour/TourController, through MainActivity) reads and holds on the map.
    val tourMode: MapMode? get() = if (modeBarReady) pickedMode else null
    fun setTourMode(next: MapMode) = pickMode(next)
    val sheetOpen: Boolean get() = views?.panel?.expanded == true
    fun setSheetOpen(open: Boolean) {
        views?.panel?.setExpanded(open)
    }
    /** The tour holds a map menu open, or lets go of it. */
    fun holdMenu(menu: TourMenu, open: Boolean) = when (menu) {
        TourMenu.LAYERS -> layers.hold(open)
        TourMenu.PLACES -> layers.holdPlaces(open)
        TourMenu.FOG_LEVEL -> views?.modes?.holdFogLevel(open) ?: Unit
    }
    val layersMenu: View? get() = layers.menuContent
    val placesMenu: View? get() = layers.placesContent
    val fogLevelMenu: View? get() = views?.modes?.fogLevelContent

    /** Every map menu closed: their popups are windows of their own, outliving the view and drawn over the export. */
    private fun dismissMenus() {
        layers.dismiss()
        views?.modes?.dismissFogLevel()
    }
    val mapLibre: MapLibreMap? get() = map
    val tourBlocked: Boolean get() = !modeBarReady || isRecording() || editOpen() || privacyEditing()

    /** Whether the Edit window or the drawing editor is open over the map. */
    private fun editOpen() = views?.editWindow?.isOpen == true || drawing()

    /** Whether a route is being drawn or edited, with the map's own controls to find the way by. */
    private fun drawing() = views?.aim != null

    /** The fragment's own views, found the way an Activity finds its own. */
    private fun <T : View> findViewById(id: Int): T = requireView().findViewById(id)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Before the panel is built, so its first render and the map's first filter have it.
        savedInstanceState?.let(PanelStateBundle::restore)?.let(panelState::restore)

        val topChrome = findViewById<View>(R.id.top_chrome)
        val notices = NoticePanel(
            findViewById(R.id.map_notice),
            tab = { tab },
        )
        val gate = SessionGate(this, notices, onChecked = ::syncSession)
        val fogPlaces = FogPlaces(view.findViewById(R.id.fog_place_popup), style = { style?.takeIf { overlaysAttached } }) { topChrome.bottom }
        val modes = ModeBar(
            view,
            onPick = { picked ->
                pickMode(picked)
                host?.tour?.notice(TourEvent.Mode(picked))
            },
            levels = { style?.let(MapLayers::levels).orEmpty() },
            zoom = { map?.cameraPosition?.zoom },
            onLock = { locked, zoomTo ->
                MapLayers.update(style) { it.copy(fogLevel = locked) }
                zoomTo?.let { z -> map?.easeCamera(CameraUpdateFactory.zoomTo(z)) }
                views?.modes?.renderFogLevel()
                // A lock can change the level without moving the camera.
                fogPlaces.onCameraMove()
            },
        ) {
            ModeBarState(
                mode = mode,
                sessionReady = modeBarReady,
                editOpen = editOpen(),
                coverageRendering = coverage.rendering,
                tab = tab,
            )
        }
        layers.bind(view)
        spots.bind(view) { topChrome.bottom }
        search.bind(view, savedInstanceState)
        photos.bind(view) { topChrome.bottom }
        recording.bind(view)

        locate.bind(view)
        val sheet = findViewById<View>(R.id.tracks_sheet)
        val export = ExportController(
            view,
            map = { map },
            styleLoaded = { style != null },
            style = { style },
            layers = layers,
            prepare = ::prepareExportStyle,
            photos = photos::markersSnapshot,
            checked = { panelState.checked },
            tripId = { tripId },
            chrome = listOf(topChrome, sheet),
            onShown = { shown ->
                renderBottomBar()
                // In sight, as they're in the image, but a tap on one goes to the map.
                photos.setMarkersInteractive(!shown)
                if (shown) {
                    recording.onEvent(FollowRules.Event.EXPORT)
                    spots.closePopup()
                    photos.closePopup()
                    fogPlaces.close()
                    dismissMenus()
                } else {
                    // The sheet comes back only where it belongs: not in Fog.
                    renderSheet()
                }
            },
        )
        val syncTab = SyncTab(
            findViewById(R.id.panel_sync_content),
            requireActivity() as AppCompatActivity,
            scope = { viewLifecycleOwner.lifecycleScope },
            onCandidates = syncCandidates::set,
            onFrame = { candidates -> BoxUnion.of(candidates.map { it.bbox }.filter { it.isNotEmpty() })?.let { views?.camera?.flyTo(it) } },
            onSynced = ::onSyncedFromPhone,
            onWaitingChanged = { host?.refreshSyncBadge() },
            onDraw = { views?.draw?.startNew(DrawKind.TRACK) },
        )
        val libraryTab = LibraryTab(
            findViewById(R.id.panel_library_content),
            this,
            scope = { viewLifecycleOwner.lifecycleScope },
            download = trackDownload,
            onOpen = { track -> host?.let { MainActivity.viewOnMap(it, track.id, LibraryTab.day(track)) } },
            onDeleted = { views?.refresh?.afterDelete(it) },
            onSync = { host?.showTab(MainActivity.Tab.SYNC) },
            onShown = { host?.refreshSyncBadge() },
        )
        plans.restore(savedInstanceState)
        val panel = TracksPanel(
            sheet,
            panelState,
            onMapChanged = ::applyTrackFilter,
            onFly = { views?.camera?.flyTo(it) },
            onEdit = ::openEditWindow,
            onDeleted = { views?.refresh?.afterDelete(it) },
            onTabChanged = { tab ->
                // Leaving the Trips tab closes its Trip.
                if (tab != PanelTab.TRIPS && tripId != null) views?.area?.exitTrip()
                // Trips and Sync are Normal mode's; the Tracks tab gets its pick back.
                applyTabMode()
                // Library's map shows every track; the Tracks tab's filters come back with it.
                MapOverlays.setTracksFiltered(style?.takeIf { overlaysAttached }, filtersApply, session.dates)
                applyTrackFilter()
                plans.draw()
                // The summary is the Tracks tab's; renderSheet renders Privacy too.
                renderSheet()
                // The empty and capped notices are about the area's list, so they step aside off it.
                notices.render()
                // What's already synced steps aside for what's on offer.
                style?.takeIf { overlaysAttached }?.let { MapOverlays.setSyncing(it, tab == PanelTab.SYNC, mode) }
                // The bottom bar's Trips is this tab, so the bar follows it.
                host?.onPanelTabChanged(tab)
                // Following is the Tracks tab's: back there the camera returns to the recording.
                recording.onTabChanged()
            },
            onOpenTrip = { views?.area?.enterTrip(it) },
            onCloseTrip = { views?.area?.exitTrip() },
            // A Trip just made opens straight away, on the Trips tab.
            onTripCreated = { trip -> views?.area?.enterTrip(trip.id) },
            onTripsChanged = {
                views?.area?.reloadList()
                // A Trip's photos change with its members.
                photos.refresh(force = true)
            },
            onRemovedFromTrip = { views?.refresh?.afterRemovedFromTrip(it) },
            // A copy can add nothing, so whether the map has history is asked again.
            onTripCopyArrived = {
                if (notices.shown == MapNotice.EMPTY) views?.let { v -> v.camera.openAgain { v.area.followArea() } }
                views?.refresh?.afterTripCopy()
            },
            onTripsWaiting = { host?.setTripsWaiting(it) },
            onSheetChanged = { views?.sheetChrome?.onSheetChanged() },
            syncTab = syncTab,
            libraryTab = libraryTab,
            plansTab = PlansTab(sheet, plans, planShare, onFocus = { plan ->
                views?.panel?.makeRoomForRow()
                focusPlan(plan)
            }, onNew = { views?.draw?.startNew(DrawKind.PLAN) }, onEdit = { views?.draw?.edit(it) }),
            download = trackDownload,
        )
        val camera = CameraFramer(view, panel, map = { map }, following = { recording.follows || drawing() }, tripOpen = { tripId != null }, emptyShown = { views?.notices?.shown == MapNotice.EMPTY }, sheetTop = { views?.area?.datesSheetTop() }, onEmpty = ::onEmptyChecked, onFlight = { recording.onEvent(FollowRules.Event.FLOWN) })
        val area = AreaController(
            this,
            sheet,
            session,
            panelState,
            panel,
            map = { map },
            style = { style?.takeIf { overlaysAttached } },
            framer = { camera },
            bands = bands,
            coverage = coverage,
            following = { recording.follows },
            onSelectionReset = ::applyTrackFilter,
            onCapped = { text -> if (text == null) notices.hide(MapNotice.CAPPED) else notices.show(MapNotice.CAPPED, text) },
        )
        val refresh = DataRefresh(area, session, panel, panelState, style = { style?.takeIf { overlaysAttached } }, coverage, bands, photos)
        val sheetChrome = SheetChrome(
            view,
            panel,
            normalMode = ::normalMode,
            sessionReady = { modeBarReady },
            mode = { mode },
            editOpen = ::editOpen,
            drawing = ::drawing,
            privacyEditing = ::privacyEditing,
            onSheetMoved = { views?.chrome?.applyAttributionMargin() },
            onRendered = {
                bands.render()
                renderPrivacy()
            },
            dismissLayers = layers::dismiss,
        )
        val mapView = findViewById<MapView>(R.id.map_view)
        val edit = EditController(
            view,
            panelState,
            panel = { panel },
            photos = photos,
            spots = spots,
            drawing = { views?.draw?.isOpen == true },
            map = { map },
            style = { style },
            attached = { style?.takeIf { overlaysAttached } },
            frame = { box, landed -> camera.flyTo(box, onLanded = landed) },
            onTakesCamera = ::giveCamera,
            onSteered = { locate.stopAiming() },
            openAreaCenterY = {
                val editor = findViewById<View>(R.id.private_editor)
                val top = findViewById<View>(R.id.top_bar).bottom
                val bottom = if (editor.isVisible) editor.top else mapView.height - if (sheet.isVisible) panel.peekHeight else 0
                (top + bottom) / 2f
            },
            onPrivateLocationsChanged = { views?.refresh?.afterPrivateLocations() },
            onWindowChanged = ::onEditWindowChanged,
            onPrivacyChanged = ::onPrivacyEditorChanged,
            onWindowClosed = ::onEditClosed,
        )
        val draw = DrawController(
            this,
            view,
            map = { map },
            style = { style },
            panel = { panel },
            plans = plans,
            spots = spots,
            frame = { box, landed -> camera.flyTo(box, onLanded = landed) },
            onTakesCamera = ::giveCamera,
            onChanged = { onEditWindowChanged(editOpen()) },
            onPlanSaved = ::focusPlan,
            free = { !isHidden && !editOpen() && !privacyEditing() && !export.isOpen && !search.isOpen },
            clear = { !isHidden && !editOpen() && !privacyEditing() && !export.isOpen },
            onSteered = { locate.stopAiming() },
        )
        val chrome = ChromeInsets(findViewById(R.id.map_root), findViewById(R.id.top_bar), topChrome, notices.view, sheet, panel) { map }
        // Failures are reported here rather than only in logcat: a style or tile fetch that
        // 404s leaves a plausible-looking blank map behind, with nothing on screen to say so.
        val basemap = BasemapWatch(mapView, ::onBasemap)
        val imagery = SatelliteWatch(mapView, isOn = { layers.satelliteOn }, onChange = ::onImagery)
        views = Views(
            mapView, topChrome, notices, gate, modes, fogPlaces, sheet, export, panel, camera, area, refresh,
            sheetChrome, edit, draw, chrome, basemap, imagery,
        )

        pendingTab?.let { tab ->
            pendingTab = null
            view.post { show(tab) }
        }
        chrome.restore(savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, sheetChrome.collapseOnBack)
        // Added after the sheet's, so it's asked first: Back ends selecting before it closes the sheet.
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, sheetChrome.endSelectingOnBack)
        // Asked after everything below, which opens over a capture and may hide its banner: Back closes that first.
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, spots.stopCaptureOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, edit.closeWindowOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, edit.closePrivacyOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, draw.closeOnBack)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, export.backCallback)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, search.closeOnBack)
        area.restore(savedInstanceState)
        // Carried through a recreation (a theme or language change), since the mode buttons
        // restore their own checked state and would otherwise show a mode the map isn't in.
        savedInstanceState?.let { pickedMode = MapChromeRules.restoredMode(it.getString(STATE_MODE)) }
        recording.restore(savedInstanceState)
        setMode(MapChromeRules.tabMode(pickedMode, panel.tab))

        chrome.install()
        if (savedInstanceState == null) {
            recording.handleIntent(requireActivity().intent)
            takeViewOnMap(requireActivity().intent)
        }

        // The camera comes back with the view; framing it again would undo where the user was.
        camera.framed = camera.framed || savedInstanceState?.getBoolean(STATE_FRAMED) == true
        camera.flownFirst = savedInstanceState?.getBoolean(STATE_FLOWN) == true
        restoringCamera = savedInstanceState != null && (camera.framed || camera.flownFirst)
        mapView.onCreate(savedInstanceState)
        edit.takeHandleDrags(mapView)

        mapView.addOnDidFailLoadingMapListener { error -> reportFailure(error) }

        mapView.getMapAsync { instance ->
            map = instance
            // A whole-world view is the honest starting camera until the session is verified
            // and the track extent is known; `CameraFramer.open` replaces it with the user's
            // own, and leaves it for an account with no geometry yet. Not over a camera a
            // recreation brought back.
            if (!restoringCamera) {
                instance.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(20.0, 0.0))
                    .zoom(1.0)
                    .build()
            }
            chrome.applyCompassMargin()
            chrome.applyAttributionMargin()
            mapView.post { chrome.enlargeAttributionTarget(mapView) }
            instance.addOnMapClickListener { point -> onMapTap(instance, point) }
            instance.addOnCameraMoveListener {
                spots.onCameraMove()
                photos.onCameraMove()
                views?.aim?.onCameraMove()
            }
            instance.addOnCameraIdleListener { photos.onCameraIdle() }
            spots.onMapReady(view, instance, layers.shownSpots())
            instance.addOnCameraIdleListener { spots.onCameraIdle() }
            // The list follows the map (AreaController).
            instance.addOnCameraIdleListener { area.onCameraIdle() }
            // The user's moves (CameraMoves); MapLibre reports Find my location's as the app's, so
            // it counts them itself (LocateController.onMoved).
            instance.addOnCameraMoveStartedListener { reason ->
                if (CameraMoves.byUser(reason)) {
                    camera.moved()
                    draw.aim.onGesture()
                    edit.aim.onGesture()
                }
            }
            recording.watchGestures(instance)
            // Fog's button names the level in view as the zoom changes; a picked place's popup follows.
            instance.addOnCameraMoveListener {
                modes.renderFogLevel()
                fogPlaces.onCameraMove()
            }
            loadStyle()
        }
    }

    /**
     * Loads the served style and puts the live track and, once the session allows, the user
     * layers on it. "Try again" re-runs it after a failed load. MapLibre's attribution control
     * must stay enabled: it renders the ODbL credit the basemap requires.
     *
     * The URL names the kept layers document's build, so MapLibre's cache answers with the style
     * that goes with it. [named] false leaves it out, for the cached style when that load fails.
     */
    private fun loadStyle(named: Boolean = true) {
        val instance = map ?: return
        val v = views ?: return
        style = null
        overlaysAttached = false
        layersFetched = false
        // The picked outline was the old style's; the new one starts with none.
        v.fogPlaces.close()
        // The layers document is fetched beside the style, so only the overlays wait for it.
        layersDoc = layersDoc?.takeIf { it.flavor == layers.flavor() } ?: MapLayersSource.last(requireContext(), layers.flavor())
        layers.styleBuild = layersDoc?.styleBuild?.takeIf { named && it.isNotEmpty() }
        fetchLayers()
        instance.setStyle(Style.Builder().fromUri(layers.styleUrl())) { loaded ->
            style = loaded
            views?.notices?.hide(MapNotice.MAP_FAILED)
            layers.onStyleLoaded(loaded)
            // The document can come first; onLayers then had no style to compare it with.
            if (reloadIfStale(loaded)) return@setStyle
            attachLive()
            syncSession()
            recording.render()
        }
    }

    /** The recording's group before the session allows the rest ([MapOverlays.attachLive]),
     *  with the recording so far on it. */
    private fun attachLive() {
        val loaded = style ?: return
        val doc = layersDoc ?: return
        if (overlaysAttached) return
        MapOverlays.attachLive(loaded, doc)
        recording.render()
        plans.draw()
        views?.draw?.onStyleReady()
        views?.edit?.onStyleReady()
    }

    /** Asks for the layers document again: at style load, and when the account's tile version
     *  moved ([CoverageController]). */
    private fun fetchLayers() {
        if (!Session.isSignedIn) return
        MapLayersSource.fetch(requireContext(), layers.flavor(), ::onLayers)
    }

    /**
     * Loads the style again if [loaded] is from another build than the layers document fetched
     * beside it ([StyleMetadata.isStale]), and says whether the two differ that way: MapLibre
     * hands over the style it cached before asking the server, so the first start after a deploy
     * gets the old one. Asked by whichever of the two arrives last.
     */
    private fun reloadIfStale(loaded: Style): Boolean {
        val v = view ?: return false
        if (!StyleMetadata.isStale(StyleMetadata.build(loaded), layersDoc?.styleBuild, layersFetched, styleReloaded)) return false
        styleReloaded = true
        // Posted: MapLibre forgets the callback of a setStyle made inside another's.
        v.post { loadStyle() }
        return true
    }

    /**
     * A layers document arrived: applied in place of the one on the map, or kept for [syncSession]
     * to attach. One from another build than the style's loads the style again ([reloadIfStale]).
     */
    private fun onLayers(doc: MapLayersDoc.Doc) {
        if (map == null || doc.flavor != layers.flavor()) return
        layersDoc = doc
        layersFetched = true
        val loaded = style ?: return
        if (reloadIfStale(loaded) || doc.styleBuild != StyleMetadata.build(loaded)) return
        if (overlaysAttached) {
            MapLayers.replace(loaded, doc)
        } else {
            attachLive()
            syncSession()
        }
    }

    /** A new intent to the host (`MainActivity.onNewIntent`): the notification's Stop, or the
     *  View on map from Library or a Sync row. */
    fun onNewIntent(intent: Intent) {
        recording.handleIntent(intent)
        takeViewOnMap(intent)
    }

    /** A View on map ([viewOnMap]): kept until the session is confirmed
     *  (`syncSession`); the opening camera is skipped, since this track is the view. */
    private fun takeViewOnMap(intent: Intent) {
        // A relaunch from recents replays the intent; it has been handled.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val id = intent.getStringExtra(MainActivity.EXTRA_VIEW_TRACK) ?: return
        val day = intent.getStringExtra(MainActivity.EXTRA_VIEW_DAY) ?: return
        viewOnMapRequest = id to day
        views?.camera?.framed = true
    }

    /** The stored credential checked again now, as a resume would: a web page of the You tab
     *  found the session over ([dev.holdmytrack.android.web.WebPageFragment]). */
    fun checkSession() = syncSession()

    /** Brings the map in line with the stored credential ([SessionGate]), on style load and on every resume. */
    private fun syncSession() {
        val v = views ?: return
        if (!v.gate.passes()) return
        TrackTypes.refresh()

        modeBarReady = true
        renderModeBar()
        if (daysStale) {
            daysStale = false
            v.area.reloadHistory()
            // Sync or a recording may have changed the area's tracks and an open Trip too.
            v.area.reloadList()
            v.panel.tripsTab.reloadOpen()
            v.panel.tripsTab.refresh()
            // The web may have changed or deleted the plans on the map.
            if (tab == PanelTab.PLANS || plans.pinnedId != null) plans.refresh()
        }
        renderSheet()
        viewOnMapRequest?.let { (id, day) ->
            viewOnMapRequest = null
            viewTrackOnMap(id, day)
        }

        val loaded = style ?: return
        // A reload that failed is tried again as the map comes back.
        if (reloadIfStale(loaded)) return
        val doc = layersDoc?.takeIf { it.styleBuild == StyleMetadata.build(loaded) } ?: return
        if (!overlaysAttached) {
            MapOverlays.setTracksFiltered(null, filtersApply, session.dates)
            MapOverlays.attach(loaded, doc, mode, session.dates, layers.satelliteDrawn(loaded), tripId)
            // The bike-path layers attach just added start hidden.
            layers.applyPaths(loaded)
            MapOverlays.setTrackFilter(loaded, tracksHidden(), highlighted)
            spots.attach(loaded, layers.shownSpots())
            search.attach(loaded, requireContext())
            overlaysAttached = true
            // The document's levels name Fog's button.
            v.modes.renderFogLevel()
            spots.onStyleAttached()
            bands.render()
            // A new style has none of the circles; draw them again if the editor has the map.
            v.edit.privacy.onStyleReady()
            // Nor the Sync tab's lines, which the account's tracks still step aside for.
            syncCandidates.draw()
            MapOverlays.setSyncing(loaded, v.panel.tab == PanelTab.SYNC, mode)
            // An editor lost with its screen, the process living on for a recording, leaves the tracks faded.
            layers.setDrawing(drawing())
            // The live group's source is new: the recording so far goes on it, and the plans on theirs.
            recording.render()
            plans.draw()
            v.camera.open { v.area.followArea() }
            coverage.checkTileVersion()
        }
    }

    /** View on map: Normal mode, the collapsed Tracks tab, and the
     *  track selected and flown to ([AreaController.viewTrack]). */
    private fun viewTrackOnMap(trackId: String, day: String) {
        val v = views ?: return
        search.close()
        pickMode(MapMode.NORMAL)
        // The expanded sheet would stay drawn over the very map the link is meant to show, and a
        // tab the bar asked for before the panel was built would replace it.
        pendingTab = null
        v.panel.showTracks()
        // The track is the camera's next place, so a recording isn't followed: its Dates flight
        // and list are the track's.
        recording.onEvent(FollowRules.Event.FLOWN)
        v.area.viewTrack(trackId, day)
    }

    /** The toolbar's Edit ([EditController.open]). */
    private fun openEditWindow(group: List<Track>) {
        views?.edit?.open(group)
    }

    /** An editor takes the camera: a recording isn't followed, nor the phone's place. */
    private fun giveCamera() {
        recording.onEvent(FollowRules.Event.FLOWN)
        locate.stopTracking()
    }

    /** The Edit window or the drawing editor opened or closed: the chrome steps aside for it or comes back. */
    private fun onEditWindowChanged(@Suppress("UNUSED_PARAMETER") open: Boolean) {
        val v = views ?: return
        layers.setDrawing(drawing())
        renderTracks()
        recording.render()
        v.chrome.placeEditors()
        renderSheet()
        renderBottomBar()
        v.sheetChrome.renderSelecting()
        renderModeBar()
        v.sheetChrome.renderRail()
        renderSearch()
        bands.render()
    }

    /** The Private location editor opened or closed: placed as it opens, and the top row lowered
     *  again as it closes. */
    private fun onPrivacyEditorChanged(@Suppress("UNUSED_PARAMETER") open: Boolean) {
        val v = views ?: return
        v.chrome.placeEditors()
        v.sheetChrome.renderRail()
        renderSearch()
        renderSheet()
        renderBottomBar()
    }

    /** The place search's button goes with the rail. */
    private fun renderSearch() = search.render(MapChromeRules.railShown(editOpen() || privacyEditing(), drawing()))

    private fun renderBottomBar() {
        host?.setBottomBarShown(MapChromeRules.bottomBarShown(editOpen(), privacyEditing(), views?.export?.isOpen == true))
        // What was over the map may have closed: a drawing waiting for that comes back, once it's done closing.
        views?.let { v -> v.mapView.post(v.draw::comeBack) }
    }

    private fun onEditClosed(saved: Boolean, editedTrack: String?) {
        val area = views?.area ?: return
        editedTrack?.let(area.pending::awaitEdit)
        if (saved) area.reloadList()
    }

    /** Whether the Private location editor is open over the map. */
    private fun privacyEditing() = views?.edit?.privacyEditing == true

    /** The Private location editor has the map in Normal mode only: another mode closes it,
     *  unsaved draft and all. */
    private fun renderPrivacy() {
        val privacy = views?.edit?.privacy?.takeIf { it.isShowing } ?: return
        if (modeBarReady && !normalMode()) privacy.stop()
    }

    /** The Sync tab sent tracks; an empty map frames them once they're in, and the recordings
     *  waiting are counted again. */
    private fun onSyncedFromPhone() {
        host?.refreshSyncBadge()
        val v = views ?: return
        v.refresh.afterSync()
        if (v.notices.shown == MapNotice.EMPTY) v.camera.openAgain { v.area.followArea() }
    }

    private fun renderModeBar() {
        views?.modes?.render()
    }

    /** What the map leaves out: a route being edited too, which its editor draws. */
    private fun tracksHidden() = panelState.mapHidden(filtersApply) + setOfNotNull(views?.edit?.editingTrackId)

    private fun renderTracks() {
        style?.takeIf { overlaysAttached }?.let { MapOverlays.setTrackFilter(it, tracksHidden(), highlighted) }
    }

    /** Applies the panel's hidden set, filters, Pending rows and selection to the track layers,
     *  the bands and the sheet's head. */
    private fun applyTrackFilter() {
        renderTracks()
        bands.update(refetch = false)
        photos.refresh(force = false)
        renderSheet()
    }

    /**
     * A tap on the map. In Normal mode on Tracks and Trips, a track within [TAP_TOLERANCE_DP] (a
     * 2.5dp line is too thin to hit) is checked while selecting, else focused and flown to, and
     * empty map clears the focus. The sheet stays as it was.
     */
    private fun onMapTap(instance: MapLibreMap, point: LatLng): Boolean {
        val v = views ?: return false
        val edit = v.edit
        val editWindow = v.editWindow
        // Framing only pans and zooms (`docs/SPEC.md` FR-4.7).
        if (v.export.isOpen) return true
        if (v.draw.isOpen) {
            v.draw.onMapTap(point)
            return true
        }
        // A spot's badge first, in every mode, unless an editor has the map; a tap elsewhere
        // closes its popup.
        if (!edit.privacy.isShowing && !editWindow.isOpen && spots.tap(instance, point)) {
            v.fogPlaces.close()
            return true
        }
        // The Sync tab's lines: one tapped is picked out on its list.
        if (v.panel.tab == PanelTab.SYNC && v.sheet.isVisible) {
            syncCandidates.keyAt(instance, point, resources.displayMetrics.density)?.let(v.panel.syncTab::focus)
            return true
        }
        // In Fog, the outline tapped is named; a tap off every outline closes it.
        if (mode == MapMode.FOG) {
            if (v.fogPlaces.tap(instance, point)) photos.closePopup()
            return true
        }
        // The pinned plan needs no session, so its line opens Plans before one is confirmed.
        if (!normalMode()) return mode == MapMode.NORMAL && tapPlan(instance, tapBox(instance, point), track = null)
        // The Private location editor has the map to itself while it's open.
        if (edit.privacy.isShowing) {
            edit.privacy.onMapTap(point)
            return true
        }
        // The Edit window's group mustn't change under it; a tap is only for its route.
        if (editWindow.isOpen) {
            edit.onMapTap(point)
            return true
        }
        val box = tapBox(instance, point)
        val id = instance.queryRenderedFeatures(box, MapOverlays.TRACKS_LAYER_ID)
            .firstNotNullOfOrNull { it.getStringProperty("id") }
            ?.takeIf { id -> panelState.tracks.any { it.id == id } }
        if (tapPlan(instance, box, id)) return true
        if (v.panel.tab == PanelTab.PLANS) plans.focus(null)
        if (!MapChromeRules.tapFocusesTrack(v.panel.tab)) return true
        if (id != null) v.panel.trackTapped(id) else v.panel.clearFocus()
        return true
    }

    /** What a tap at [point] covers on screen: a line is too thin to hit. */
    private fun tapBox(instance: MapLibreMap, point: LatLng): RectF {
        val screen = instance.projection.toScreenLocation(point)
        val tolerance = TAP_TOLERANCE_DP * resources.displayMetrics.density
        return RectF(screen.x - tolerance, screen.y - tolerance, screen.x + tolerance, screen.y + tolerance)
    }

    /** Focuses the plan in [box], if the tap is its ([PlanRules.tapped]): the pinned one on Tracks
     *  opens Plans, which Back leaves for the map. */
    private fun tapPlan(instance: MapLibreMap, box: RectF, track: String?): Boolean {
        val plan = plans.tapped(instance, box, track)?.let { id -> plans.plans?.firstOrNull { it.id == id } } ?: return false
        if (tab != PanelTab.PLANS) host?.showPlansFromMap()
        focusPlan(plan)
        views?.panel?.plansTab?.scrollTo(plan.id)
        return true
    }

    /** Focuses [plan] and flies to all of it. */
    private fun focusPlan(plan: Plan) {
        plans.focus(plan.id)
        PlanRules.box(plan.route)?.let { views?.camera?.flyTo(it) }
    }

    private fun renderSheet() {
        views?.sheetChrome?.render()
    }

    private fun isRecording() = recording.isRecording

    /** Normal mode, session ready: when the sheet and its editors have the map. */
    private fun normalMode() = MapChromeRules.normalMode(modeBarReady, mode, tab)

    /** Whether the camera followed the recording at the last [onRecordingChanged]. */
    private var wasFollowing = false

    /** A recording started or stopped, a fix came or following changed: the live track is drawn,
     *  Find my location shows whether the camera follows, and once it stops following on the
     *  Tracks tab the list asks about wherever the camera is. */
    private fun onRecordingChanged(active: Boolean, points: List<RecordedPoint>) {
        locate.setToggle(FollowRules.locateIsToggle(active, tab, drawing()), recording.following)
        val follows = recording.follows
        // An app's flight has its own target and leaves the list to it, as when not recording.
        if (wasFollowing && !follows && tab == PanelTab.TRACKS && recording.freedBy != FollowRules.Event.FLOWN) views?.area?.followArea(always = true)
        wasFollowing = follows
        val loaded = style ?: return
        MapOverlays.updateLiveTrack(loaded, points)
    }

    /** The user's, or the tour's, pick for the Tracks tab, shown there at once. */
    private fun pickMode(next: MapMode) {
        pickedMode = next
        applyTabMode()
    }

    /** The mode for the tab showing, and the toggle that's only the Tracks tab's. */
    private fun applyTabMode() {
        val shown = MapChromeRules.tabMode(pickedMode, tab)
        if (shown != mode) setMode(shown)
        renderModeBar()
    }

    private fun setMode(next: MapMode) {
        mode = next
        val v = views
        if (next != MapMode.FOG) v?.fogPlaces?.close()
        v?.modes?.check(next)
        style?.takeIf { overlaysAttached }?.let { MapOverlays.setMode(it, next) }
        v?.modes?.renderNotices()
        renderSheet()
        photos.refresh(force = false)
    }

    /**
     * Makes the export's hidden map (`export/MapImageRenderer`) look like this one, with the calls
     * [loadStyle] and [syncSession] make. No Spots or recording, as on the web; the viewfinder draws the photo markers onto the picture.
     */
    private fun prepareExportStyle(loaded: Style) {
        layers.applyPaths(loaded)
        layers.applyBasemap(loaded)
        val doc = layersDoc ?: return
        MapOverlays.attach(loaded, doc, mode, session.dates, layers.satelliteDrawn(loaded), tripId, MapOverlays.EXPORT_EXCLUDED)
        layers.applyPaths(loaded)
        MapOverlays.setTrackFilter(loaded, tracksHidden(), highlighted)
        bands.drawn?.let { MapOverlays.setRouteBands(loaded, it) }
    }

    /** What [CameraFramer.open] found. An account with no geometry stays at the world view,
     *  with a notice pointing at Sync, re-checked on every resume until closed
     *  ([MapChromeRules.emptyNoticeShown]). */
    private fun onEmptyChecked(empty: Boolean) {
        // The answer can land after the activity was recreated, on a fragment no longer attached.
        if (!isAdded) return
        val notices = views?.notices ?: return
        host?.tour?.historyKnown(!empty)
        val dismissal = EmptyNoticeDismissal(requireContext(), Session.email)
        if (!MapChromeRules.emptyNoticeShown(empty, Session.isDemo, dismissal.closed())) {
            notices.hide(MapNotice.EMPTY)
            return
        }
        notices.show(
            MapNotice.EMPTY,
            getString(R.string.map_empty),
            action = R.string.nav_sync,
            onAction = { host?.showTab(MainActivity.Tab.SYNC) },
            onClose = dismissal::close,
        )
    }

    /** The style or its sources failed: a plain sentence, the origin and MapLibre's error in
     *  small print, and Try again. */
    private fun onBasemap(status: BasemapStatus) {
        val notices = views?.notices ?: return
        when (status) {
            BasemapStatus.UNREACHABLE -> notices.show(MapNotice.BASEMAP_UNREACHABLE, getString(R.string.map_basemap_unreachable), failed = true)
            BasemapStatus.LOADED -> notices.hide(MapNotice.BASEMAP_UNREACHABLE)
            BasemapStatus.LOADING -> Unit
        }
    }

    /** Satellite's imagery loads or fails on this device: the map's look follows, and its notice. */
    private fun onImagery(status: SatelliteStatus) {
        imageryStatus = status
        layers.onImagery(status)
        renderImageryNotice()
    }

    private fun onSatelliteSwitched() {
        views?.imagery?.onSwitched()
        renderImageryNotice()
    }

    private fun renderImageryNotice() {
        val notices = views?.notices ?: return
        if (layers.satelliteOn && imageryStatus == SatelliteStatus.FAILED) {
            notices.show(MapNotice.SATELLITE_FAILED, getString(R.string.map_satellite_failed), failed = true)
        } else {
            notices.hide(MapNotice.SATELLITE_FAILED)
        }
    }

    private fun reportFailure(error: String) {
        Log.e(TAG, "map failed to load: $error")
        if (style == null && layers.styleBuild != null) {
            // Posted, as in reloadIfStale. The plain URL's copy may be cached where this one isn't.
            view?.post { loadStyle(named = false) }
            return
        }
        views?.notices?.show(
            MapNotice.MAP_FAILED,
            getString(R.string.map_load_failed),
            detail = "${BuildConfig.API_BASE_URL} — $error",
            failed = true,
            action = R.string.retry,
        ) { loadStyle() }
    }

    // MapLibre's MapView holds a native renderer and a GL surface: every lifecycle callback below
    // is forwarded, since a missed one leaks the surface or crashes on rotation.
    override fun onStart() {
        super.onStart()
        styleReloaded = false
        val v = views
        v?.mapView?.onStart()
        v?.basemap?.start()
        v?.imagery?.start()
        SyncProgress.addListener(syncProgressListener)
        FileImports.addLandedListener(importLanded)
        SyncProgress.resume(requireContext())
        v?.area?.pending?.start()
        coverage.resume()
        recording.start()
    }

    override fun onResume() {
        super.onResume()
        daysStale = true
        val v = views
        v?.mapView?.onResume()
        syncSession()
        if (overlaysAttached) {
            spots.loadCaptures(onlyNew = true)
            // Back from elsewhere (the web, Sync): new tiles if the version moved, and the notice
            // if the account's coverage is still being worked on.
            coverage.checkTileVersion()
        }
        spots.resume()
        v ?: return
        // An empty map is checked again on every return, so the notice goes and the camera frames
        // the history once something arrives.
        if (v.notices.shown == MapNotice.EMPTY) v.camera.openAgain { v.area.followArea() }
        // Back from Health Connect's settings or a recording's Edit: the Sync tab reads again.
        if (!isHidden) v.panel.syncTab.resume()
    }

    /** The You tab over the map, or the map back: the Sync tab stops reading, or reads again. */
    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        val v = views ?: return
        if (hidden) v.export.close()
        if (hidden) search.close()
        if (hidden) v.panel.syncTab.pause() else v.panel.syncTab.resume()
        if (!hidden) v.draw.comeBack()
    }

    override fun onPause() {
        spots.pause()
        views?.mapView?.onPause()
        super.onPause()
    }

    override fun onStop() {
        val v = views
        // Health Connect's routes can't be read in the background (`docs/IMPLEMENTATION.md` §4.0).
        v?.panel?.syncTab?.pause()
        v?.area?.pending?.stop()
        coverage.stop()
        SyncProgress.removeListener(syncProgressListener)
        FileImports.removeLandedListener(importLanded)
        recording.stop()
        v?.basemap?.stop()
        v?.imagery?.stop()
        v?.mapView?.onStop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MODE, pickedMode.name)
        recording.save(outState)
        search.save(outState)
        plans.save(outState)
        AreaController.save(outState, session.dates)
        // An open Trip isn't carried, and closing one starts the panel over (MapSession.exitTrip).
        if (tripId == null) PanelStateBundle.save(outState, panelState.save())
        val v = views ?: return
        v.mapView.onSaveInstanceState(outState)
        v.draw.keep()
        // The camera MapLibre just saved is where the user left it, once it's been framed.
        outState.putBoolean(STATE_FRAMED, v.camera.framed)
        outState.putBoolean(STATE_FLOWN, v.camera.flownFirst)
        v.chrome.save(outState)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        views?.mapView?.onLowMemory()
    }

    override fun onDestroyView() {
        val v = views
        v?.export?.close()
        recording.dismissDialogs()
        v?.panel?.dismissDialogs()
        // A search waiting to be read, or a Delete finishing, would read in the scope going now.
        v?.panel?.libraryTab?.destroy()
        v?.camera?.release()
        v?.draw?.release()
        locate.stopAiming()
        v?.panel?.syncTab?.destroy()
        layers.dismiss()
        v?.modes?.dismissFogLevel()
        spots.stopCapture()
        v?.mapView?.onDestroy()
        // A fetch that lands after this must find no map: the destroyed style throws on every call.
        map = null
        style = null
        overlaysAttached = false
        v?.area?.release()
        coverage.stop()
        views = null
        super.onDestroyView()
    }

    companion object {
        private const val TAG = "HoldMyTrack"

        /** How far from a tap a track still counts as tapped, as on the web. */
        private const val TAP_TOLERANCE_DP = 14

        private const val STATE_MODE = "mode"
        private const val STATE_FRAMED = "framed"
        private const val STATE_FLOWN = "flown_first"
    }
}
