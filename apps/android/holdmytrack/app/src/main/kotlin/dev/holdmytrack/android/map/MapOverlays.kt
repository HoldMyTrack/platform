package dev.holdmytrack.android.map

import android.net.Uri
import dev.holdmytrack.android.net.PaceBand
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.net.TrackMetricPoint
import dev.holdmytrack.android.net.RouteMetrics
import dev.holdmytrack.android.panel.EditRouteOps
import dev.holdmytrack.android.plans.PlansOverlay
import dev.holdmytrack.android.recording.RecordedPoint
import dev.holdmytrack.android.sync.Stretches
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * The two mutually exclusive views `docs/SPEC.md` FR-4.3 names, one toggle. Fog hides the track
 * lines: the veil already shows where the user has been, and lines drawn on top of it read as noise.
 */
enum class MapMode { NORMAL, FOG }

/**
 * The user layers on top of the served basemap, as the layers document draws them ([MapLayers]),
 * and what the app decides about them: the tracks' range or Trip, which tracks are hidden and
 * selected, and when the tracks step aside. Also the live recording, the document's `live` group
 * filled from the device.
 *
 * Every tile is behind `requireAuth` (`services/server/internal/httpapi/server.go`), which is
 * why they are attached only once the stored session is verified rather than at style load —
 * an unverified token would otherwise surface as a wall of 401s on tile requests.
 */
object MapOverlays {

    /** The track lines everyone taps: the layers document's `tracks-line`. */
    const val TRACKS_LAYER_ID = "tracks-line"

    /** The selected track's pace bands, the document's `route-bands` group. */
    const val BAND_LAYER_ID = "route-bands-line"
    private const val BAND_SOURCE_ID = "route-bands"

    private const val TRACKS_SOURCE_ID = "tracks"

    /** The tracks, their bands and the pinned plan, as groups to step aside. */
    private val TRACK_GROUPS = setOf("tracks", "route-bands", PlansOverlay.GROUP)

    /**
     * Tracks draw from z4 inward (the document's tracks layers start there), and so does
     * everything the app draws over them: the Sync candidates, the Private location circles,
     * the photo markers. Mirrors `apps/web/src/map/config.ts`'s `TRACKS_MIN_ZOOM`.
     */
    const val TRACKS_MIN_ZOOM = 4f

    /** The open Trip the tracks are narrowed to, or null — kept for every new tracks URL. */
    private var trackTrip: String? = null

    /** Whether the routes go through the Tracks tab's Dates and cap: not under Library, Sync or Plans
     *  (MapChromeRules.tracksFiltersApply), where the map draws every track. Kept here, where the
     *  tracks query and cap are made, so every caller that passes the Dates is answered alike. */
    private var tracksFiltered = true

    /** The cap the area list last asked for, drawn only while [tracksFiltered]. */
    private var cap: Pair<Boolean, List<String>> = false to emptyList()

    /**
     * Bumped by [refreshTracks] and sent as `v` (the server ignores it), the web's
     * `tracksVersion`: every tile URL also carries the account's tile version as `cv`, under
     * which MapLibre keeps the tile for good, and a change the app hasn't read a new version for
     * yet (a type edit) would otherwise be answered from that cache.
     */
    private var tracksVersion = 0

    /** A track is being edited (`RouteEditOverlay`): every other track and the bands step
     *  aside for it, as the web's `setMapMode(…, editingRoute)` has them. */
    private var editingRoute = false

    /** The Sync tab shows: the account's tracks and bands step aside, so the map draws only
     *  what's on offer (`SyncCandidatesOverlay`), not a slice of what's already synced. */
    private var syncing = false

    /** A route is being drawn, with the account's tracks faded under it or, unticked in Layers, none. */
    private var drawing = false
    private var underDrawing = true

    init {
        // The next account's map sets each again as it attaches.
        Session.onClear { _ ->
            trackTrip = null
            editingRoute = false
            syncing = false
            drawing = false
        }
    }

    /** The recording under way, the document's `live` group (`apps/web/src/map/liveGroup.ts`). */
    private const val LIVE_SOURCE_ID = "live-recording"
    private const val LIVE_GROUP = "live"

    /** Groups the image export leaves out (`apps/docs/SPEC.md` FR-2.11): Spots, as on the web, the
     *  recording, and plans, which Private locations don't cut (ADR-0052). */
    val EXPORT_EXCLUDED = setOf("spots", LIVE_GROUP, PlaceSearch.GROUP, PlansOverlay.GROUP)

