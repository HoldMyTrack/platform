package dev.holdmytrack.android.export

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.edit
import androidx.core.graphics.Insets
import androidx.core.graphics.scale
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import com.google.android.material.button.MaterialButton
import dev.holdmytrack.android.R
import dev.holdmytrack.android.map.PhotoMarkers
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.photos.PhotoClusters
import dev.holdmytrack.android.photos.ScreenPoint
import dev.holdmytrack.android.ui.centredWithin
import dev.holdmytrack.android.ui.sides
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import org.json.JSONObject
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * The map image export (`apps/docs/SPEC.md` FR-2.11, `IMPLEMENTATION.md` §3.5): the
 * viewfinder over the map, and what Capture does — draw the window on a hidden map
 * ([MapImageRenderer]), draw the photo markers on it ([ExportPhotos]), bake in the credit and the
 * logo ([ImageMarks]), save it to Pictures and
 * open the share sheet on it. The geometry is [Viewfinder]'s. With Show stats ticked, the server's
 * stats card ([ExportStatsCard]) is previewed in the window and drawn on the image as previewed.
 *
 * [host] is the map's own container, which the viewfinder covers whole; [prepare] puts the app's
 * layers on the hidden map's style the way the live map has them; [onShown] hides and brings back
 * the map's chrome, which would otherwise sit inside the window over the picture.
 */
