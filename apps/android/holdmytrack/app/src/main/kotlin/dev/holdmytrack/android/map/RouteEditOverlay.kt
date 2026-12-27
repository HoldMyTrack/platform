package dev.holdmytrack.android.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import android.graphics.RectF
import dev.holdmytrack.android.panel.RouteEditShape
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * The track being edited, drawn over the map — the web's `apps/web/src/map/routeEdit.ts`: what
 * Apply would do ([RouteEditShape]), the line kept in the accent, what goes dimmed and dashed, what
 * Apply adds and a split's second part in blue, every point as a small ring (faded where it would
 * go), the knobs (the one ‹ and › move larger), a point Apply puts somewhere new and one it
 * deletes. One GeoJSON source, its layers filtered on a `role` property, under the basemap's
 * labels. While it's up `MapOverlays` hides every other track, as the web does.
 */
object RouteEditOverlay {

    private const val SOURCE_ID = "route-edit"
    private const val REMOVED_LAYER_ID = "route-edit-removed"
    private const val LINE_LAYER_ID = "route-edit-line"
    private const val ADDED_LAYER_ID = "route-edit-added"
    private const val POINTS_LAYER_ID = "route-edit-points"
    private const val KNOBS_LAYER_ID = "route-edit-knobs"
    private const val CURRENT_LAYER_ID = "route-edit-current"
    private const val GHOST_LAYER_ID = "route-edit-ghost"
    private const val CROSS_LAYER_ID = "route-edit-cross"
    private const val CROSS_IMAGE = "route-edit-cross"

    const val ACCENT = "#b07e2e"
    const val ADDED = "#2b6cb0"
    private const val DELETED = "#c53030"

    /** How far from a tap a point still counts as tapped — the web's click tolerance, in dp. */
    private const val TAP_TOLERANCE_DP = 12f

