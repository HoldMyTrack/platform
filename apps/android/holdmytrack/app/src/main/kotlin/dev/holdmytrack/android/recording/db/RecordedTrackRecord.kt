package dev.holdmytrack.android.recording.db

import dev.holdmytrack.android.net.SyncTrackJson
import dev.holdmytrack.android.net.SyncPointJson
import dev.holdmytrack.android.recording.RecordedPoint

/**
 * One GPS recording, persisted locally by `RecordingService` the moment it stops rather than
 * submitted immediately — submission is a separate, explicit step (ticked on the Sync tab and
 * sent), after which the row is deleted from the device. A failed submit leaves the row as it
 * is, still listed, to be sent again.
 *
 * [id] is the same client-generated UUID used as `external_id` on the wire
 * (`docs/IMPLEMENTATION.md` §4.0.4) — minted once at Start (it keys the recording's journal,
 * `LiveRecordingJournal`, too), stable through edits and retries.
 */
data class RecordedTrackRecord(
    val id: String,
    val name: String,
    val description: String,
    val trackType: String,
    val startedAtMs: Long,
    val distanceMeters: Double,
    val durationSeconds: Long,
    val points: List<RecordedPoint>,
    val createdAtMs: Long,
)

/** Where each stretch starts in [RecordedTrackRecord.points]: 0, and each first fix after a pause. */
fun RecordedTrackRecord.stretches(): List<Int> = listOf(0) + points.indices.filter { it > 0 && points[it].startsStretch }

/** The recording as one batch entry of `POST /v2/sync/tracks` (`docs/IMPLEMENTATION.md`
 *  §4.0.3/§4.0.4). */
internal fun RecordedTrackRecord.toSyncTrack() = SyncTrackJson(
    externalId = id,
    trackType = trackType,
    name = name,
    description = description,
    points = points.map { SyncPointJson(lat = it.lat, lon = it.lon, elevationM = it.elevationM?.toDouble(), time = it.time.toString()) },
    stretches = stretches().takeIf { it.size > 1 },
)

/**
 * The recording as a GPX 1.1 file — `RecordingActivity`'s Download. GPX rather than the sync
 * payload's JSON because it is what every other mapping tool opens, and HoldMyTrack's own upload
 * accepts it too, so a downloaded track can come straight back in. A `<trkseg>` per stretch, a
 * new one after each pause, which is how GPX marks one.
 */
fun RecordedTrackRecord.toGpx(): String = buildString {
    append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
    append("""<gpx version="1.1" creator="HoldMyTrack" xmlns="http://www.topografix.com/GPX/1/1">""").append('\n')
    append("  <trk>\n")
    if (name.isNotBlank()) append("    <name>").append(xmlEscape(name)).append("</name>\n")
    if (description.isNotBlank()) append("    <desc>").append(xmlEscape(description)).append("</desc>\n")
    append("    <type>").append(xmlEscape(trackType)).append("</type>\n")
    append("    <trkseg>\n")
    for ((i, point) in points.withIndex()) {
        if (i > 0 && point.startsStretch) append("    </trkseg>\n    <trkseg>\n")
        append("""      <trkpt lat="${point.lat}" lon="${point.lon}">""")
        point.elevationM?.let { append("<ele>").append(it).append("</ele>") }
        append("<time>").append(point.time).append("</time></trkpt>\n")
    }
    append("    </trkseg>\n")
    append("  </trk>\n")
    append("</gpx>\n")
}

private fun xmlEscape(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
