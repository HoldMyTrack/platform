package dev.holdmytrack.android.draw

import dev.holdmytrack.android.net.DrawnLegJson
import dev.holdmytrack.android.net.DrawnPointJson
import dev.holdmytrack.android.net.DrawnTrackJson
import dev.holdmytrack.android.net.PlanCreateJson
import dev.holdmytrack.android.net.PlanPatchJson
import dev.holdmytrack.android.net.PlanWithDrawingJson
import dev.holdmytrack.android.net.apiJson
import dev.holdmytrack.android.plans.PlanRules
import dev.holdmytrack.android.trimWhiteSpace
import java.security.MessageDigest

/** The Details tab. [date] is a drawn track's alone, as YYYY-MM-DD. */
data class DrawForm(val name: String = "", val trackType: String = DEFAULT_TYPE, val date: String = "") {
    companion object {
        const val DEFAULT_TYPE = "walk"
    }
}

/** Why Save can't send the drawing yet. */
enum class SaveBlock {
    NEEDS_LINE, NEEDS_NAME, NEEDS_DATE, DATE_RANGE, FINDING_PATHS;

    /** Whether the fields are where it's put right. */
    val inFields: Boolean get() = this == NEEDS_NAME || this == NEEDS_DATE || this == DATE_RANGE
}

/** What Save sends for a drawing (root `docs/SPEC.md` FR-3.9, FR-18.2), the web's `saving.ts`. */
internal object DrawSaving {
    const val FIRST_DAY = "1970-01-01"

    /** [today] is the account's. */
    fun block(kind: DrawKind, drawing: Drawing, form: DrawForm, today: String): SaveBlock? = when {
        drawing.points.size < 2 -> SaveBlock.NEEDS_LINE
        kind == DrawKind.PLAN && form.name.trimWhiteSpace().isEmpty() -> SaveBlock.NEEDS_NAME
        kind == DrawKind.TRACK && form.date.isEmpty() -> SaveBlock.NEEDS_DATE
        kind == DrawKind.TRACK && (form.date < FIRST_DAY || form.date > today) -> SaveBlock.DATE_RANGE
        // Last: it passes by itself, and what the person has to do stays said meanwhile.
        drawing.asks.isNotEmpty() -> SaveBlock.FINDING_PATHS
        else -> null
    }

    private fun points(d: Drawing) = d.points.map { DrawnPointJson(it.lat, it.lon) }

    /** A leg with no path goes as the straight line it's drawn as. */
    private fun legs(d: Drawing) = d.legs.map { leg ->
        when {
            leg == Leg.Gap -> DrawnLegJson("gap")
            leg is Leg.Along && leg.path != null -> DrawnLegJson("paths", leg.path.map { listOf(it.lon, it.lat) })
            else -> DrawnLegJson("freehand")
        }
    }

    /** The drawing a plan was saved as. The kind its paths follow isn't kept, so a leg changed later
     *  follows [PathKind.TRAILS]. */
    fun drawing(plan: PlanWithDrawingJson) = Drawing(
        plan.points.map { Place(it.lon, it.lat) },
        plan.legs.map { leg ->
            when (leg.mode) {
                "paths" -> Leg.Along(PathKind.TRAILS, leg.path.orEmpty().map { Place(it[0], it[1]) })
                "gap" -> Leg.Gap
                else -> Leg.Straight
            }
        },
    )

    /** The id is made from the rest, so the same drawing sent again after a lost answer is the same
     *  plan, and one changed in between is a plan of its own. */
    fun plan(d: Drawing, form: DrawForm): PlanCreateJson {
        val body = PlanCreateJson("", form.name.trimWhiteSpace(), form.trackType, points(d), legs(d))
        return body.copy(externalId = contentId(apiJson.encodeToString(PlanCreateJson.serializer(), body)))
    }

    /** What an Edit of the plan opened as [was] writes, or null for nothing. The drawing goes only when
     *  it changed, with the version it was made from. */
    fun change(was: PlanWithDrawingJson, d: Drawing, form: DrawForm, over: Boolean): PlanPatchJson? {
        val fields = PlanRules.edit(was.name, was.trackType, form.name, form.trackType)
        val drawn = d.takeIf { it != drawing(was) }
        if (drawn == null && (fields == null || fields.isEmpty)) return null
        return PlanPatchJson(
            fields?.name, fields?.trackType, drawn?.let(::points), drawn?.let(::legs),
            baseUpdatedAt = was.updatedAt.takeIf { drawn != null && !over },
        )
    }

    /** Whether [now], as the server has it, is what an Edit to [d] and [form] left: a save whose answer
     *  was lost, sent again, is turned away as made from an older version. */
    fun landed(now: PlanWithDrawingJson, d: Drawing, form: DrawForm): Boolean {
        fun same(a: Double, b: Double) = kotlin.math.abs(a - b) < 1.5e-6
        val points = points(d)
        val legs = legs(d)
        return now.name == form.name.trimWhiteSpace() && now.trackType == form.trackType &&
            now.points.size == points.size && now.points.zip(points).all { (a, b) -> same(a.lat, b.lat) && same(a.lon, b.lon) } &&
            now.legs.size == legs.size && now.legs.zip(legs).all { (a, b) ->
                a.mode == b.mode && a.path.orEmpty().size == b.path.orEmpty().size &&
                    a.path.orEmpty().zip(b.path.orEmpty()).all { (p, q) -> same(p[0], q[0]) && same(p[1], q[1]) }
            }
    }

    /** The id is made as a plan's is. */
    fun track(d: Drawing, form: DrawForm): DrawnTrackJson {
        val body = DrawnTrackJson("", form.date, form.trackType, form.name.trimWhiteSpace().ifEmpty { null }, points(d), legs(d))
        return body.copy(externalId = contentId(apiJson.encodeToString(DrawnTrackJson.serializer(), body)))
    }

    private fun contentId(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).take(16).joinToString("") { "%02x".format(it) }
}
