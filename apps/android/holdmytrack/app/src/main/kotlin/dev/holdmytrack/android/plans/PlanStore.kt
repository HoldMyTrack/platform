package dev.holdmytrack.android.plans

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Log
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.net.PlanJson
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.net.apiJson
import dev.holdmytrack.android.net.toJson
import dev.holdmytrack.android.net.toPlan
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.serialization.Serializable

/**
 * The account's plans as last read, and which one is pinned, in one file on the phone, so both open
 * without signal (`apps/docs/SPEC.md` FR-2.15). The file names its account and is used only for it.
 * It goes with the session ([init]), and so do the GPX files made to share ([shareDir]).
 */
object PlanStore {
    data class Kept(val plans: List<Plan>, val pinned: String?)

    @Serializable
    internal data class KeptFile(val account: String, val pinned: String? = null, val plans: List<PlanJson>)

    /** One thread, so reads, writes and the clearing stay in order. */
    private val io = Executors.newSingleThreadExecutor()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** From the Application, so a sign-out clears it in a process that never opened Plans. */
    fun init(context: Context) {
        val app = context.applicationContext
        Session.onClear { io.execute { clear(app) } }
    }

    private fun clear(app: Context) {
        file(app).delete()
        shareDir(app).deleteRecursively()
    }

    private fun file(app: Context) = AtomicFile(File(app.filesDir, "plans.json"))

    /** Where a plan's GPX waits for the app it's shared with ([PlanShare]). */
    fun shareDir(app: Context) = File(app.cacheDir, "shared-plans")

    /** A folder in [dir] for one share: the app that got an earlier one may still have to read it,
     *  so those go only once they're [SHARE_KEPT_MS] old at [now]. */
    internal fun newShareFolder(dir: File, now: Long): File {
        dir.listFiles().orEmpty().filter { now - it.lastModified() > SHARE_KEPT_MS }.forEach { it.deleteRecursively() }
        return File(dir, UUID.randomUUID().toString()).apply { mkdirs() }
    }

    internal const val SHARE_KEPT_MS = 24 * 60 * 60 * 1000L

    /** What's kept for [account], on the main thread; null for nothing. */
    fun read(context: Context, account: String, onRead: (Kept?) -> Unit) {
        val app = context.applicationContext
        io.execute {
            val kept = decode(runCatching { file(app).readFully().decodeToString() }.getOrNull(), account)
            main.post { onRead(kept) }
        }
    }

    fun write(context: Context, account: String, kept: Kept) {
        val app = context.applicationContext
        io.execute {
            val target = file(app)
            val out = runCatching { target.startWrite() }.getOrNull() ?: return@execute
            runCatching { out.write(encode(kept, account).encodeToByteArray()) }
                .onSuccess { target.finishWrite(out) }
                .onFailure {
                    Log.w("PlanStore", "plans not kept", it)
                    target.failWrite(out)
                }
        }
    }

    internal fun encode(kept: Kept, account: String): String =
        apiJson.encodeToString(KeptFile.serializer(), KeptFile(account, kept.pinned, kept.plans.map { it.toJson() }))

    /** [text] as [account]'s, or null for another account's, or one this build can't read. */
    internal fun decode(text: String?, account: String): Kept? {
        val file = text?.let { runCatching { apiJson.decodeFromString(KeptFile.serializer(), it) }.getOrNull() } ?: return null
        return if (file.account == account) Kept(file.plans.map { it.toPlan() }, file.pinned) else null
    }
}
