package dev.holdmytrack.android.net

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The files of one pick, or the tracks of one sync, which share one notification (root
 * `docs/IMPLEMENTATION.md` §4.36). Each request goes with a [Part]; [sending] tells the server
 * meanwhile that more is coming, and at the end that nothing more is, when its last request
 * doesn't say so by itself.
 */
class SendBatch(
    private val kind: Kind,
    /** `POST /v2/uploads/batch`. */
    private val tell: suspend (batch: String, done: Boolean) -> Unit = ::tellServer,
    /** Where the end is told: it outlives a screen that cancelled the batch by closing. */
    private val ending: CoroutineScope = endings,
    /** The session's token: a batch whose session ended or changed tells nothing more. */
    private val session: () -> String? = { Session.token },
) {
    enum class Kind { UPLOAD, SYNC }

    /** What a request says of its batch: the [batch]'s id, and how many are still to come after it. */
    data class Part(val batch: String, val remaining: Int)

    val id: String = UUID.randomUUID().toString()

    private var asked = false
    private var owner: String? = null
    private var status: Int? = null
    private var remaining = 0

    /** The next request's part; its [answered] follows, or none came. */
    fun part(remaining: Int): Part {
        if (!asked) owner = session()
        asked = true
        status = null
        this.remaining = remaining.coerceIn(0, if (kind == Kind.SYNC) MAX_TRACKS else MAX_FILES)
        return Part(id, this.remaining)
    }

    fun answered(status: Int) {
        this.status = status
    }

    /** Runs [block], the batch's requests. Its end is told even when [block] was cancelled. */
    suspend fun <T> sending(block: suspend () -> T): T = coroutineScope {
        val beat = launch {
            while (true) {
                delay(BEAT_MS)
                if (asked) runCatching { tell(id, false) }
            }
        }
        try {
            block()
        } finally {
            beat.cancel()
            // Signed out meanwhile: there is no account left to tell for.
            if (asked && session() == owner) {
                // Failing, it is let go: the server stops waiting by itself after 3 minutes.
                if (done(kind, status, remaining)) ending.launch { runCatching { tell(id, true) } } else onEnded()
            }
        }
    }

    companion object {
        private const val BEAT_MS = 60_000L
        private val endings = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private const val MAX_FILES = 100
        private const val MAX_TRACKS = 5_000

        /** Heard once the server knows a batch's end, told or from its last request, so it may have
         *  announced it. */
        @Volatile
        var onEnded: () -> Unit = {}

        private suspend fun tellServer(batch: String, done: Boolean) {
            HoldMyTrackApi.tellBatch(batch, done)
            if (done) onEnded()
        }

        /** Whether the batch's end has to be told, from its last request: the [status] it was
         *  answered with, null for no answer, and the [remaining] it declared
         *  (`testdata/client-rules/batch-done.json`). */
        fun done(kind: Kind, status: Int?, remaining: Int): Boolean {
            val recorded = if (kind == Kind.UPLOAD) status in setOf(200, 202, 422) else status == 200
            return !recorded || remaining > 0
        }
    }
}