    fun ensure(style: Style, density: Float) {
        if (style.getSource(SOURCE_ID) == null) style.addSource(GeoJsonSource(SOURCE_ID))
        if (style.getImage(CROSS_IMAGE) == null) style.addImage(CROSS_IMAGE, crossImage(density))
        val beforeId = style.layers.firstOrNull { it is SymbolLayer }?.id
        fun add(layer: org.maplibre.android.style.layers.Layer) {
            if (style.getLayer(layer.id) != null) return
            if (beforeId != null) style.addLayerBelow(layer, beforeId) else style.addLayer(layer)
        }
        fun role(name: String) = Expression.eq(Expression.get("role"), name)
        fun flag(name: String) = Expression.toBool(Expression.coalesce(Expression.get(name), Expression.literal(false)))
        fun line(id: String, filter: Expression, color: Expression, width: Float, opacity: Float, dashed: Boolean = false) = add(
            LineLayer(id, SOURCE_ID).withFilter(filter).withProperties(
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(width),
                PropertyFactory.lineOpacity(opacity),
                *(if (dashed) arrayOf(PropertyFactory.lineDasharray(arrayOf(1.5f, 1.5f))) else emptyArray()),
            ),
        )
        line(REMOVED_LAYER_ID, role("removed"), Expression.literal(ACCENT), 3f, 0.4f, dashed = true)
        line(
            LINE_LAYER_ID, Expression.any(role("kept"), role("second")),
            Expression.switchCase(role("second"), Expression.literal(ADDED), Expression.literal(ACCENT)), 4f, 0.95f,
        )
        line(ADDED_LAYER_ID, role("added"), Expression.literal(ADDED), 4f, 0.95f)
        val removed = flag("removed")
        add(
            CircleLayer(POINTS_LAYER_ID, SOURCE_ID).withFilter(role("point")).withProperties(
                PropertyFactory.circleRadius(
                    Expression.interpolate(
                        Expression.linear(), Expression.zoom(),
                        Expression.stop(12, 1.5f), Expression.stop(16, 3f), Expression.stop(19, 5f),
                    ),
                ),
                PropertyFactory.circleColor("#ffffff"),
                PropertyFactory.circleStrokeColor(ACCENT),
                PropertyFactory.circleStrokeWidth(1.2f),
                // Points Apply removes fade with the line under them.
                PropertyFactory.circleOpacity(Expression.switchCase(removed, Expression.literal(0.4f), Expression.literal(1f))),
                PropertyFactory.circleStrokeOpacity(Expression.switchCase(removed, Expression.literal(0.4f), Expression.literal(1f))),
            ),
        )
        add(
            CircleLayer(KNOBS_LAYER_ID, SOURCE_ID).withFilter(role("knob")).withProperties(
                PropertyFactory.circleRadius(Expression.switchCase(flag("active"), Expression.literal(9f), Expression.literal(7f))),
                PropertyFactory.circleColor(ACCENT),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
        add(
            CircleLayer(GHOST_LAYER_ID, SOURCE_ID).withFilter(role("ghost")).withProperties(
                PropertyFactory.circleRadius(7f),
                PropertyFactory.circleColor("#ffffff"),
                PropertyFactory.circleOpacity(0.85f),
                PropertyFactory.circleStrokeColor(ADDED),
                PropertyFactory.circleStrokeWidth(2.5f),
            ),
        )
        // Over the labels, so no name hides the point the next step is about.
        if (style.getLayer(CURRENT_LAYER_ID) == null) style.addLayer(
            CircleLayer(CURRENT_LAYER_ID, SOURCE_ID).withFilter(role("current")).withProperties(
                PropertyFactory.circleRadius(11f),
                PropertyFactory.circleColor(ADDED),
                PropertyFactory.circleStrokeColor("#ffffff"),
                PropertyFactory.circleStrokeWidth(3.5f),
            ),
        )
        // On top, not under the labels: the first symbol layer is what other overlays go under.
        if (style.getLayer(CROSS_LAYER_ID) == null) style.addLayer(
            SymbolLayer(CROSS_LAYER_ID, SOURCE_ID).withFilter(role("cross")).withProperties(
                PropertyFactory.iconImage(CROSS_IMAGE),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true),
            ),
        )
    }

    /** A ring with a cross in it: the point Delete point removes. */
    private fun crossImage(density: Float): Bitmap {
        val side = (18 * density).toInt()
        val bitmap = createBitmap(side, side)
        val canvas = Canvas(bitmap)
        val c = side / 2f
        val stroke = 2 * density
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val red = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DELETED.toColorInt()
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawCircle(c, c, c - stroke, fill)
        canvas.drawCircle(c, c, c - stroke, red)
        val r = side / 5f
        canvas.drawLine(c - r, c - r, c + r, c + r, red)
        canvas.drawLine(c + r, c - r, c - r, c + r, red)
        return bitmap
    }

    /** Draws [shape] (`RouteEditShape.of`). */
    fun set(style: Style, shape: RouteEditShape, density: Float) {
        ensure(style, density)
        val source = style.getSourceAs<GeoJsonSource>(SOURCE_ID) ?: return
        val features = mutableListOf<Feature>()
        fun point(lon: Double, lat: Double, role: String) =
            Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply { addStringProperty("role", role) }
        for ((role, coordinates) in shape.lines) {
            features += Feature.fromGeometry(LineString.fromLngLats(coordinates.map { (lon, lat) -> Point.fromLngLat(lon, lat) }))
                .apply { addStringProperty("role", role) }
        }
        for ((p, removed) in shape.points) {
            features += point(p.lon, p.lat, "point").apply {
                addNumberProperty("t", p.t)
                addBooleanProperty("removed", removed)
            }
        }
        for ((p, active) in shape.knobs) features += point(p.lon, p.lat, if (active && shape.marksCurrent) "current" else "knob").apply { addBooleanProperty("active", active) }
        shape.ghost?.let { (lon, lat) -> features += point(lon, lat, "ghost") }
        shape.cross?.let { features += point(it.lon, it.lat, "cross") }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun clear(style: Style) {
        style.getSourceAs<GeoJsonSource>(SOURCE_ID)?.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    }

    /** The time of the drawn point nearest a touch at [screen] on the map view, within a small
     *  tolerance — Move point's press — or null for a touch on none. */
    fun pointAt(map: MapLibreMap, screen: PointF, density: Float): Long? {
        val r = TAP_TOLERANCE_DP * density
        val hits = map.queryRenderedFeatures(RectF(screen.x - r, screen.y - r, screen.x + r, screen.y + r), POINTS_LAYER_ID)
        return hits.mapNotNull { hit ->
            val t = hit.getNumberProperty("t")?.toLong() ?: return@mapNotNull null
            val geometry = hit.geometry() as? Point ?: return@mapNotNull null
            val p: PointF = map.projection.toScreenLocation(LatLng(geometry.latitude(), geometry.longitude()))
            t to (p.x - screen.x) * (p.x - screen.x) + (p.y - screen.y) * (p.y - screen.y)
        }.minByOrNull { it.second }?.first
    }
}
