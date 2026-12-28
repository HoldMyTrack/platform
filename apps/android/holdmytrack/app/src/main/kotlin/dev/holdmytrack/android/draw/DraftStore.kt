package dev.holdmytrack.android.draw

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.net.apiJson
import java.io.File
import java.util.concurrent.Executors
import kotlinx.serialization.Serializable

/** A new drawing not saved yet. */
data class Draft(
    val drawing: Drawing,
    val form: DrawForm,
    val joining: Joining,
    /** How far off a path its points may be ([LegPaths.snaps]): a leg looked up later needs it. */
    val snaps: Map<Place, Double> = emptyMap(),
)

/**
 * The account's unfinished new drawings, one plan and one track, in one file on the phone, so
 * closing the editor or losing the app loses nothing. The file names its account, is used only for
 * it and goes with the session ([init]).
 */
internal object DraftStore {
    @Serializable
    internal data class LegFile(val kind: String? = null, val path: List<List<Double>>? = null, val miss: String? = null, val gap: Boolean = false)

    @Serializable
    internal data class DraftFile(
        val points: List<List<Double>>, val legs: List<LegFile>, val name: String, val type: String, val date: String, val joining: String? = null,
        /** `[lon, lat, meters]` each. */
        val snaps: List<List<Double>> = emptyList(),
    )

    @Serializable
    internal data class DraftsFile(val account: String, val plan: DraftFile? = null, val track: DraftFile? = null)

    /** One thread, so reads, writes and the clearing stay in order. */
    private val io = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** From the Application, so a sign-out clears it in a process that never drew. */
    fun init(context: Context) {
        val app = context.applicationContext
        Session.onClear { io.execute { file(app).delete() } }
    }

    private fun file(app: Context) = AtomicFile(File(app.filesDir, "drawings.json"))

    private fun readFile(app: Context, account: String): DraftsFile =
        decode(runCatching { file(app).readFully().decodeToString() }.getOrNull(), account)

    /** [account]'s draft of [kind], on the main thread; null for none. */
    fun read(context: Context, account: String, kind: DrawKind, onRead: (Draft?) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val kept = readFile(app, account)
            val draft = runCatching { (if (kind == DrawKind.PLAN) kept.plan else kept.track)?.toDraft() }.getOrNull()
            main.post { onRead(draft) }
        }
    }

    /** Keeps [draft] in place of the last one of [kind], or drops it with null. */
    fun write(context: Context, account: String, kind: DrawKind, draft: Draft?) {
        val app = context.applicationContext
        io.execute {
            val file = draft?.toFile()
            val next = readFile(app, account).let { if (kind == DrawKind.PLAN) it.copy(plan = file) else it.copy(track = file) }
            val target = file(app)
            val out = runCatching { target.startWrite() }.getOrNull() ?: return@execute
            runCatching { out.write(encode(next).encodeToByteArray()) }
                .onSuccess { target.finishWrite(out) }
                .onFailure {
                    Log.w("DraftStore", "drawing not kept", it)
                    target.failWrite(out)
                }
        }
    }

    internal fun encode(file: DraftsFile): String = apiJson.encodeToString(DraftsFile.serializer(), file)

    /** [text] as [account]'s, or empty for another account's, or one this build can't read. */
    internal fun decode(text: String?, account: String): DraftsFile =
        text?.let { runCatching { apiJson.decodeFromString(DraftsFile.serializer(), it) }.getOrNull() }?.takeIf { it.account == account }
            ?: DraftsFile(account)

    private fun pairs(line: List<Place>) = line.map { listOf(it.lon, it.lat) }
    private fun places(line: List<List<Double>>) = line.map { Place(it[0], it[1]) }
    private fun kind(wire: String) = PathKind.entries.first { it.wire == wire }

    internal fun Draft.toFile() = DraftFile(
        pairs(drawing.points),
        drawing.legs.map { leg ->
            when (leg) {
                Leg.Straight -> LegFile()
                Leg.Gap -> LegFile(gap = true)
                is Leg.Along -> LegFile(leg.kind.wire, leg.path?.let(::pairs), leg.miss?.wire)
            }
        },
        form.name, form.trackType, form.date, joining.kind?.wire,
        drawing.points.distinct().mapNotNull { p -> snaps[p]?.let { listOf(p.lon, p.lat, it) } },
    )

    internal fun DraftFile.toDraft() = Draft(
        Drawing(
            places(points),
            legs.map { leg ->
                when {
                    leg.gap -> Leg.Gap
                    leg.kind == null -> Leg.Straight
                    else -> Leg.Along(kind(leg.kind), leg.path?.let(::places), leg.miss?.let { wire -> Miss.entries.first { it.wire == wire } })
                }
            },
        ),
        DrawForm(name, type, date),
        Joining(joining?.let(::kind)),
        snaps.associate { Place(it[0], it[1]) to it[2] },
    )
}
