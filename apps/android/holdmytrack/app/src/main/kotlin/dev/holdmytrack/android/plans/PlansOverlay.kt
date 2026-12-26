package dev.holdmytrack.android.plans

import android.graphics.RectF
import dev.holdmytrack.android.map.MapLayers
import dev.holdmytrack.android.net.Plan
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point

/** Plans on the map: the layers document's `plans` group (root `docs/IMPLEMENTATION.md` §4.0.6),
 *  whose source the app fills. The web's `plansLayer.ts`. */
object PlansOverlay {
    const val GROUP = "plans"
    const val FOCUSED_VAR = "focusedPlan"
    private const val SOURCE_ID = "plans"
    private const val LINE_LAYER_ID = "plans-line"

    fun set(style: Style, plans: List<Plan>, focused: String?) {
        style.getSourceAs<GeoJsonSource>(SOURCE_ID)?.setGeoJson(FeatureCollection.fromFeatures(plans.flatMap(::features)))
        val value = focused?.let(::JsonPrimitive) ?: JsonNull
        if (MapLayers.state.vars[FOCUSED_VAR] != value) MapLayers.update(style) { it.copy(vars = it.vars + (FOCUSED_VAR to value)) }
    }

    /** [plan]'s lines, then its ends, the start last so it's on top where a loop ends at it. */
    fun features(plan: Plan): List<Feature> {
        fun at(p: DoubleArray) = Point.fromLngLat(p[0], p[1])
        val points = plan.route.flatten()
        if (points.isEmpty()) return emptyList()
        fun end(which: String, p: DoubleArray) = Feature.fromGeometry(at(p)).apply {
            addStringProperty("id", plan.id)
            addStringProperty("end", which)
        }
        val lines = MultiLineString.fromLineStrings(plan.route.map { line -> LineString.fromLngLats(line.map(::at)) })
        return listOf(
            Feature.fromGeometry(lines).apply { addStringProperty("id", plan.id) },
            end("finish", points.last()),
            end("start", points.first()),
        )
    }

    /** The plan whose line is in [box] on screen, if any. */
    fun idIn(instance: MapLibreMap, box: RectF): String? =
        instance.queryRenderedFeatures(box, LINE_LAYER_ID).firstNotNullOfOrNull { it.getStringProperty("id") }
}
