package dev.holdmytrack.android.sync

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.ExerciseRoute
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSegment
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import dev.holdmytrack.android.health.ExerciseTypes
import dev.holdmytrack.android.map.Geo
import dev.holdmytrack.android.map.Simplify
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.TrackMetricPoint
import dev.holdmytrack.android.recording.db.RecordedTrackRecord
import dev.holdmytrack.android.recording.db.stretches
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What a [Candidate] is on the phone: a Health Connect session, or a recording of this app's. */
sealed interface CandidateOrigin

/** A Health Connect session with its route, as read. */
class HealthConnectSession(val record: ExerciseSessionRecord, val route: List<ExerciseRoute.Location>) : CandidateOrigin

/** A GPS recording waiting on this phone — its only copy. */
class Recording(val record: RecordedTrackRecord) : CandidateOrigin

/**
 * One thing the Sync tab offers (`docs/SPEC.md` FR-3.4): a track on this phone that isn't in
 * the account yet. [key] is unique across both origins and is what the hidden set stores;
 * [line] is the route simplified for drawing ([Simplify]), as `[lon, lat]` pairs, [metrics] the
 * same vertices with their speed — what its pace bands are drawn from when it's picked
 * ([SyncCandidates.metrics]) — [lineStarts] where each stretch starts in both (ADR-0050), and
 * [bbox] its `[west, south, east, north]`.
 */
data class Candidate(
    val key: String,
    val source: String,
    val externalId: String,
    val startedAt: Instant,
    /** When it ended: what the overlap hint (`docs/SPEC.md` FR-3.5) compares, with [startedAt]. */
    val endedAt: Instant,
    val trackType: String,
    val distanceM: Double,
    /** A recording's name, when it was given one; Health Connect's titles aren't read. */
    val name: String,
    val line: List<DoubleArray>,
    val metrics: List<TrackMetricPoint>,
    val lineStarts: List<Int> = listOf(0),
    val bbox: List<Double>,
    val pointCount: Int,
    val origin: CandidateOrigin?,
) {
    val isRecording: Boolean get() = source == HoldMyTrackApi.SOURCE_RECORDED
}

/** What reading Health Connect found: the sessions with a route, and how many routes it was
 *  refused (`ConsentRequired` — a read away from the foreground, or a permission taken away). */
data class HealthConnectRead(val sessions: List<Candidate>, val refused: Int)

/**
 * The Sync tab's list (`docs/SPEC.md` FR-3.4): Health Connect sessions with a route from the
 * last [WINDOW], minus what the account already has (`POST /v2/sync/known`), plus every recording
 * waiting on the phone, which never ages out — the phone holds its only copy. There is no
 * cursor: each Load works Health Connect's part out afresh from the phone and the server
 * ([WaitingLoader]), so a reinstall or a second phone agrees, and a track deleted on the web
 * is offered again; between loads it's kept as last read ([WaitingStore]).
 */
object SyncCandidates {

    /** How far back Health Connect is listed; older sessions stay in Health Connect. */
    val WINDOW: Duration = Duration.ofDays(90)

    private const val PAGE_SIZE = 100

    /** The server's floor: a route of fewer points is never listed. */
    private const val MIN_POINTS = 2

    fun key(source: String, externalId: String) = "$source:$externalId"

    /**
     * Every session in Health Connect since [now] less [WINDOW] that has a readable route. A
     * session without one — a gym session, a swim — has no place on a map and isn't listed.
     * Without the history permission Health Connect itself cuts the window to 30 days.
     */
    suspend fun readHealthConnect(client: HealthConnectClient, now: Instant = Instant.now()): HealthConnectRead {
        val sessions = mutableListOf<Candidate>()
        var refused = 0
        var pageToken: String? = null
        do {
            val page = client.readRecords(
                ReadRecordsRequest(
                    ExerciseSessionRecord::class,
                    timeRangeFilter = TimeRangeFilter.after(now.minus(WINDOW)),
                    ascendingOrder = false,
                    pageSize = PAGE_SIZE,
                    pageToken = pageToken,
                ),
            )
            for (record in page.records) {
                when (val result = record.exerciseRouteResult) {
                    is ExerciseRouteResult.Data -> {
                        val route = result.exerciseRoute.route
                        if (route.size >= MIN_POINTS) sessions += fromHealthConnect(record, route)
                    }
                    is ExerciseRouteResult.NoData -> Unit
                    else -> refused++
                }
            }
            pageToken = page.pageToken
        } while (pageToken != null)
        return HealthConnectRead(sessions, refused)
    }

    /** What [reread] found: the session's route again, or why not. */
    sealed interface Reread {
        class Found(val origin: HealthConnectSession) : Reread
        /** No longer in Health Connect — deleted there, or by the app that wrote it. */
        data object Gone : Reread
        /** There, but its route isn't to be had right now (`ConsentRequired`, or none). */
        data object Refused : Reread
    }

    /**
     * A kept row's session, read again by its id to send — a row restored from [WaitingStore]
     * holds only what's drawn, and a route is sent as read. Health Connect answers a missing
     * id with an exception rather than null, so any failure to find it is [Reread.Gone].
     */
    suspend fun reread(client: HealthConnectClient, externalId: String): Reread {
        val record = try {
            client.readRecord(ExerciseSessionRecord::class, externalId).record
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Reread.Gone
        }
        val result = record.exerciseRouteResult as? ExerciseRouteResult.Data ?: return Reread.Refused
        val route = result.exerciseRoute.route
        return if (route.size >= MIN_POINTS) Reread.Found(HealthConnectSession(record, route)) else Reread.Refused
    }