    /**
     * Applies [doc] to [style] without the groups [excluded], the tracks narrowed to [range]
     * (null draws the whole history), and every group as [mode] shows it. Safe to call against a
     * style that already has them: a style reload (a day/night flavor swap) discards custom
     * layers, so this has to be re-runnable rather than one-shot.
     *
     * Only the tracks tile carries a filter: `from`/`to`, or an open Trip's `trip` in their
     * place ([setTrackTrip]) — the same as the web, whose date range and Trip narrow the
     * tracks alone: Fog shows coverage no filter narrows
     * (`docs/SPEC.md` FR-4.2). The Tracks panel's TYPE/DISTANCE filters, hidden
     * set and selection are vars the layers bind ([setTrackFilter]).
     *
     * [satellite] says imagery is drawn, which picks the views over it.
     */
    fun attach(
        style: Style,
        doc: MapLayersDoc.Doc,
        mode: MapMode,
        dates: DateFilter,
        satellite: Boolean,
        trip: String?,
        excluded: Set<String> = emptySet(),
    ) {
        trackTrip = trip
        MapLayers.update(null) { it.copy(mode = mode, satellite = satellite, queries = it.queries + (TRACKS_SOURCE_ID to trackQuery(dates))) }
        MapLayers.attach(style, doc, excluded)
        setMode(style, mode)
    }

