package dev.holdmytrack.android.map

import android.content.Context
import android.os.Bundle
import android.os.LocaleList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import dev.holdmytrack.android.R
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Place
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.ui.sides
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * The map's place search (`apps/docs/SPEC.md` FR-2.14, root `docs/IMPLEMENTATION.md` §4.37): the
 * button first in the top row opens it; a search asks on the keyboard's Search key only; a place
 * picked flies the map there as a move of the user's own, so the list follows it, and is pinned
 * through the layers document's `searched-place` group while the field still says the search it
 * was picked from. The decisions are [PlaceSearch]'s.
 */
class PlaceSearchController(
    private val map: () -> MapLibreMap?,
    /** The style once the user layers are on it. */
    private val style: () -> Style?,
    /** Fits a `[west, south, east, north]` box, then calls back once the camera lands. */
    private val fly: (DoubleArray, () -> Unit) -> Unit,
    /** The list asked about the view as it is. */
    private val followArea: () -> Unit,
    /** The top row with the rail, and the sheet: under the veil while the search is open, the
     *  first hidden and both out of TalkBack's reach. */
    private val chrome: () -> List<View>,
) {
    private lateinit var button: View
    private lateinit var panel: View
    private lateinit var field: EditText
    private lateinit var clear: View
    private lateinit var results: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var source: TextView
    private lateinit var announce: TextView

    private var answer: PlaceSearch.Answer? = null

    /** The view and text of the request in flight or last answered. */
    private var asked: String? = null

    /** The view alone of the last request, to ask it again after a rotation. */
    private var askedView: String? = null

    /** The languages of the last request, which its answer is in. */
    private var askedIn: String? = null

    /** The search the pinned place was picked from, or null with no pin. */
    private var pinnedFor: String? = null
    private var pinned: Place? = null

    /** Each request's turn: an answer for an older one is dropped. */
    private var turn = 0

    /** Back closes the open search and keeps it. */
    val closeOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = close()
    }

    /** The search open before a recreation, opening again once the view is up; [close] drops it. */
    private var reopen: Runnable? = null

    /** Whether the open search is to have its keyboard ([PlaceSearch.wantsKeyboard]). */
    private var wantsKeyboard = true
    private var keyboardShown = false

    val isOpen: Boolean get() = ::panel.isInitialized && panel.isVisible

    /** The pin, the search it was picked from and the answer, kept across a rotation: the field
     *  keeps its own text, which without them would say a search with no pin. A request in flight
     *  answers the screen that asked, so the next one asks it again. */
    fun save(out: Bundle) {
        out.putString(STATE_PINNED_FOR, pinnedFor)
        pinned?.let { out.putBundle(STATE_PINNED, placeBundle(listOf(it))) }
        out.putBoolean(STATE_OPEN, isOpen || reopen != null)
        out.putBoolean(STATE_KEYBOARD, wantsKeyboard)
        out.putString(STATE_Q, answer?.q)
        out.putString(STATE_ASKED, asked)
        out.putString(STATE_LANGUAGE, askedIn)
        when (val state = answer?.state) {
            is PlaceSearch.Answer.State.Done -> {
                out.putBundle(STATE_PLACES, placeBundle(state.places))
                out.putBoolean(STATE_OUTLINES, state.outlines)
            }
            is PlaceSearch.Answer.State.Failed -> out.putString(STATE_FAILED, state.message)
            PlaceSearch.Answer.State.Loading -> out.putString(STATE_VIEW, askedView)
            null -> Unit
        }
    }

    /** Before the field restores its text, so that text finds its pin still there. */
    private fun restore(saved: Bundle) {
        pinnedFor = saved.getString(STATE_PINNED_FOR)
        pinned = saved.getBundle(STATE_PINNED)?.let(::places)?.firstOrNull()
        wantsKeyboard = saved.getBoolean(STATE_KEYBOARD, true)
        if (saved.getBoolean(STATE_OPEN)) reopen = Runnable { show() }.also(panel::post)
        val q = saved.getString(STATE_Q) ?: return
        saved.getString(STATE_VIEW)?.let { return ask(q, it) }
        // A change of the app's language recreates the screen too: the next search asks in the new one.
        askedIn = saved.getString(STATE_LANGUAGE)
        if (askedIn != language()) return
        val failed = saved.getString(STATE_FAILED)
        val state = if (failed != null) {
            PlaceSearch.Answer.State.Failed(failed)
        } else {
            PlaceSearch.Answer.State.Done(saved.getBundle(STATE_PLACES)?.let(::places) ?: return, saved.getBoolean(STATE_OUTLINES))
        }
        answer = PlaceSearch.Answer(q, state)
        asked = saved.getString(STATE_ASKED)
    }

    private fun placeBundle(places: List<Place>) = Bundle().apply {
        putStringArray("name", places.map { it.name }.toTypedArray())
        putStringArray("detail", places.map { it.detail }.toTypedArray())
        putDoubleArray("lat", places.map { it.lat }.toDoubleArray())
        putDoubleArray("lon", places.map { it.lon }.toDoubleArray())
        putDoubleArray("bbox", places.flatMap { it.bbox }.toDoubleArray())
    }

    private fun places(b: Bundle): List<Place>? {
        val names = b.getStringArray("name") ?: return null
        val details = b.getStringArray("detail") ?: return null
        val lats = b.getDoubleArray("lat") ?: return null
        val lons = b.getDoubleArray("lon") ?: return null
        val boxes = b.getDoubleArray("bbox") ?: return null
        return names.indices.map { i -> Place(names[i], details[i], lats[i], lons[i], boxes.slice(i * 4 until i * 4 + 4)) }
    }

    fun bind(root: View, saved: Bundle?) {
        button = root.findViewById(R.id.place_search_panel)
        panel = root.findViewById(R.id.place_search)
        reopen = null
        field = root.findViewById(R.id.place_search_field)
        clear = root.findViewById(R.id.place_search_clear)
        results = root.findViewById(R.id.place_search_results)
        list = root.findViewById(R.id.place_search_list)
        source = root.findViewById(R.id.place_search_source)
        announce = root.findViewById(R.id.place_search_announce)
        val surface = ContextCompat.getColor(root.context, R.color.hmt_surface)
        panel.setBackgroundColor(ColorUtils.setAlphaComponent(surface, 0x99))
        source.movementMethod = LinkMovementMethod.getInstance()
        root.findViewById<View>(R.id.place_search_button).setOnClickListener { open() }
        root.findViewById<View>(R.id.place_search_cancel).setOnClickListener { cancel() }
        clear.setOnClickListener {
            field.setText("")
            field.requestFocus()
        }
        // A tap on the veil; the row and the card take their own (view_place_search.xml).
        panel.setOnClickListener { close() }
        field.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (action != EditorInfo.IME_ACTION_SEARCH && !enter) return@setOnEditorActionListener false
            // A held hardware Enter repeats: one search, as on the web, not one per repeat.
            if (event == null || (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)) submit()
            true
        }
        field.doAfterTextChanged { onText(it?.toString().orEmpty()) }
        val pad = panel.paddingTop
        // Under the status bar, over the keyboard, and clear of a side's navigation bar or
        // cutout, as the rest of the map's chrome (ChromeInsets).
        ViewCompat.setOnApplyWindowInsetsListener(panel) { _, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val shown = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (isOpen) wantsKeyboard = PlaceSearch.wantsKeyboard(wantsKeyboard, keyboardShown, shown, panel.hasWindowFocus())
            keyboardShown = shown
            val sides = insets.sides()
            // The map's own bottom edge, since the panel has no layout until it first opens.
            val at = IntArray(2).also(root::getLocationInWindow)
            val below = root.rootView.height - (at[1] + root.height)
            panel.updatePadding(
                left = pad + sides.left,
                top = pad + top,
                right = pad + sides.right,
                bottom = pad + PlaceSearch.overKeyboard(keyboard, below),
            )
            insets
        }
        saved?.let(::restore)
    }

    /** The button goes with the rail while an editor has the top of the map, and the search ends,
     *  its pin with it: the pin shows only while the field says its search. */
    fun render(railShown: Boolean) {
        if (!::button.isInitialized) return
        button.isVisible = railShown
        if (!railShown && (answer != null || pinnedFor != null || isOpen || reopen != null || field.text.isNotEmpty())) cancel()
    }

    fun open() {
        if (!isOpen) wantsKeyboard = true
        show()
    }

    private fun show() {
        reopen = null
        if (isOpen) return
        panel.isVisible = true
        chrome().forEachIndexed { i, view ->
            if (i == 0) view.alpha = 0f
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        closeOnBack.isEnabled = true
        ViewCompat.requestApplyInsets(panel)
        renderAnswer()
        field.requestFocus()
        if (wantsKeyboard) askForKeyboard()
    }

    /** Asks for the keyboard once the window has the focus, if the search is still open: without the
     *  focus Android ignores the request. The search can open before that: in a screen made again as
     *  the app comes back (#1102), or by the tap that takes the focus from the other app in split
     *  screen. */
    private fun askForKeyboard() {
        if (field.hasWindowFocus()) {
            // Posted, as the field takes the keyboard's input only after the focus listeners have run;
            // the focus can be gone again by then.
            field.post {
                if (!isOpen) return@post
                if (field.hasWindowFocus()) keyboard()?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) else askForKeyboard()
            }
            return
        }
        field.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus) return
                field.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                askForKeyboard()
            }
        })
    }

    /** The search out of sight, its text, answer and pin kept. */
    fun close() {
        reopen?.let(panel::removeCallbacks)
        reopen = null
        if (!isOpen) return
        keyboard()?.hideSoftInputFromWindow(field.windowToken, 0)
        panel.isVisible = false
        chrome().forEachIndexed { i, view ->
            if (i == 0) view.alpha = 1f
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
        closeOnBack.isEnabled = false
    }

    /** Cancel: the search ends, its pin with it. */
    fun cancel() {
        turn++
        asked = null
        answer = null
        field.setText("")
        unpin()
        renderAnswer()
        close()
    }

    /** The pin back on a style just attached, which has neither its image nor its point. */
    fun attach(style: Style, context: Context) {
        addPinImage(style, context)
        style.getSourceAs<GeoJsonSource>(PlaceSearch.GROUP)?.setGeoJson(PlaceSearch.pinFeatures(pinned))
    }

    private fun onText(text: String) {
        clear.isVisible = text.isNotEmpty()
        if (pinnedFor != null && !PlaceSearch.keepsPin(pinnedFor, text)) unpin()
        if (PlaceSearch.searchText(text).isEmpty()) {
            turn++
            asked = null
            answer = null
        }
        renderAnswer()
    }

    private fun submit() {
        val q = PlaceSearch.searchText(field.text.toString())
        if (q.isEmpty()) return
        val instance = map() ?: return
        val b = instance.projection.visibleRegion.latLngBounds
        val view = PlaceSearch.viewParam(b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth)
        if (requestKey(q, view) == asked) return renderAnswer()
        ask(q, view)
    }

    private fun requestKey(q: String, view: String) = "$view $q"

    /** What HoldMyTrackApi sends as Accept-Language. */
    private fun language() = LocaleList.getDefault().toLanguageTags()

    private fun ask(q: String, view: String) {
        asked = requestKey(q, view)
        askedView = view
        askedIn = language()
        val mine = ++turn
        answer = PlaceSearch.Answer(q, PlaceSearch.Answer.State.Loading)
        renderAnswer(announce = true)
        HoldMyTrackApi.searchPlaces(q, view) { result ->
            if (mine != turn) return@searchPlaces
            val (state, outcome) = result.fold(
                onSuccess = { PlaceSearch.Answer.State.Done(it.places, it.outlines) to if (it.outlines) PlaceSearch.Outcome.OUTLINES else PlaceSearch.Outcome.NOMINATIM },
                onFailure = { PlaceSearch.Answer.State.Failed(FailureText.of(it, field.context.getString(R.string.place_search_failed))) to PlaceSearch.Outcome.FAILED },
            )
            if (!PlaceSearch.reuses(outcome)) asked = null
            answer = PlaceSearch.Answer(q, state)
            renderAnswer(announce = true)
        }
    }

    private fun pick(place: Place) {
        pinnedFor = PlaceSearch.current(answer, field.text.toString())?.q
        pinned = place
        style()?.getSourceAs<GeoJsonSource>(PlaceSearch.GROUP)?.setGeoJson(PlaceSearch.pinFeatures(place))
        close()
        // The user's own move: the list follows it once the map lands.
        fly(PlaceSearch.placeBox(place.bbox).toDoubleArray(), followArea)
    }

    private fun unpin() {
        pinnedFor = null
        if (pinned == null) return
        pinned = null
        style()?.getSourceAs<GeoJsonSource>(PlaceSearch.GROUP)?.setGeoJson(PlaceSearch.pinFeatures(null))
    }

    private fun renderAnswer(announce: Boolean = false) {
        if (!::panel.isInitialized) return
        val current = PlaceSearch.current(answer, field.text.toString())
        list.removeAllViews()
        results.isVisible = current != null
        source.isVisible = false
        results.findViewById<View>(R.id.place_search_line).isVisible = false
        val context = panel.context
        when (val state = current?.state) {
            null -> Unit
            PlaceSearch.Answer.State.Loading -> list.addView(note(context, context.getString(R.string.place_search_searching), failed = false))
            is PlaceSearch.Answer.State.Failed -> list.addView(note(context, state.message, failed = true))
            is PlaceSearch.Answer.State.Done -> {
                if (state.places.isEmpty()) list.addView(note(context, context.getString(R.string.place_search_none), failed = false))
                for (place in state.places) list.addView(row(context, place))
                source.text = credit(context, state.outlines)
                source.isVisible = true
                results.findViewById<View>(R.id.place_search_line).isVisible = true
            }
        }
        if (!announce || current == null) return
        this.announce.text = when (val said = PlaceSearch.announcement(current)) {
            PlaceSearch.Announcement.Searching -> context.getString(R.string.place_search_searching)
            PlaceSearch.Announcement.None -> context.getString(R.string.place_search_none)
            is PlaceSearch.Announcement.Found -> context.resources.getQuantityString(R.plurals.place_search_found, said.n, said.n)
            is PlaceSearch.Announcement.Failed -> said.message
        }
    }

    private fun note(context: Context, text: String, failed: Boolean): View = TextView(context).apply {
        this.text = text
        setTextAppearance(R.style.TextAppearance_HoldMyTrack_BodyMedium)
        setTextColor(ContextCompat.getColor(context, if (failed) R.color.hmt_danger else R.color.hmt_ink_secondary))
        val pad = context.resources.getDimensionPixelSize(R.dimen.hmt_space_16)
        setPadding(pad, pad, pad, pad)
    }

    /** A place found: a pin in a tinted circle, its name, and where it is. */
    private fun row(context: Context, place: Place): View {
        val row = LayoutInflater.from(context).inflate(R.layout.item_place_search, list, false)
        row.findViewById<TextView>(R.id.place_name).text = place.name
        row.findViewById<TextView>(R.id.place_detail).apply {
            text = place.detail
            isVisible = place.detail.isNotEmpty()
        }
        row.contentDescription = if (place.detail.isEmpty()) place.name else "${place.name}, ${place.detail}"
        row.setOnClickListener { pick(place) }
        return row
    }

    /** Under every answer: who searched, or that only the outlines did, and OpenStreetMap's credit. */
    private fun credit(context: Context, outlines: Boolean): CharSequence {
        val by = context.getString(
            when (PlaceSearch.credit(outlines, Session.isDemo)) {
                PlaceSearch.Credit.NOMINATIM -> R.string.place_search_by_nominatim
                PlaceSearch.Credit.OUTLINES -> R.string.place_search_outlines
                PlaceSearch.Credit.OUTLINES_DEMO -> R.string.place_search_outlines_demo
            },
        )
        val contributors = context.getString(R.string.place_search_osm_contributors)
        return SpannableStringBuilder("$by · ").apply {
            val start = length
            append(contributors)
            setSpan(URLSpan("https://www.openstreetmap.org/copyright"), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun keyboard(): InputMethodManager? = field.context.getSystemService(InputMethodManager::class.java)

    /** The pin, in the colors the layers document gives, the shape the web's. */
    private fun addPinImage(style: Style, context: Context) {
        if (style.getImage(PlaceSearch.PIN_IMAGE) != null) return
        val colors = MapLayers.doc(style)?.let(PlaceSearch::pinColors) ?: return
        val unit = context.resources.displayMetrics.density
        val w = 28f
        val h = 36f
        val bitmap = createBitmap((w * unit).toInt(), (h * unit).toInt())
        val canvas = Canvas(bitmap)
        canvas.scale(unit, unit)
        val cx = w / 2
        val cy = 12.5f
        val r = 10.5f
        val tip = h - 1.5f
        val pin = Path().apply {
            moveTo(cx, tip)
            cubicTo(cx - 3, h - 9, cx - r, cy + 7, cx - r, cy)
            arcTo(cx - r, cy - r, cx + r, cy + r, 180f, 180f, false)
            cubicTo(cx + r, cy + 7, cx + 3, h - 9, cx, tip)
            close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        paint.color = colors.fill.toColorInt()
        paint.setShadowLayer(2f, 0f, 1f, 0x59000000)
        canvas.drawPath(pin, paint)
        paint.clearShadowLayer()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = colors.ring.toColorInt()
        canvas.drawPath(pin, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, 4f, paint)
        style.addImage(PlaceSearch.PIN_IMAGE, bitmap)
    }

    private companion object {
        const val STATE_PINNED_FOR = "placeSearch.pinnedFor"
        const val STATE_PINNED = "placeSearch.pinned"
        const val STATE_Q = "placeSearch.q"
        const val STATE_PLACES = "placeSearch.places"
        const val STATE_OUTLINES = "placeSearch.outlines"
        const val STATE_ASKED = "placeSearch.asked"
        const val STATE_LANGUAGE = "placeSearch.language"
        const val STATE_FAILED = "placeSearch.failed"
        const val STATE_VIEW = "placeSearch.view"
        const val STATE_OPEN = "placeSearch.open"
        const val STATE_KEYBOARD = "placeSearch.keyboard"
    }
}