    private suspend fun fromHealthConnect(record: ExerciseSessionRecord, route: List<ExerciseRoute.Location>): Candidate =
        withContext(Dispatchers.Default) {
            val lats = DoubleArray(route.size) { route[it].latitude }
            val lons = DoubleArray(route.size) { route[it].longitude }
            val times = LongArray(route.size) { route[it].time.toEpochMilli() }
            val starts = stretches(record, times)
            build(
                source = HoldMyTrackApi.SOURCE_HEALTH_CONNECT,
                externalId = record.metadata.id,
                startedAt = record.startTime,
                endedAt = record.endTime,
                trackType = ExerciseTypes.name(record.exerciseType),
                name = "",
                lats = lats,
                lons = lons,
                times = times,
                starts = starts,
                distanceM = Stretches.lengthM(lats, lons, starts),
                origin = HealthConnectSession(record, route),
            )
        }

    /** Where [record]'s route starts each stretch: after each of its pause segments. */
    fun stretches(record: ExerciseSessionRecord, times: LongArray): List<Int> = Stretches.fromPauses(
        times,
        record.segments.filter { it.segmentType == ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE }
            .map { it.startTime.toEpochMilli() to it.endTime.toEpochMilli() },
    )

    suspend fun fromRecording(record: RecordedTrackRecord): Candidate = withContext(Dispatchers.Default) {
        build(
            source = HoldMyTrackApi.SOURCE_RECORDED,
            externalId = record.id,
            startedAt = Instant.ofEpochMilli(record.startedAtMs),
            endedAt = record.points.lastOrNull()?.time ?: Instant.ofEpochMilli(record.startedAtMs).plusSeconds(record.durationSeconds),
            trackType = record.trackType,
            name = record.name,
            lats = DoubleArray(record.points.size) { record.points[it].lat },
            lons = DoubleArray(record.points.size) { record.points[it].lon },
            times = LongArray(record.points.size) { record.points[it].time.toEpochMilli() },
            starts = record.stretches(),
            distanceM = record.distanceMeters,
            origin = Recording(record),
        )
    }

    /** A candidate from its route, with the line it's drawn as, each stretch starting at
     *  [starts] simplified on its own. */
    fun build(
        source: String,
        externalId: String,
        startedAt: Instant,
        endedAt: Instant,
        trackType: String,
        name: String,
        lats: DoubleArray,
        lons: DoubleArray,
        times: LongArray,
        starts: List<Int> = listOf(0),
        distanceM: Double,
        origin: CandidateOrigin?,
    ): Candidate {
        val runs = Stretches.runs(starts, lats.size)
        val keptRuns = runs.map { run ->
            Simplify.indexes(lats.sliceArray(run), lons.sliceArray(run)).map { it + run.first }.toIntArray()
        }
        val kept = keptRuns.flatMap { it.asList() }.toIntArray()
        val lineStarts = keptRuns.runningFold(0) { at, run -> at + run.size }.dropLast(1).ifEmpty { listOf(0) }
        val line = kept.map { doubleArrayOf(lons[it], lats[it]) }
        val bbox = if (lats.isEmpty()) emptyList() else listOf(lons.min(), lats.min(), lons.max(), lats.max())
        return Candidate(
            key = key(source, externalId),
            source = source,
            externalId = externalId,
            startedAt = startedAt,
            endedAt = endedAt,
            trackType = trackType,
            distanceM = distanceM,
            name = name,
            line = line,
            metrics = keptRuns.flatMap { metrics(lats, lons, times, it) },
            lineStarts = lineStarts,
            bbox = bbox,
            pointCount = lats.size,
            origin = origin,
        )
    }

    /**
     * The [kept] vertices of a route with their speed, by the server's own rule for a synced
     * track's (`GET /v2/tracks/{id}/route-metrics`): the distance from the vertex before over
     * the whole seconds between them ([times] are Unix ms), 0 where no second passed, and the
     * first vertex taking the second's. The phone simplifies more coarsely than the server does
     * ([Simplify] at 15 m, the server about 3 m), so the speeds are a little smoother than the
     * same track's once it's synced; the bands are relative to the track's own range either way.
     */
    fun metrics(lats: DoubleArray, lons: DoubleArray, times: LongArray, kept: IntArray): List<TrackMetricPoint> {
        val n = kept.size
        val speed = DoubleArray(n)
        for (i in 1 until n) {
            val a = kept[i - 1]
            val b = kept[i]
            val dt = (times[b] / 1000 - times[a] / 1000).toDouble()
            if (dt > 0) speed[i] = Geo.haversineM(lats[a], lons[a], lats[b], lons[b]) / dt
        }
        if (n > 1) speed[0] = speed[1]
        return List(n) { TrackMetricPoint(lon = lons[kept[it]], lat = lats[kept[it]], speedMps = speed[it], timeS = times[kept[it]] / 1000) }
    }

    /**
     * What the list shows: Health Connect's [sessions] the account doesn't have ([known] holds
     * their external ids) and every one of the [recordings], newest first — the hidden ones only
     * with [showHidden].
     */
    fun listed(
        sessions: List<Candidate>,
        known: Set<String>,
        recordings: List<Candidate>,
        hidden: Set<String>,
        showHidden: Boolean,
    ): List<Candidate> =
        (sessions.filter { it.externalId !in known } + recordings)
            .filter { showHidden || it.key !in hidden }
            .sortedByDescending { it.startedAt }
}