    /**
     * Draws [metrics]' pace bands — the selected track's, `GET /v2/tracks/{id}/route-metrics` —
     * one line per run the server worked out, each with its `band` for the layer to colour, then
     * [routeFeature] for the group's direction arrows. The web's `setRouteBands`.
     */
    fun setRouteBands(style: Style, metrics: RouteMetrics) {
        val features = bandFeatures(metrics.points, metrics.bands) + routeFeatures(metrics.points, metrics.stretches)
        style.getSourceAs<GeoJsonSource>(BAND_SOURCE_ID)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    /** [points] in recording order, a line per stretch starting at [starts] so none crosses a
     *  gap (ADR-0050), each marked `route`; a stretch with too few points to have a direction has
     *  none. The Sync tab's candidates draw no arrows, so only [setRouteBands] adds them. */
    fun routeFeatures(points: List<TrackMetricPoint>, starts: List<Int> = listOf(0)): List<Feature> =
        EditRouteOps.stretchRuns(starts, 0, points.size - 1).filter { it.last > it.first }.map { run ->
            Feature.fromGeometry(LineString.fromLngLats(points.subList(run.first, run.last + 1).map { Point.fromLngLat(it.lon, it.lat) }))
                .apply { addBooleanProperty("route", true) }
        }

    /** [bands]' runs of [points] as lines, each with its `band`. */
    fun bandFeatures(points: List<TrackMetricPoint>, bands: List<PaceBand>): List<Feature> = bands.map { run ->
        val line = LineString.fromLngLats(points.subList(run.start, run.end + 1).map { Point.fromLngLat(it.lon, it.lat) })
        Feature.fromGeometry(line).apply { addNumberProperty("band", run.band) }
    }

    fun clearRouteBands(style: Style) {
        style.getSourceAs<GeoJsonSource>(BAND_SOURCE_ID)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }

    /** The tracks tiles fetched again under [dates]: after a delete, or a reprocess landing. */
    fun refreshTracks(style: Style, dates: DateFilter) {
        tracksVersion += 1
        setTrackDates(style, dates)
    }

    /** Narrows the tracks to what [dates] pass: a new query, which [MapLayers] takes by replacing
     *  the tracks source, since MapLibre Native can't change a vector source's URL in place. The
     *  area is the list's alone: past its cap [setTrackCap] draws only the listed tracks. */
    fun setTrackDates(style: Style, dates: DateFilter) {
        MapLayers.update(style) { it.copy(queries = it.queries + (TRACKS_SOURCE_ID to trackQuery(dates))) }
    }

    /** Narrows the tracks to [trip]'s tracks, all of them, the tile's `trip` filter
     *  (`docs/SPEC.md` FR-13.4) with no Dates; or, with null, back to [dates]. */
    fun setTrackTrip(style: Style, trip: String?, dates: DateFilter) {
        trackTrip = trip
        setTrackDates(style, dates)
    }

    /** Past the area list's cap the map draws only the [listed] tracks (`docs/SPEC.md` FR-5.11),
     *  the document's `capped` and `listed` vars. */
    fun setTrackCap(style: Style?, capped: Boolean, listed: List<String>) {
        cap = capped to listed
        applyCap(style)
    }

    /** Whether the routes follow the Tracks tab's Dates and cap ([tracksFiltered]); with a
     *  [style], its tracks query and cap follow at once. */
    fun setTracksFiltered(style: Style?, filtered: Boolean, dates: DateFilter) {
        tracksFiltered = filtered
        applyCap(style)
        style?.let { setTrackDates(it, dates) }
    }

    private fun applyCap(style: Style?) {
        val capped = cap.first && tracksFiltered
        MapLayers.update(style) {
            it.copy(vars = it.vars + mapOf("capped" to JsonPrimitive(capped), "listed" to JsonArray((if (capped) cap.second else emptyList()).map(::JsonPrimitive))))
        }
    }

    /**
     * Leaves [hidden] off the map — filtered out by TYPE/DISTANCE, hidden with Show/Hide, or
     * Pending — and draws [selected] bold over its halo, unless it's one of those: the document's
     * `hidden` and `focused` vars. The web's `setHiddenTracks` and `setSelectedTracks`.
     */
    fun setTrackFilter(style: Style, hidden: Set<String>, selected: Set<String>) {
        fun ids(set: Set<String>) = JsonArray(set.sorted().map(::JsonPrimitive))
        MapLayers.update(style) { it.copy(vars = it.vars + mapOf("hidden" to ids(hidden), "focused" to ids(selected))) }
    }

    /** See [editingRoute]. */
    fun setEditingRoute(style: Style, editing: Boolean, mode: MapMode) {
        editingRoute = editing
        setMode(style, mode)
    }

    /** See [syncing]. */
    fun setSyncing(style: Style, on: Boolean, mode: MapMode) {
        syncing = on
        setMode(style, mode)
    }

    /** See [drawing]; [tracks] is Show my tracks. */
    fun setDrawing(style: Style?, on: Boolean, tracks: Boolean, mode: MapMode) {
        drawing = on
        underDrawing = tracks
        setMode(style, mode)
    }

    /** [mode]'s view, labels included ([MapLayers]), the tracks stepping aside while a track is
     *  edited or the Sync tab shows, and staying as faded lines under a drawing. */
    fun setMode(style: Style?, mode: MapMode) {
        val aside = asideGroups(editingRoute || syncing, drawing, underDrawing)
        MapLayers.update(style) { it.copy(mode = mode, quietTracks = drawing && underDrawing, hiddenGroups = it.hiddenGroups + ("tracksAside" to aside)) }
    }

    /** Which of [TRACK_GROUPS] step aside: a drawing asks for the tracks itself, wherever it was opened from. */
    internal fun asideGroups(aside: Boolean, drawing: Boolean, tracks: Boolean): Set<String> {
        val groups = if (aside) TRACK_GROUPS else emptySet()
        if (!drawing) return groups
        return if (tracks) groups + BAND_SOURCE_ID - TRACKS_SOURCE_ID else groups + BAND_SOURCE_ID + TRACKS_SOURCE_ID
    }

    /** [doc]'s `live` and `plans` groups alone on [style], before the session allows the rest: they
     *  need no tile, so a recording and the pinned plan are drawn with no signal too. [attach] adds
     *  the others later. */
    fun attachLive(style: Style, doc: MapLayersDoc.Doc) {
        MapLayers.attach(style, doc, doc.groups.map { it.id }.toSet() - LIVE_GROUP - PlansOverlay.GROUP)
    }

    /** Draws the recording under way from [points], a line per stretch and a point at the
     *  latest; an empty list clears it. Before the document is on there's no source, and the
     *  caller draws again once it is. */
    fun updateLiveTrack(style: Style, points: List<RecordedPoint>) {
        fun at(p: RecordedPoint) = Point.fromLngLat(p.lon, p.lat)
        val features = Stretches.lines(points).map { Feature.fromGeometry(LineString.fromLngLats(it.map(::at))) } +
            listOfNotNull(points.lastOrNull()?.let { Feature.fromGeometry(at(it)) })
        style.getSourceAs<GeoJsonSource>(LIVE_SOURCE_ID)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    /** The query the app appends to the tracks tiles: an open Trip whole, whatever Dates
     *  (`docs/SPEC.md` FR-13.6), else Dates' ends, and the refresh counter. */
    private fun trackQuery(dates: DateFilter): String = buildList {
        val trip = trackTrip
        if (trip != null) {
            add("trip=${Uri.encode(trip)}")
        } else if (tracksFiltered) {
            dates.after?.let { add("from=$it") }
            dates.before?.let { add("to=$it") }
        }
        if (tracksVersion > 0) add("v=$tracksVersion")
    }.joinToString("&")
}