class ExportViewfinder(
    private val host: ViewGroup,
    private val map: () -> MapLibreMap?,
    private val styleUrl: () -> String,
    private val prepare: (Style) -> Unit,
    private val darkBase: () -> Boolean,
    private val satelliteOn: () -> Boolean,
    /** The photo markers on screen, drawn into the image as they're shown. */
    private val photos: () -> PhotoMarkers.Snapshot,
    /** The Tracks panel's Checked ids and the open Trip, which the stats card is drawn from. */
    private val checked: () -> Set<String>,
    private val tripId: () -> String?,
    private val onShown: (Boolean) -> Unit,
) {
    private val context: Context = host.context
    private val density = context.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val renderer = MapImageRenderer(host)

    private var root: View? = null
    private lateinit var frame: ExportViewfinderView
    private lateinit var toolbar: View
    private lateinit var choiceButton: MaterialButton
    private lateinit var captureButton: MaterialButton
    private lateinit var busyIndicator: View
    private lateinit var sizeLine: TextView
    private lateinit var errorLine: TextView
    private lateinit var statsCheck: MaterialButton

    /** The style's own side padding and least width, for Show stats in words. */
    private var statsWordsPadding = 0
    private var statsWordsMinWidth = 0
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val stats = ExportStatsCard(
        fetch = { r, done -> HoldMyTrackApi.statsCard(r.trackIds, r.width, r.height, r.dark, done) },
        onChange = ::renderStats,
        failed = context.getString(R.string.something_went_wrong),
        offline = context.getString(R.string.network_error),
    )

    private var choice: ExportChoice = lastChoice
    private var busy = false
    /** The last capture failed, and the line under the window says so. */
    private var failed = false
    private var settling: ValueAnimator? = null
    private var splitting = true

    val isOpen: Boolean get() = root != null

    fun toggle() = if (isOpen) close() else open()

    fun open() {
        if (isOpen || map() == null) return
        val view = LayoutInflater.from(context).inflate(R.layout.view_export_viewfinder, host, false)
        root = view
        frame = view.findViewById(R.id.export_frame)
        frame.darkMap = darkBase()
        toolbar = view.findViewById(R.id.export_toolbar)
        choiceButton = view.findViewById(R.id.export_choice)
        captureButton = view.findViewById(R.id.export_capture)
        busyIndicator = view.findViewById(R.id.export_busy)
        sizeLine = view.findViewById(R.id.export_size)
        errorLine = view.findViewById(R.id.export_error)
        statsCheck = view.findViewById(R.id.export_stats)
        statsWordsPadding = statsCheck.paddingStart
        statsWordsMinWidth = statsCheck.minimumWidth
        val offered = ExportStatsRules.offered(checked(), tripId())
        statsCheck.isChecked = offered && prefs.getBoolean(KEY_SHOW_STATS, false)
        setStatsEnabled(offered)
        statsInWords = true
        barInWords = 0
        renderStatsButton()
        statsCheck.addOnCheckedChangeListener { _, on ->
            prefs.edit { putBoolean(KEY_SHOW_STATS, on) }
            renderStatsButton()
            askStats()
            // The ✓ changes the bar's width: centred again, and words or icon decided again.
            replaceAfterLayout()
        }
        view.findViewById<View>(R.id.export_stats_box).setOnClickListener {
            if (!statsCheck.isEnabled && !busy) Toast.makeText(context, R.string.export_show_stats_hint, Toast.LENGTH_SHORT).show()
        }
        choiceButton.setOnClickListener { showChoices() }
        view.findViewById<View>(R.id.export_close).setOnClickListener { close() }
        captureButton.setOnClickListener { capture() }
        frame.cropOf = { start, corner, dx, dy -> Viewfinder.resize(start, corner, dx, dy, choice.aspect, area(), minWindow()) }
        frame.onCrop = { setWindow(it) }
        frame.onCropEnd = { start, end -> if (Viewfinder.moved(start, end)) settle(end) }
        // Every finger of a gesture goes where its first went: a pinch begun in the window keeps
        // the finger that lands on the dimmed map.
        splitting = host.isMotionEventSplittingEnabled
        host.isMotionEventSplittingEnabled = false
        host.addView(view)
        onShown(true)
        // A turned phone refits the window in its own shape.
        view.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (ol != or && (r - l != or - ol || b - t != ob - ot)) setWindow(Viewfinder.fit(windowAspect(), area()))
        }
        renderChoice()
    }

    fun close() {
        val view = root ?: return
        settling?.cancel()
        renderer.cancel()
        stats.clear()
        busy = false
        root = null
        host.removeView(view)
        host.isMotionEventSplittingEnabled = splitting
        onShown(false)
    }

    /** The part of the map the window may take: clear of the status bar and the toolbar above,
     *  the size line and the navigation bar below, and a landscape phone's navigation bar or
     *  camera cutout at the side. */
    private fun area(): Box {
        val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(WindowInsetsCompat.Type.systemBars())
        val location = IntArray(2).also(host::getLocationOnScreen)
        val screenH = host.rootView.height
        val topInset = ((insets?.top ?: 0) - location[1]).coerceAtLeast(0)
        val bottomInset = (location[1] + host.height - (screenH - (insets?.bottom ?: 0))).coerceAtLeast(0)
        val sides = sides()
        val margins = ViewfinderMargins(
            top = topInset + TOOLBAR_ROOM_DP * density,
            bottom = bottomInset + SIZE_ROOM_DP * density,
            left = sides.left + SIDE_DP * density,
            right = sides.right + SIDE_DP * density,
            minWindow = minWindow(),
        )
        return Viewfinder.area(host.width.toFloat(), host.height.toFloat(), margins)
    }

    private fun minWindow() = MIN_WINDOW_DP * density

    /** A landscape phone's navigation bar or camera cutout, which the map runs under. */
    private fun sides(): Insets = ViewCompat.getRootWindowInsets(host)?.sides() ?: Insets.NONE

    private fun setWindow(box: Box) {
        if (!isOpen) return
        frame.window = box
        place()
    }

    /** The window's shape: a preset's own, or a Custom window's as it is now. */
    private fun windowAspect(): Float? =
        choice.aspect ?: frame.window.takeIf { it.w > 0 && it.h > 0 }?.let { it.w / it.h }

    /** The image's size under the window, and everything placed around the window. */
    private fun place() {
        val box = frame.window
        val (w, h) = outputSize(choice, box.w, box.h)
        sizeLine.text = context.getString(R.string.export_size, w, h)
        frame.imageSize = w to h
        askStats()
        placeAround()
        // The toolbar and the lines change width with their text: again once measured.
        toolbar.post { if (isOpen) placeAround() }
    }

    /** Whether Show stats shows its words ([fitStats]). */
    private var statsInWords = true

    /** The toolbar's width last measured with Show stats in words. */
    private var barInWords = 0

    /** Show stats in words, a ✓ before them while on, as iOS's; or its chart icon alone, filled
     *  while on. */
    private fun renderStatsButton() {
        val on = statsCheck.isChecked
        if (statsInWords) {
            statsCheck.text = context.getString(R.string.export_show_stats)
            statsCheck.setIconResource(if (on) R.drawable.ic_check else 0)
            statsCheck.iconPadding = (4 * density).toInt()
            statsCheck.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            statsCheck.iconTint = ColorStateList.valueOf(context.getColor(R.color.hmt_ink))
            statsCheck.contentDescription = null
            statsCheck.tooltipText = null
        } else {
            statsCheck.text = null
            statsCheck.setIconResource(R.drawable.ic_chart)
            statsCheck.iconPadding = 0
            statsCheck.backgroundTintList = context.getColorStateList(R.color.map_mode_bg)
            statsCheck.iconTint = context.getColorStateList(R.color.map_mode_text)
            statsCheck.contentDescription = context.getString(R.string.export_show_stats)
            statsCheck.tooltipText = context.getString(R.string.export_show_stats)
        }
        sizeStatsButton()
        fadeStats()
    }

    /** The toolbar placed again once it's laid out at the width its buttons now give it. */
    private fun replaceAfterLayout() {
        toolbar.requestLayout()
        toolbar.doOnNextLayout { if (isOpen) placeAround() }
    }

    /** Its icon alone is centred in a square, without the room the style keeps for words. */
    private fun sizeStatsButton() {
        val side = if (statsInWords) statsWordsPadding else ((STATS_ICON_DP * density).toInt() - statsCheck.iconSize) / 2
        val width = if (statsInWords) statsWordsMinWidth else 0
        statsCheck.minWidth = width
        statsCheck.minimumWidth = width
        statsCheck.setPaddingRelative(side, statsCheck.paddingTop, side, statsCheck.paddingBottom)
    }

    /** Show stats in words where the toolbar with them fits beside the window
     *  ([Viewfinder.statsInWords]), its icon alone where it doesn't. */
    private fun fitStats(room: Int) {
        if (statsInWords && toolbar.width > 0) barInWords = toolbar.width
        val words = Viewfinder.statsInWords(barInWords, room)
        if (words == statsInWords) return
        statsInWords = words
        renderStatsButton()
        replaceAfterLayout()
    }

    /** A disabled view that is still clickable keeps its taps, so the toggle stops being clickable
     *  too and a tap reaches its frame, which says why it's disabled. */
    private fun setStatsEnabled(enabled: Boolean) {
        statsCheck.isEnabled = enabled
        statsCheck.isClickable = enabled
        statsCheck.isLongClickable = enabled
        fadeStats()
    }

    /** In words, a disabled Show stats is faded to half, as iOS's, during a capture too: the
     *  outlined style's ink doesn't dim on its own. The icon's tints dim it already. */
    private fun fadeStats() {
        statsCheck.alpha = if (statsInWords && !statsCheck.isEnabled) 0.5f else 1f
    }

    /** The stats card for the image as it is now framed, or none (`ExportStatsRules.request`). */
    private fun askStats() {
        if (!isOpen) return
        val (w, h) = frame.imageSize
        if (w <= 0 || h <= 0) return
        stats.want(ExportStatsRules.request(statsCheck.isChecked, checked(), tripId(), w, h, darkBase()))
    }

    /** The held card in the window; Capture waits for the one this frame asked for. */
    private fun renderStats() {
        if (!isOpen) return
        frame.statsCard = stats.card
        captureButton.isEnabled = !busy && stats.ready
        val problem = stats.error
        if (problem != null && !busy) {
            errorLine.text = problem
            sizeLine.visibility = View.INVISIBLE
            errorLine.visibility = View.VISIBLE
            errorLine.post { if (isOpen) placeAround() }
        } else if (!failed) {
            errorLine.visibility = View.GONE
            sizeLine.visibility = View.VISIBLE
        }
    }

    /** The toolbar centred over the window, the size line and the error centred under it. */
    private fun placeAround() {
        val box = frame.window
        val gap = 8 * density
        val edge = 8 * density
        val sides = sides()
        val start = sides.left + edge
        val end = host.width - sides.right - edge
        fitStats((end - start).toInt())
        toolbar.x = centredWithin(box.centerX, toolbar.width.toFloat(), start, end)
        toolbar.y = box.y - toolbar.height - gap
        sizeLine.x = box.centerX - sizeLine.width / 2f
        sizeLine.y = box.y + box.h + gap
        errorLine.x = (box.centerX - errorLine.width / 2f).coerceAtLeast(start)
        errorLine.y = box.y + box.h + gap
    }

    /** A crop's return to full size, the map easing in by the same zoom alongside. */
    private fun settle(crop: Box) {
        val instance = map() ?: return
        val settled = Viewfinder.settle(crop, area())
        val (cx, cy) = Viewfinder.settledCenter(settled, host.width.toFloat(), host.height.toFloat())
        val camera = instance.cameraPosition
        val target = instance.projection.fromScreenLocation(PointF(cx, cy))
        instance.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder().target(target).zoom(camera.zoom + settled.zoomDelta).bearing(camera.bearing).build(),
            ),
            SETTLE_MS.toInt(),
        )
        settling?.cancel()
        settling = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SETTLE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val t = animation.animatedValue as Float
                val to = settled.window
                setWindow(Box(crop.x + (to.x - crop.x) * t, crop.y + (to.y - crop.y) * t, crop.w + (to.w - crop.w) * t, crop.h + (to.h - crop.h) * t))
            }
            start()
        }
    }

    private fun label(choice: ExportChoice, full: Boolean): String = when (choice) {
        is ExportChoice.Custom ->
            if (full) context.getString(R.string.export_custom_full, choice.size.label, choice.size.longSidePx)
            else context.getString(R.string.export_custom, choice.size.label)
        is ExportChoice.Preset -> context.getString(R.string.export_preset, choice.preset.platform, context.getString(rowLabel(choice.preset.row)))
    }

    private fun rowLabel(row: PresetRow): Int = when (row) {
        PresetRow.SQUARE -> R.string.export_row_square
        PresetRow.PORTRAIT -> R.string.export_row_portrait
        PresetRow.LANDSCAPE -> R.string.export_row_landscape
        PresetRow.STORY -> R.string.export_row_story
    }

    /** The one menu: Custom at each size, then each platform's presets, a divider between. */
    private fun showChoices() {
        if (busy) return
        val popup = PopupMenu(context, choiceButton)
        popup.menu.setGroupDividerEnabled(true)
        ExportChoice.ALL.forEachIndexed { index, entry ->
            val group = when (entry) {
                is ExportChoice.Custom -> 0
                is ExportChoice.Preset -> 1 + listOf("Instagram", "Facebook", "X").indexOf(entry.preset.platform)
            }
            popup.menu.add(group, index, Menu.NONE, label(entry, full = true))
        }
        // One choice across the whole menu, so a radio mark, not a checkbox; set per group,
        // and only the chosen entry's group has a mark.
        (0..3).forEach { group -> popup.menu.setGroupCheckable(group, true, true) }
        popup.menu.findItem(ExportChoice.ALL.indexOf(choice))?.isChecked = true
        popup.setOnMenuItemClickListener { item ->
            pick(ExportChoice.ALL[item.itemId])
            true
        }
        popup.show()
    }

    /** Another Custom size keeps the window; any other entry fits a window of its shape. */
    private fun pick(next: ExportChoice) {
        val keepWindow = next is ExportChoice.Custom && choice is ExportChoice.Custom
        choice = next
        if (next is ExportChoice.Custom) lastChoice = next
        renderChoice(keepWindow)
    }

    private fun renderChoice(keepWindow: Boolean = false) {
        choiceButton.text = label(choice, full = false)
        failed = false
        errorLine.visibility = View.GONE
        sizeLine.visibility = View.VISIBLE
        if (keepWindow && frame.window.w > 0) {
            place()
        } else {
            host.post { if (isOpen) setWindow(Viewfinder.fit(choice.aspect, area())) }
        }
    }

    private fun setBusy(on: Boolean) {
        busy = on
        frame.locked = on
        captureButton.isEnabled = !on && stats.ready
        setStatsEnabled(!on && ExportStatsRules.offered(checked(), tripId()))
        captureButton.icon = if (on) null else AppCompatResources.getDrawable(context, R.drawable.ic_camera)
        busyIndicator.visibility = if (on) View.VISIBLE else View.GONE
        choiceButton.isEnabled = !on
    }

    private fun capture() {
        val instance = map() ?: return
        if (busy || !stats.ready) return
        val card = stats.card
        setBusy(true)
        failed = false
        errorLine.visibility = View.GONE
        sizeLine.visibility = View.VISIBLE
        val box = frame.window
        val (widthPx, heightPx) = outputSize(choice, box.w, box.h)
        val camera = instance.cameraPosition
        val center = instance.projection.fromScreenLocation(PointF(box.centerX, box.centerY))
        val request = MapImageRenderer.Request(
            styleUrl = styleUrl(),
            center = center,
            zoom = camera.zoom,
            bearing = camera.bearing,
            windowDpW = box.w / density,
            widthPx = widthPx,
            heightPx = heightPx,
        )
        // The markers where the screen shows them, in dp from the window's corner; the hidden map
        // draws the same extent at the same zoom, only at [unit] pixels per dp.
        val unit = widthPx / (box.w / density)
        val shown = photos()
        val markers = PhotoClusters.layout(
            shown.items.map {
                val p = instance.projection.toScreenLocation(LatLng(it.lat, it.lon))
                ScreenPoint(it.id, (p.x - box.x) / density, (p.y - box.y) / density)
            },
            camera.zoom, shown.activeId, shown.loneId, box.w / density, box.h / density, unit,
        )
        // The map's picture and the thumbnails load side by side; the image is made when both are in.
        var thumbs: Map<String, Bitmap>? = null
        var picture: (() -> Unit)? = null
        ExportPhotos.loadThumbs(markers, shown.items) { loaded ->
            thumbs = loaded
            picture?.invoke()
        }
        var rendered: Style? = null
        val dark = darkBase()
        val satellite = satelliteOn()
        renderer.render(
            request,
            prepare = { style ->
                prepare(style)
                rendered = style
            },
        ) { result ->
            result.fold(
                onSuccess = { bitmap ->
                    // From the served style document, the line the web bakes in too: a loaded
                    // source reports its tile archive's own credit instead, which leaves
                    // Protomaps out.
                    val json = rendered?.json
                    val credit = ImageMarks.creditText(
                        sourceAttribution(json, BASEMAP_SOURCE_ID),
                        if (satellite) sourceAttribution(json, SATELLITE_SOURCE_ID) else null,
                    )
                    picture = {
                        finish(bitmap, widthPx, heightPx, credit, dark) { image ->
                            ExportPhotos.draw(context, image, markers, thumbs.orEmpty(), unit)
                            card?.let { drawStatsCard(image, it) }
                        }
                    }
                    if (thumbs != null) picture?.invoke()
                },
                onFailure = { error -> fail(error) },
            )
        }
    }

    /** The card at its own pixel size, where the window previewed it. */
    private fun drawStatsCard(image: Bitmap, card: Bitmap) {
        val (x, y) = ExportStatsRules.placement(image.width, image.height, card.width, card.height)
        Canvas(image).drawBitmap(card, Math.round(x).toFloat(), Math.round(y).toFloat(), null)
    }

    private fun sourceAttribution(styleJson: String?, sourceId: String): String? = runCatching {
        JSONObject(styleJson ?: return null).getJSONObject("sources").optJSONObject(sourceId)?.optString("attribution")
    }.getOrNull()

    /** The marks baked in, the image saved and the share sheet opened, off the main thread for
     *  the heavy part. */
    private fun finish(snapshot: Bitmap, widthPx: Int, heightPx: Int, credit: String, dark: Boolean, drawPhotos: (Bitmap) -> Unit) {
        io.execute {
            val saved = runCatching {
                val image = if (snapshot.width == widthPx && snapshot.height == heightPx && snapshot.isMutable) {
                    snapshot
                } else {
                    snapshot.scale(widthPx, heightPx).copy(Bitmap.Config.ARGB_8888, true)
                }
                drawPhotos(image)
                ImageMarks.draw(context, image, credit, dark)
                save(image)
            }
            main.post {
                saved.fold(
                    onSuccess = { uri ->
                        close()
                        Toast.makeText(context, R.string.export_saved, Toast.LENGTH_SHORT).show()
                        share(uri)
                    },
                    onFailure = { error -> fail(error) },
                )
            }
        }
    }

    private fun fail(error: Throwable) {
        Log.w(TAG, "map export failed", error)
        if (!isOpen) return
        setBusy(false)
        failed = true
        errorLine.text = context.getString(R.string.export_failed)
        sizeLine.visibility = View.INVISIBLE
        errorLine.visibility = View.VISIBLE
        errorLine.post { if (isOpen) placeAround() }
    }

    /** Into Pictures/HoldMyTrack through MediaStore, which needs no permission for the app's
     *  own images; its URI is what the share sheet hands on. */
    private fun save(image: Bitmap): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "holdmytrack-${LocalDateTime.now().format(FILE_TIME)}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/HoldMyTrack")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("export: MediaStore gave no place for the image")
        try {
            resolver.openOutputStream(uri)?.use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out) }
                ?: error("export: could not write the image")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
        return uri
    }

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The share sheet's preview of the image.
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, context.getString(R.string.export_share_title)))
    }

    companion object {
        private const val TAG = "ExportViewfinder"
        private const val TOOLBAR_ROOM_DP = 80f
        private const val SIZE_ROOM_DP = 40f
        private const val SIDE_DP = 16f
        private const val MIN_WINDOW_DP = 64f
        private const val SETTLE_MS = 300L
        /** The served style's basemap and imagery sources (`apps/web/src/map/style.ts`). */
        private const val BASEMAP_SOURCE_ID = "protomaps"
        private const val SATELLITE_SOURCE_ID = "satellite"
        /** Show stats' side as its icon alone. */
        private const val STATS_ICON_DP = 48

        /** Show stats, kept on the phone; off until ticked. */
        private const val PREFS = "export"
        private const val KEY_SHOW_STATS = "show_stats"
        private val FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")
        private val io = Executors.newSingleThreadExecutor()

        /** The Custom size last picked, kept while the app runs, the web's per-visit memory. */
        private var lastChoice: ExportChoice = ExportChoice.DEFAULT
    }
}
