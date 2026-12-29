package dev.holdmytrack.android.map

import android.content.res.Configuration
import android.view.View
import androidx.fragment.app.Fragment
import dev.holdmytrack.android.BuildConfig
import dev.holdmytrack.android.R
import org.maplibre.android.maps.Style

/**
 * What the map draws under and beside the user's history: the served style's flavor and
 * language, the Layers menu's roads, paths and satellite imagery and the Places menu's places,
 * each remembered on the device. Show layers hides every road and path at once and Show places
 * every place, each keeping its picks.
 */
class LayersController(
    private val fragment: Fragment,
    private val spots: SpotsController,
    /** The style once loaded, user layers or not. */
    private val style: () -> Style?,
    /** Whether the user layers are on it. */
    private val attached: () -> Boolean,
    private val mode: () -> MapMode,
    /** Satellite switched on or off, for the imagery's wait and its notice. */
    private val onSatelliteSwitched: () -> Unit = {},
) {
    private lateinit var menu: LayersMenu
    private lateinit var places: PlacesMenu

    /** Whether the served style has satellite imagery; the Layers menu offers it only then. */
    private var satelliteAvailable = false

    /** Whether the imagery loads on this device ([SatelliteWatch]): failed, the map draws as
     *  with Satellite off. */
    private var imagery = SatelliteStatus.LOADING

    private val context get() = fragment.requireContext()

    fun bind(root: View) {
        menu = LayersMenu(
            button = root.findViewById(R.id.layers_button),
            count = root.findViewById(R.id.layers_count),
            paths = { MapPaths.get(context) },
            shown = { MapLayersSwitch.isOn(context) },
            onPaths = ::setPaths,
            onShown = ::setShown,
            satellite = { if (satelliteAvailable) MapSatellite.isOn(context) else null },
            onSatellite = ::setSatellite,
            tracks = { if (drawing) MapDrawTracks.isOn(context) else null },
            onTracks = ::setTracksUnderDrawing,
            roads = { MapRoads.isOn(context) },
            onRoads = ::setRoads,
            legend = { style()?.let(MapLayers::doc)?.group("bike-paths")?.legend.orEmpty() },
        )
        places = PlacesMenu(
            button = root.findViewById(R.id.places_button),
            count = root.findViewById(R.id.places_count),
            spots = { MapSpots.get(context) },
            shown = { MapPlacesSwitch.isOn(context) },
            onSpots = { categories -> spots.setPicked(categories, shownSpots(categories)) },
            onShown = ::setPlacesShown,
        )
    }

    fun dismiss() {
        menu.dismiss()
        places.dismiss()
    }

    /** The tour holds a menu open, view-only ([LayersMenu.hold]). */
    fun hold(open: Boolean) = menu.hold(open)
    fun holdPlaces(open: Boolean) = places.hold(open)

    val menuContent: View? get() = menu.content
    val placesContent: View? get() = places.content

    /** `light` or `dark`, following the app's night mode (`AppTheme`): the style's flavor, and
     *  the layers document's. */
    fun flavor(): String = if (isNight()) "dark" else "light"

    /** The build a style from MapLibre's cache turned out too old for, null while none did. In
     *  [styleUrl] it makes a URL the cache has no copy of; the server ignores it. */
    var styleBuild: String? = null

    /** The style URL: [flavor], labels in the app's language (`?lang=`, root `docs/SPEC.md` FR-12.1). */
    fun styleUrl(): String {
        val lang = fragment.resources.configuration.locales[0].language
        val build = styleBuild?.let { "&build=$it" }.orEmpty()
        return "${BuildConfig.API_BASE_URL}/v2/map/style/${flavor()}?lang=$lang$build"
    }

    fun isNight(): Boolean =
        fragment.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Whether the basemap reads dark (dark flavor or satellite), which picks the export frame's colors. */
    fun darkBase(style: Style): Boolean = isNight() || satelliteDrawn(style)

    /** The map looks like Satellite on [style], which picks Fog's view over it. */
    fun satelliteDrawn(style: Style): Boolean =
        SatelliteStatus.look(MapSatellite.isOn(context) && MapSatellite.isAvailable(style), imagery)

    /** Satellite is switched on where the deployment serves imagery. */
    val satelliteOn: Boolean get() = satelliteAvailable && MapSatellite.isOn(context)

    /** The map looks like Satellite: on, and its imagery not failed. */
    val satelliteShown: Boolean get() = SatelliteStatus.look(satelliteOn, imagery)

    /** The imagery's status changed: the look follows, the layer stays as switched. */
    fun onImagery(status: SatelliteStatus) {
        imagery = status
        val loaded = style() ?: return
        MapSatellite.apply(loaded, MapSatellite.isOn(context), SatelliteStatus.look(MapSatellite.isOn(context), imagery))
        if (attached()) MapLayers.update(loaded) { it.copy(satellite = satelliteDrawn(loaded)) }
    }

    /** A style just loaded: it ships the path layers hidden, and only a deployment with imagery serves it. */
    fun onStyleLoaded(loaded: Style) {
        applyPaths(loaded)
        satelliteAvailable = MapSatellite.isAvailable(loaded)
        MapSatellite.apply(loaded, MapSatellite.isOn(context), SatelliteStatus.look(MapSatellite.isOn(context), imagery))
        applyRoads(loaded)
    }

    /** Satellite and the roads onto the export's map, as the screen shows them: failed imagery
     *  leaves it out. */
    fun applyBasemap(loaded: Style) {
        MapSatellite.apply(loaded, satelliteShown)
        applyRoads(loaded)
    }

    /** The roads drawn: picked, while Show layers is on. */
    private fun applyRoads(loaded: Style) = MapRoads.apply(loaded, MapLayersSwitch.isOn(context) && MapRoads.isOn(context))

    /** The path picks onto [loaded], all hidden while Show layers is off. */
    fun applyPaths(loaded: Style) = MapPaths.apply(loaded, shownPaths(MapPaths.get(context)))

    /** The place picks drawn: all while Show places is on, none while off. */
    fun shownSpots(categories: List<MapSpots.Category> = MapSpots.get(context)): List<MapSpots.Category> =
        if (MapPlacesSwitch.isOn(context)) categories else emptyList()

    private fun shownPaths(paths: MapPaths.Paths) = if (MapLayersSwitch.isOn(context)) paths else MapPaths.NONE

    private fun setPaths(paths: MapPaths.Paths) {
        MapPaths.set(context, paths)
        style()?.let { MapPaths.apply(it, shownPaths(paths)) }
    }

    /** Show layers: shows or hides every road and path, keeping them. */
    private fun setShown(on: Boolean) {
        MapLayersSwitch.set(context, on)
        style()?.let {
            applyPaths(it)
            applyRoads(it)
        }
    }

    /** Show places: shows or hides every place, keeping them. A capture in progress carries on. */
    private fun setPlacesShown(on: Boolean) {
        MapPlacesSwitch.set(context, on)
        spots.show(shownSpots())
    }

    private var drawing = false

    /** A route's editor opened or closed: the account's tracks fade under it. */
    fun setDrawing(on: Boolean) {
        drawing = on
        MapOverlays.setDrawing(style()?.takeIf { attached() }, on, MapDrawTracks.isOn(context), mode())
    }

    private fun setTracksUnderDrawing(on: Boolean) {
        MapDrawTracks.set(context, on)
        setDrawing(drawing)
    }

    private fun setSatellite(on: Boolean) {
        MapSatellite.set(context, on)
        onSatelliteSwitched()
        val loaded = style() ?: return
        MapSatellite.apply(loaded, on, SatelliteStatus.look(on, imagery))
        if (attached()) MapLayers.update(loaded) { it.copy(satellite = satelliteDrawn(loaded)) }
    }

    private fun setRoads(on: Boolean) {
        MapRoads.set(context, on)
        style()?.let(::applyRoads)
    }
}
