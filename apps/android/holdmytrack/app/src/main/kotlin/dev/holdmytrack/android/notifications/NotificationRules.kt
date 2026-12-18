package dev.holdmytrack.android.notifications

/**
 * What the notifications do, as values (`docs/SPEC.md` FR-9.7, `apps/docs/SPEC.md` FR-2.13), each
 * rule with its cases in `testdata/client-rules/notification-*.json`.
 */
object NotificationRules {

    /** Three pop-ups at most are up at once. */
    const val MAX_POP_UPS = 3

    /** How long a success stays up, while it can be seen. */
    const val POP_UP_MS = 6_000L

    /** What the pop-ups go by, of one notification: when it ended and when it was announced, in
     *  epoch milliseconds. */
    data class Heard(val id: Long, val at: Long, val announcedAt: Long, val new: Boolean, val quiet: Boolean)

    /** [since]: the newest announcement known, null before the first read. [passed]: the highest
     *  id known of those that only pop up. */
    data class Known(val since: Long? = null, val passed: Long = 0)

    /** Which of a read's notifications pop up, oldest first, and what is known after it. */
    fun popUps(known: Known, listed: List<Heard>, passing: List<Heard>, listOpen: Boolean): Pair<Known, List<Long>> {
        val newest = listed.maxOfOrNull { it.announcedAt } ?: 0
        val passed = maxOf(known.passed, passing.maxOfOrNull { it.id } ?: 0)
        // The first read: all of it finished while the app was closed.
        val since = known.since ?: return Known(newest, passed) to emptyList()
        val due = listed.filter { it.new && !it.quiet && !listOpen && it.announcedAt > since } + passing.filter { it.id > known.passed }
        return Known(maxOf(since, newest), passed) to due.sortedWith(compareBy({ it.announcedAt }, { it.at }, { it.id })).map { it.id }
    }

    /** A pop-up on the screen; [passing], one the list doesn't hold. */
    data class Shown(val id: Long, val failed: Boolean, val passing: Boolean)

    /** Which of [shown], newest first, closes when there are too many; null while they fit. */
    fun givesWay(shown: List<Shown>): Long? {
        if (shown.size <= MAX_POP_UPS) return null
        val oldest = shown.lastOrNull { !it.failed && !it.passing } ?: shown.lastOrNull { it.failed } ?: shown.last()
        return oldest.id
    }

    enum class Place { LIST, POP_UP }

    enum class Tap { EXPAND, LIST, OPEN, NONE }

    /** What a tap does on one naming [items] files, whose target this app [opens] or not. */
    fun tap(place: Place, items: Int, opens: Boolean): Tap = when {
        items > 0 -> if (place == Place.LIST) Tap.EXPAND else Tap.LIST
        opens -> Tap.OPEN
        else -> Tap.NONE
    }

    /** The app's screen for a notification's target. */
    sealed interface Screen {
        data class Track(val id: String, val day: String) : Screen
        data object Library : Screen
        data object Privacy : Screen
        data object DataDownload : Screen
        data object Trips : Screen

        /** A page of the site, at [path]. */
        data class Page(val path: String) : Screen
    }

    /** The screen for a target's [kind], [id] and [day]; null for one this build can't open. */
    fun screen(kind: String?, id: String?, day: String?): Screen? = when (kind) {
        "track" -> if (id.isNullOrEmpty() || day.isNullOrEmpty()) null else Screen.Track(id, day)
        "library" -> Screen.Library
        "private_locations" -> Screen.Privacy
        "data_download" -> Screen.DataDownload
        "trips" -> Screen.Trips
        "page" -> id?.takeIf { it.startsWith("/") && !it.startsWith("//") }?.let { Screen.Page(it) }
        else -> null
    }

    /** The You tab's badge: [text] empty is a dot. */
    data class Badge(val text: String, val failed: Boolean)

    fun badge(unseen: Int, unreadFailure: Boolean): Badge? = when {
        unseen > 0 -> Badge(if (unseen > 99) "99+" else "$unseen", unreadFailure)
        unreadFailure -> Badge("", failed = true)
        else -> null
    }

    /** Rows of the list, newest first, and what the page after them is asked by. */
    data class Pages<T>(val rows: List<T>, val next: String?)

    /** The open list after its newest [page] is read again, ordered by [at], then [id]. */
    fun <T> pages(held: Pages<T>, page: Pages<T>, id: (T) -> Long, at: (T) -> Long): Pages<T> {
        val last = page.rows.lastOrNull() ?: return page
        if (page.next == null) return page
        val ids = page.rows.mapTo(HashSet(), id)
        // Nothing joins up: rows between the two weren't read.
        if (held.rows.none { id(it) in ids }) return page
        val under = held.rows.filter { id(it) !in ids && compareValuesBy(it, last, at, id) < 0 }
        return if (under.isEmpty()) page else Pages(page.rows + under, held.next)
    }

    /** Seconds until the next read while the app is in front. */
    fun check(processing: Boolean): Int = if (processing) 2 else 60
}
