package dev.holdmytrack.android.notifications

import android.util.Log
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.AppNotification
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.NotificationTarget
import dev.holdmytrack.android.net.SendBatch
import dev.holdmytrack.android.net.Session
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The account's notifications (`apps/docs/SPEC.md` FR-2.13): the list, the You tab's badge and the
 * pop-ups, read from `GET /v2/notifications` while the app is in front ([start], [stop]).
 *
 * Process-wide, so what finished while the app was behind another still pops up on the way back,
 * and a rotation keeps the pop-ups and their time. A new process knows nothing, and its first read
 * pops nothing up ([NotificationRules.popUps]).
 */
object Notifications {

    private const val TAG = "Notifications"
    private const val TICK_MS = 1_000L

    /** A pop-up and how long it stays; a failure's [leftMs] is null, until closed. */
    class PopUp(val notification: AppNotification, val passing: Boolean, var leftMs: Long?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val listeners = mutableSetOf<() -> Unit>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var reader: Any? = null

    private var known = NotificationRules.Known()
    private var held = NotificationRules.Pages<AppNotification>(emptyList(), null)

    /** When the newest was announced, null with none. */
    var latest: String? = null
        private set

    /** Bumped by a change made here and by the account going: a read asked before it is dropped. */
    private var changes = 0

    /** The list opens: its next read starts it again from the newest page, the rest being stale. */
    private var restart = false

    /** Null until the first read. */
    var rows: List<AppNotification>? = null
        private set

    /** Not while the list is to start again, which would drop what came. */
    val hasMore: Boolean get() = held.next != null && !restart
    var unread = 0
        private set
    var unseen = 0
        private set
    var badge: NotificationRules.Badge? = null
        private set

    /** Newest first, as they stack. */
    var popUps: List<PopUp> = emptyList()
        private set

    /** The id of the last of the app's own ([say]). */
    private var said = 0L

    /** The rows showing their files. */
    var expanded: Set<Long> = emptySet()
        private set

    private var listOpen = false

    /** Mark all as read since the list opened: the pages after it are older, so read too, though
     *  the server may answer one before it has taken the mark. */
    private var allRead = false

    /** Marks the server hasn't taken yet: a read meanwhile may be from before them. */
    private var marking = 0

    /** Whether this account has notifications: the demo has none. */
    val offered: Boolean get() = Session.isSignedIn && Session.emailVerified && !Session.isDemo

    init {
        Session.onClear { scope.launch { forget() } }
        SendBatch.onEnded = ::refresh
    }

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** The app came to the front: read now, then again and again ([NotificationRules.check]), and
     *  at once when the last of what was [processing] ends. [screen] stops it: one that is
     *  finishing can stop after the next has started, and must not stop the next one's. */
    fun start(screen: Any, processing: () -> Boolean) {
        reader = screen
        loop?.cancel()
        loop = scope.launch {
            while (true) {
                var busy = processing()
                read()
                var waited = 0L
                while (true) {
                    if (withTimeoutOrNull(TICK_MS) { wake.receive() } != null) break
                    waited += TICK_MS
                    val now = processing()
                    if (busy && !now || waited >= NotificationRules.check(now) * 1_000L) break
                    busy = now
                }
            }
        }
    }

    fun stop(screen: Any) {
        if (reader !== screen) return
        reader = null
        loop?.cancel()
        loop = null
    }

    /** Something ended that may have made one: read now. */
    fun refresh() {
        wake.trySend(Unit)
    }

    private suspend fun read() {
        if (!offered) return
        val asked = changes
        val page = try {
            HoldMyTrackApi.notifications()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not read the notifications", e)
            if (e is ApiException && e.code == 401) forget()
            return
        }
        // Marked read or signed out meanwhile: the answer is from before it. A mark still on its
        // way reads again once taken.
        if (marking > 0) return
        if (asked != changes) return refresh()
        val newest = NotificationRules.Pages(page.rows, page.next)
        held = if (restart) newest else NotificationRules.pages(held, newest, { it.id }, { it.atMicros })
        restart = false
        rows = held.rows
        latest = page.latest
        unread = page.unread
        unseen = page.unseen
        badge = NotificationRules.badge(page.unseen, page.unreadFailure)
        val (next, show) = NotificationRules.popUps(known, page.rows.map { it.heard() }, page.passing.map { it.heard() }, listOpen)
        known = next
        val passing = page.passing.mapTo(HashSet()) { it.id }
        val byId = (page.rows + page.passing).associateBy { it.id }
        for (id in show) popUp(byId.getValue(id), id in passing)
        changed()
        // What lands while the list is open has been seen.
        if (listOpen && page.unseen > 0) seen()
    }

    private fun AppNotification.heard() = NotificationRules.Heard(id, at.toEpochMilli(), announced.toEpochMilli(), new, quiet)

    /** Pops [text] up as the app's own word, under what the server says next: not in the list, nor counted. */
    fun say(text: String) {
        val now = Instant.now()
        // Below zero: the server's ids never are.
        val own = AppNotification(--said, now, now.toString(), text, failed = false, read = true, new = false, quiet = false, target = null, items = emptyList())
        popUp(own, passing = true)
        changed()
    }

    private fun popUp(n: AppNotification, passing: Boolean) {
        // Announced again, it takes its old pop-up's place.
        popUps = listOf(PopUp(n, passing, if (n.failed) null else NotificationRules.POP_UP_MS)) + popUps.filter { it.notification.id != n.id }
        NotificationRules.givesWay(popUps.map { NotificationRules.Shown(it.notification.id, it.notification.failed, it.passing) })?.let { id ->
            popUps = popUps.filter { it.notification.id != id }
        }
    }

    /** The pop-ups have been in sight for [ms] more. */
    fun sighted(ms: Long) {
        val over = popUps.filter { p ->
            p.leftMs = p.leftMs?.minus(ms)
            p.leftMs?.let { it <= 0 } ?: false
        }
        if (over.isEmpty()) return
        popUps = popUps - over.toSet()
        changed()
    }

    fun close(popUp: PopUp) {
        popUps = popUps - popUp
        changed()
    }

    /** The list is in front: it shows what the pop-ups say, except the passing ones, and the
     *  badge's count starts again. */
    fun listOpened() {
        listOpen = true
        restart = true
        allRead = false
        popUps = popUps.filter { it.passing }
        changed()
        seen()
    }

    fun listClosed() {
        listOpen = false
    }

    /** Read again only once the server took it: a failing write would repeat with every read. */
    private fun seen() = write { HoldMyTrackApi.notificationsSeen() }

    private fun write(failed: () -> Unit = {}, marks: Boolean = false, send: suspend () -> Unit) {
        if (marks) marking++
        scope.launch {
            try {
                send()
                if (marks) marking--
                refresh()
            } catch (e: CancellationException) {
                if (marks) marking--
                throw e
            } catch (e: Exception) {
                if (marks) marking--
                Log.w(TAG, "could not mark the notifications", e)
                failed()
            }
        }
    }

    fun toggle(id: Long) {
        expanded = if (id in expanded) expanded - id else expanded + id
        changed()
    }

    /** A pop-up naming files opens the list on them. */
    fun expand(id: Long) {
        expanded = expanded + id
        changed()
    }

    fun markRead(n: AppNotification) {
        // As it is held: one announced again since [n] was drawn has more to show, and is left to the server.
        val current = held.rows.find { it.id == n.id } ?: n
        if (current.read) return
        if (current.announcedAt == n.announcedAt) {
            changes++
            held = held.copy(rows = held.rows.map { if (it.id == n.id) it.copy(read = true, new = false) else it })
            rows = held.rows
            unread = maxOf(0, unread - 1)
            changed()
        }
        write(::notMarked, marks = true) { HoldMyTrackApi.notificationsRead(n.id, n.announcedAt) }
    }

    /** The rows read here aren't: the list starts again, since a read corrects only its newest page. */
    private fun notMarked() {
        restart = true
        allRead = false
        refresh()
    }

    fun markAllRead() {
        val through = latest ?: return
        changes++
        allRead = true
        held = held.copy(rows = held.rows.map { it.copy(read = true, new = false) })
        rows = held.rows
        unread = 0
        changed()
        write(::notMarked, marks = true) { HoldMyTrackApi.notificationsRead(null, through) }
    }

    /** Show more: the page after the last row. [done] hears whether it came. */
    fun more(done: (Boolean) -> Unit) {
        val after = held.next ?: return done(true)
        scope.launch {
            val page = try {
                HoldMyTrackApi.notifications(after)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not read more notifications", e)
                return@launch done(false)
            }
            // The list started again meanwhile: these rows would leave a gap.
            if (held.next == after && !restart) {
                val ids = held.rows.mapTo(HashSet()) { it.id }
                val older = page.rows.filter { it.id !in ids }.map { if (allRead) it.copy(read = true, new = false) else it }
                held = NotificationRules.Pages(held.rows + older, page.next)
                rows = held.rows
            }
            done(true)
            changed()
        }
    }

    private fun forget() {
        changes++
        known = NotificationRules.Known()
        allRead = false
        held = NotificationRules.Pages(emptyList(), null)
        rows = null
        latest = null
        unread = 0
        unseen = 0
        badge = null
        popUps = emptyList()
        expanded = emptySet()
        changed()
    }
}

/** The screen this target opens, when this build knows it. */
fun NotificationTarget?.screen(): NotificationRules.Screen? =
    NotificationRules.screen(this?.kind, this?.id, this?.day)
