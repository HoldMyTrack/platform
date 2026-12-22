package dev.holdmytrack.android.map

import dev.holdmytrack.android.net.Place
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import java.util.Locale

/**
 * The map's place search (`apps/docs/SPEC.md` FR-2.14, root `docs/SPEC.md` FR-4.15): what a
 * search sends, which answer the field shows, and the pin on the place picked. The text, the reuse
 * of an answer, the box and the pin are shared rules (`testdata/client-rules/place-*.json`).
 */
object PlaceSearch {
    /** The layers document's group, and its GeoJSON source, holding the pin. */
    const val GROUP = "searched-place"

    /** The pin's image, which the app draws in the colors the document gives. */
    const val PIN_IMAGE = "searched-place-pin"

    /** The longest search the server takes, in characters (`services/server/api/paths/places.yaml`). */
    const val MAX_QUERY = 200

    /** What Go's `unicode.IsSpace` counts as space: the server's `strings.Fields` splits on these. */
    private fun isSpace(c: Int): Boolean = c in 0x09..0x0D || c == 0x20 || c == 0x85 || c == 0xA0 || c == 0x1680 ||
        c in 0x2000..0x200A || c == 0x2028 || c == 0x2029 || c == 0x202F || c == 0x205F || c == 0x3000

    private fun isControl(c: Int): Boolean = Character.getType(c) == Character.CONTROL.toInt()

    /**
     * What a search sends, as the server reads it: each run of space one space, none at the ends,
     * empty when there is nothing to send. Control characters, which the server refuses and no one
     * sees in the field, are dropped; the text is cut to [MAX_QUERY] characters (code points, as
     * the server counts them).
     */
    fun searchText(input: String): String {
        val words = mutableListOf<String>()
        val word = StringBuilder()
        input.codePoints().forEach { c ->
            when {
                isSpace(c) -> if (word.isNotEmpty()) words += word.toString().also { word.clear() }
                !isControl(c) -> word.appendCodePoint(c)
            }
        }
        if (word.isNotEmpty()) words += word.toString()
        val joined = words.joinToString(" ")
        val cut = if (joined.codePointCount(0, joined.length) > MAX_QUERY) joined.substring(0, joined.offsetByCodePoints(0, MAX_QUERY)) else joined
        return cut.trimEnd(' ')
    }

    /** The map's view as the endpoint's `bbox`: west,south,east,north. The server rounds it
     *  outward and decides which views to ignore (root `docs/IMPLEMENTATION.md` §4.37). */
    fun viewParam(west: Double, south: Double, east: Double, north: Double): String =
        listOf(west, south, east, north).joinToString(",") { String.format(Locale.ROOT, "%.4f", it) }

    /** A found place's box as the camera fits it: a place across the antimeridian comes with west
     *  greater than east, and goes east past 180 instead. */
    fun placeBox(bbox: List<Double>): List<Double> {
        val (west, south, east, north) = bbox
        return listOf(west, south, if (east < west) east + 360 else east, north)
    }

    /** Where a search stands: asked, answered from Nominatim or from the outlines, or failed. */
    enum class Outcome { LOADING, NOMINATIM, OUTLINES, FAILED }

    /** Whether the same search over the same view shows this outcome again instead of asking: each
     *  request takes one of Nominatim's slots. An answer from the outlines or a failure is asked
     *  again, since Nominatim may answer now; the server caches neither. */
    fun reuses(outcome: Outcome): Boolean = outcome == Outcome.LOADING || outcome == Outcome.NOMINATIM

    /** The line under the results that says who answered. */
    enum class Credit { NOMINATIM, OUTLINES, OUTLINES_DEMO }

    /** Which line an answer gets. The demo never reaches Nominatim, so its line doesn't suggest
     *  that a later search finds more. */
    fun credit(outlines: Boolean, demo: Boolean): Credit = when {
        !outlines -> Credit.NOMINATIM
        demo -> Credit.OUTLINES_DEMO
        else -> Credit.OUTLINES
    }

    /** Whether the field's [text] keeps the pin on the place picked from the search [pickedFor]:
     *  only while it still says that search, so any edit that changes it, emptying it included,
     *  takes the pin away. */
    fun keepsPin(pickedFor: String?, text: String): Boolean = pickedFor != null && searchText(text) == pickedFor

    /** A search's answer, with the text [q] it asked for. */
    data class Answer(val q: String, val state: State) {
        sealed interface State {
            data object Loading : State
            data class Done(val places: List<Place>, val outlines: Boolean) : State
            data class Failed(val message: String) : State
        }
    }

    /** The answer shown under the field's [text]: only the one for what it says, so an edit hides
     *  an answer until that is asked, or the text is back. */
    fun current(answer: Answer?, text: String): Answer? = answer?.takeIf { it.q == searchText(text) }

    /** What TalkBack hears for an answer. */
    sealed interface Announcement {
        data object Searching : Announcement
        data object None : Announcement
        data class Found(val n: Int) : Announcement
        data class Failed(val message: String) : Announcement
    }

    fun announcement(answer: Answer): Announcement = when (val state = answer.state) {
        Answer.State.Loading -> Announcement.Searching
        is Answer.State.Failed -> Announcement.Failed(state.message)
        is Answer.State.Done -> if (state.places.isEmpty()) Announcement.None else Announcement.Found(state.places.size)
    }

    /** How far the open search keeps off its own bottom edge to clear the [keyboard], which is
     *  measured from the window's: the bottom bar stays [below] the search, under the keyboard. */
    fun overKeyboard(keyboard: Int, below: Int): Int = (keyboard - below).coerceAtLeast(0)

    /** Whether the open search is to have its keyboard when its screen is made again, from what it
     *  was to have ([wanted]) and the keyboard going from [was] showing to [shown]. Only the person
     *  puts it away while the window has the focus ([focused]): as the app is left, the focus goes
     *  first. */
    fun wantsKeyboard(wanted: Boolean, was: Boolean, shown: Boolean, focused: Boolean): Boolean =
        if (focused && was != shown) shown else wanted

    /** The pin's source data: the picked place's point, or nothing. */
    fun pinFeatures(place: Place?): FeatureCollection =
        FeatureCollection.fromFeatures(listOfNotNull(place?.let { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }))

    /** The pin's colors, which the document gives and the app draws its shape in. */
    fun pinColors(doc: MapLayersDoc.Doc): MapLayersDoc.Pin? = doc.group(GROUP)?.layers?.firstNotNullOfOrNull { it.pin }
}
