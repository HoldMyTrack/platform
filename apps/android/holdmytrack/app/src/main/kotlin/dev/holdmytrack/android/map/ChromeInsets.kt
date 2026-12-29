package dev.holdmytrack.android.map

import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import dev.holdmytrack.android.R
import dev.holdmytrack.android.draw.AimCamera
import dev.holdmytrack.android.panel.MaxHeightScrollView
import dev.holdmytrack.android.panel.RouteRoom
import dev.holdmytrack.android.panel.SheetSpace
import dev.holdmytrack.android.panel.TracksPanel
import dev.holdmytrack.android.ui.sides
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

/**
 * Keeps the map's floating chrome and MapLibre's own controls clear of the system bars, the top
 * row, the sheet and the editors along the bottom. `MainActivity`'s bottom bar takes the gesture
 * inset, so the only bottom inset here is the keyboard's, which the editors rise over. On a
 * landscape phone the map, the sheet and the editors run under the navigation bar or camera
 * cutout at the side, their content padded clear of it (#957).
 *
 * Required from API 35, which draws every app edge to edge: the top row's `LinearLayout` has no
 * `fitsSystemWindows`, so without this it sits under the status bar's icons. The map itself fills
 * the screen. Insets are added to each view's laid-out margin, and returned unconsumed.
 */
class ChromeInsets(
    private val root: View,
    private val topBar: View,
    private val topChrome: View,
    /** The map's notice, over the top row and under the status bar like it. */
    private val notice: View,
    private val sheet: View,
    private val panel: TracksPanel,
    private val map: () -> MapLibreMap?,
) {
    /** A sheet along the bottom of the map: its header stays put, its fields scroll under it, one
     *  of [scrolls] at a time. */
    private class Sheet(
        val window: View,
        val header: View,
        val scrolls: List<MaxHeightScrollView>,
        /** What else stays put: the sections' headers and the error. */
        val bars: List<View> = emptyList(),
        /** What stays put only when it shows with a scroll: several tracks have the reason their routes can't be edited under the fields. */
        val beside: View? = null,
        /** What the sheet needs in a map so many dp tall, for one that works under the map's dot
         *  ([AimCamera.dotY]): it shares the map with the rail and covers it as the Tracks sheet does. */
        val dotDp: ((Float) -> Int)? = null,
    ) {
        /** The height the scrolls' cap was last worked out for. */
        var placedFor = -1

        /** The height of what stays put and shows. */
        fun fixedHeight(): Int {
            val under = beside?.takeIf { it.isVisible && scrolls.any { scroll -> scroll.isVisible } }
            return header.height + (bars + listOfNotNull(under)).filter { it.isVisible }.sumOf { it.height }
        }
    }

    /** The Edit window, the drawing editor and the Private location editor. */
    private val sheets = listOf(
        Sheet(
            root.findViewById(R.id.draw_window), root.findViewById(R.id.draw_header),
            scrolls = listOf(root.findViewById(R.id.draw_scroll)),
            bars = listOf(R.id.draw_head_track, R.id.draw_head_route, R.id.draw_bar).map { root.findViewById(it) },
            dotDp = { RouteRoom.DRAWING.sheetDp(SheetSpace.of(root, it)) },
        ),
        Sheet(
            root.findViewById(R.id.edit_window), root.findViewById(R.id.edit_header),
            scrolls = listOf(root.findViewById(R.id.edit_scroll), root.findViewById(R.id.edit_photos_scroll)),
            bars = listOf(R.id.edit_head_track, R.id.edit_head_photos, R.id.edit_head_route, R.id.edit_bar).map { root.findViewById(it) },
            beside = root.findViewById(R.id.edit_route_panel),
            dotDp = { RouteRoom.EDIT_WINDOW.sheetDp(SheetSpace.of(root, it)) },
        ),
        Sheet(root.findViewById(R.id.private_editor), root.findViewById(R.id.private_editor_header), listOf(root.findViewById(R.id.private_editor_scroll))),
    )
    private val topStart: View = root.findViewById(R.id.top_start)
    private val editors: List<View> = sheets.map { it.window }

    /** The keyboard's height, from the insets the map receives. The gesture bar's comes from the
     *  window's own: MainActivity hands its tabs the insets with that one taken out. */
    private var keyboard = 0

    /** The status bar's height. The inset and the map instance arrive in either order, so both
     *  paths call [applyCompassMargin]. */
    private var systemBarInsetTop = 0

    /** A landscape phone's navigation bar or camera cutout, at the left and right. */
    private var sides = Insets.NONE

    /** The compass's, logo's and attribution's own margins, the moves below added to them. */
    private val base = BaseMargins()

    /** Starts following the insets and the layout of what the chrome must clear. */
    fun install() {
        val barTopMargin = (topBar.layoutParams as MarginLayoutParams).topMargin
        val edgePadding = (editors + sheet).associateWith { Insets.of(it.paddingLeft, 0, it.paddingRight, 0) }
        val noticeMargins = (notice.layoutParams as MarginLayoutParams).let { Insets.of(it.leftMargin, it.topMargin, it.rightMargin, 0) }
        root.setOnApplyWindowInsetsListener { _, platformInsets ->
            val insets = WindowInsetsCompat.toWindowInsetsCompat(platformInsets, root)
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            sides = insets.sides()
            (topBar.layoutParams as MarginLayoutParams).topMargin = barTopMargin + bars.top
            topBar.requestLayout()
            topChrome.setPadding(sides.left, topChrome.paddingTop, sides.right, topChrome.paddingBottom)
            (notice.layoutParams as MarginLayoutParams).apply {
                topMargin = noticeMargins.top + bars.top
                leftMargin = noticeMargins.left + sides.left
                rightMargin = noticeMargins.right + sides.right
            }
            notice.requestLayout()
            // Their backgrounds run under the sides, their content clear of them.
            for ((edge, own) in edgePadding) edge.setPadding(own.left + sides.left, edge.paddingTop, own.right + sides.right, edge.paddingBottom)
            systemBarInsetTop = bars.top
            fitSheet(root.height)
            applyCompassMargin()
            applyAttributionMargin()
            // The keyboard rising or falling moves the editors with it.
            keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            placeEditors()
            platformInsets
        }
        // The attribution sits above an editor, whose height is only known once it's laid out. A
        // scroll's cap takes off what stays put, whose height changes as a subtitle wraps and as
        // sections' headers hide and come back.
        for (sheet in sheets) {
            sheet.window.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyAttributionMargin()
                if (sheet.window.isVisible && sheet.fixedHeight() != sheet.placedFor) placeEditorsAfterLayout()
            }
        }
        // The compass sits below the top row, whose height is only known once it's laid out. The
        // attribution follows the sheet's head (`MapFragment.onSheetChanged`).
        topChrome.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            applyCompassMargin()
            if (bottom - top != oldBottom - oldTop) placeEditorsAfterLayout()
        }
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) {
                fitSheet(bottom - top)
                // An editor opens before the bottom bar hides, so the map grows after it's placed.
                placeEditorsAfterLayout()
            }
        }
    }

    /** Lets the expanded sheet reach the status bar, over the map's top row, in a map [height] tall:
     *  a long list is read at full height, and the row's buttons come back as the sheet drops. */
    private fun fitSheet(height: Int) {
        // Before the first layout the map has no height, and the layout listener comes next.
        if (height > 0) panel.setExpandedOffset(systemBarInsetTop, height)
    }

    /** Moves MapLibre's compass below the status bar and the top row, whose rail shares its top-end corner. */
    fun applyCompassMargin() {
        val instance = map() ?: return
        val settings = instance.uiSettings
        // Below the top row, the notice in it; before the row is laid out, below the status bar.
        val belowTopBar = topBar.bottom
        settings.setCompassMargins(
            base.of(COMPASS_LEFT, settings.compassMarginLeft) + sides.left,
            base.of(COMPASS_TOP, settings.compassMarginTop) + maxOf(systemBarInsetTop, belowTopBar),
            base.of(COMPASS_RIGHT, settings.compassMarginRight) + sides.right,
            settings.compassMarginBottom,
        )
    }

    /**
     * Lifts MapLibre's logo and attribution above the collapsed sheet or an open editor: the
     * attribution is the basemap's ODbL credit and must stay visible (`FR-2.4`). An expanded
     * sheet covers them as it covers the map.
     */
    fun applyAttributionMargin() {
        val instance = map() ?: return
        val settings = instance.uiSettings
        val editor = editors.firstOrNull { it.isVisible }
        val above = when {
            editor != null -> root.height - editor.top
            sheet.isVisible -> panel.peekHeight
            else -> 0
        }
        settings.setLogoMargins(
            base.of(LOGO_LEFT, settings.logoMarginLeft) + sides.left,
            settings.logoMarginTop,
            settings.logoMarginRight,
            base.of(LOGO_BOTTOM, settings.logoMarginBottom) + above,
        )
        settings.setAttributionMargins(
            base.of(ATTRIBUTION_LEFT, settings.attributionMarginLeft) + sides.left,
            settings.attributionMarginTop,
            settings.attributionMarginRight,
            base.of(ATTRIBUTION_BOTTOM, settings.attributionMarginBottom) + above,
        )
    }

    /**
     * Pads MapLibre's 21dp attribution "i" out to the 48dp touch target. It has no id, so it's
     * found by its content description. Padding goes on its right and top only, so the icon stays
     * put. Trap: the margins belong to [applyAttributionMargin]; padding evenly through them put
     * the icon over the MapLibre logo.
     */
    fun enlargeAttributionTarget(mapView: MapView) {
        val found = ArrayList<View>()
        mapView.findViewsWithText(
            found,
            mapView.context.getString(org.maplibre.android.R.string.maplibre_attributionsIconContentDescription),
            View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION,
        )
        val icon = found.firstOrNull() ?: return
        val target = minTouchTargetPx(root)
        val padX = (target - icon.width).coerceAtLeast(0)
        val padY = (target - icon.height).coerceAtLeast(0)
        if (padX == 0 && padY == 0) return
        icon.setPadding(0, padY, padX, 0)
    }

    /** The editors are sheets along the screen's bottom (the bottom bar hides meanwhile)
     *  ([EditorPlacement]): reaching the edge, their padding clearing the gesture bar, or riding on
     *  the keyboard, so their header and its Save stay above it, their fields scrolling within
     *  what's left under the top row. Only while one is open: each runs this as it opens, and it
     *  runs again when the map's height, the top chrome or a header's height changes. */
    fun placeEditors() {
        val open = sheets.firstOrNull { it.window.isVisible }
        // The top row holds only its notices and banners while editing: drawn over the sheet,
        // so a sheet held at its scroll floor reaching under the row doesn't hide them.
        topChrome.translationZ = if (open != null && open.dotDp == null) open.window.elevation + root.resources.displayMetrics.density else 0f
        notice.translationZ = topChrome.translationZ
        if (open == null) return
        val res = root.resources
        val space = res.getDimensionPixelSize(R.dimen.hmt_space_10)
        val gesture = ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val screen = root.height.takeIf { it > 0 } ?: res.displayMetrics.heightPixels
        // The bottom of the top row and every notice and banner under it, in the map's own
        // coordinates.
        val chromeBottom = maxOf(bottomIn(if (open.dotDp == null) topChrome else topStart), systemBarInsetTop) + space
        // The fields of an editor with a dot stop under it, except while they're typed in.
        val density = res.displayMetrics.density
        val dotDp = open.dotDp
        val top = if (dotDp == null || keyboard > 0) chromeBottom
        else maxOf(chromeBottom, (AimCamera.dotY(screen.toFloat(), density, dotDp(screen / density)) + AimCamera.DOT_ROOM_DP * density).toInt())
        val placement = EditorPlacement.sheet(gesture, keyboard)
        val window = open.window
        setBottomMargin(window, placement.margin)
        if (window.paddingBottom != placement.padding) {
            window.setPadding(window.paddingLeft, window.paddingTop, window.paddingRight, placement.padding)
        }
        open.placedFor = open.fixedHeight()
        val chrome = open.placedFor + placement.padding
        val min = (EditorPlacement.MIN_SCROLL_DP * res.displayMetrics.density).toInt()
        val cap = EditorPlacement.scrollCap(
            res.displayMetrics.heightPixels,
            room = screen - placement.margin - top,
            // The scroll's own padding sits inside its capped height.
            chrome = chrome,
            // Its headers are around the fields, so fields kept taller than the screen has room for push them off it.
            min = if (dotDp == null) min else min.coerceAtMost(screen - placement.margin - systemBarInsetTop - chrome).coerceAtLeast(0),
            // The dot is their limit instead.
            fraction = if (dotDp == null) EditorPlacement.MAX_HEIGHT_FRACTION else 1f,
        )
        for (scroll in open.scrolls) scroll.maxHeight = cap
    }

    /** Layout listeners run inside a layout pass, where a margin change would wait a frame. */
    private fun placeEditorsAfterLayout() {
        if (placePending) return
        placePending = true
        root.post {
            placePending = false
            placeEditors()
        }
    }

    private var placePending = false

    private fun setBottomMargin(card: View, bottom: Int) {
        val params = card.layoutParams as MarginLayoutParams
        if (params.bottomMargin == bottom) return
        params.bottomMargin = bottom
        card.layoutParams = params
    }

    /** [view]'s bottom edge, measured from the top of [root]. */
    private fun bottomIn(view: View): Int {
        val at = IntArray(2).also(view::getLocationInWindow)
        val origin = IntArray(2).also(root::getLocationInWindow)
        return at[1] - origin[1] + view.height
    }

    fun save(out: Bundle) {
        for ((key, margin) in base.saved()) out.putInt(key, margin)
    }

    fun restore(saved: Bundle?) {
        if (saved == null) return
        base.restore(MARGINS.filter(saved::containsKey).associateWith(saved::getInt))
    }

    companion object {
        /** Material's and the platform's minimum touch target. */
        private const val MIN_TOUCH_TARGET_DP = 48

        // The saved state's keys; the bottom ones keep the names older releases saved them under.
        private const val LOGO_BOTTOM = "logo_margin"
        private const val ATTRIBUTION_BOTTOM = "attribution_margin"
        private const val LOGO_LEFT = "logo_margin_left"
        private const val ATTRIBUTION_LEFT = "attribution_margin_left"
        private const val COMPASS_TOP = "compass_margin_top"
        private const val COMPASS_LEFT = "compass_margin_left"
        private const val COMPASS_RIGHT = "compass_margin_right"
        private val MARGINS = listOf(LOGO_BOTTOM, ATTRIBUTION_BOTTOM, LOGO_LEFT, ATTRIBUTION_LEFT, COMPASS_TOP, COMPASS_LEFT, COMPASS_RIGHT)

        /** The minimum touch target in pixels, rounded up. */
        fun minTouchTargetPx(view: View): Int = kotlin.math.ceil(MIN_TOUCH_TARGET_DP * view.resources.displayMetrics.density).toInt()
    }
}
