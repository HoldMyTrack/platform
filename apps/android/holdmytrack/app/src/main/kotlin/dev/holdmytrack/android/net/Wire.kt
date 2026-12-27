package dev.holdmytrack.android.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// The API's request and response bodies as they travel, one class each, named after the JSON
// they read or write — the server's snake_case through @SerialName. HoldMyTrackApi maps each
// response to the app's own class. Every class here is checked against the API contract,
// services/server/api (WireContractTest): a field the server renames, drops or starts sending as
// null fails that test rather than a decode on someone's phone. Hand-written rather than generated
// as the web's types are: openapi-generator invented names for every unnamed response object, typed
// the server's doubles and Unix milliseconds as BigDecimal and Int, and left the errors empty.
//
// A response class lists only the fields the app reads. Rules the test holds them to:
// - A field with no default and not nullable must be one the contract requires and never null.
// - A field the contract makes nullable, or doesn't require, is nullable or has a default.
// - Its JSON type is the contract's: a String a string, Int and Long an integer, Double a number.

/** Decodes responses and encodes requests. Unknown keys are skipped, so a field the server adds
 *  breaks no version of the app; a null is left out of a request rather than sent. */
internal val apiJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

// Errors (docs/SPEC.md §1.4)

@Serializable
internal data class ErrorJson(val error: String? = null, val message: String = "")

// Accounts and sessions

@Serializable
internal data class AccountJson(
    val email: String,
    val isDemo: Boolean,
    @SerialName("email_verified") val emailVerified: Boolean,
    @SerialName("display_name") val displayName: String,
    val country: String,
    val timezone: String,
    val locale: String,
    @SerialName("avatar_url") val avatarUrl: String,
    /** "imperial" or "metric", decided by the server from [country] (ADR-0048). */
    @SerialName("unit_system") val unitSystem: String = "metric",
)

/** The token half of a session response; the account half is [AccountJson], read from the same
 *  body. */
@Serializable
internal data class SessionTokenJson(@SerialName("session_token") val sessionToken: String)

@Serializable
internal data class MessageJson(val message: String)

@Serializable
internal data class ProvidersJson(
    val google: Boolean,
    val facebook: Boolean,
    @SerialName("google_client_id") val googleClientId: String = "",
)

@Serializable
internal data class SettingsOptionJson(val value: String, val label: String)

@Serializable
internal data class TimezoneGroupJson(val region: String, val label: String, val options: List<SettingsOptionJson>)

@Serializable
internal data class SettingsOptionsJson(
    val countries: List<SettingsOptionJson>,
    val timezones: List<TimezoneGroupJson>,
    val languages: List<SettingsOptionJson>,
)

@Serializable
internal data class ExportPartJson(val n: Int, val size: Long, val name: String, val url: String)

@Serializable
internal data class ExportLinkJson(val url: String)

@Serializable
internal data class ExportStatusJson(
    val state: String,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("total_size") val totalSize: Long = 0,
    val parts: List<ExportPartJson> = emptyList(),
)

@Serializable
internal data class CredentialsJson(val email: String, val password: String)

@Serializable
internal data class GoogleTokenJson(@SerialName("id_token") val idToken: String, val tz: String)

@Serializable
internal data class GoogleNonceJson(val nonce: String)

@Serializable
internal data class HandoffJson(val code: String, val verifier: String)

@Serializable
internal data class SettingsJson(
    @SerialName("display_name") val displayName: String,
    val country: String,
    val timezone: String,
    val locale: String,
)

@Serializable
internal data class EmailJson(val email: String)

@Serializable
internal data class CodeJson(val code: String)

// Tracks

@Serializable
internal data class TripRefJson(val id: String, val name: String)

@Serializable
internal data class TrackRowJson(
    val id: String,
    @SerialName("started_at") val startedAt: String,
    @SerialName("date_only") val dateOnly: Boolean = false,
    val timezone: String,
    @SerialName("track_type") val trackType: String,
    val name: String?,
    @SerialName("distance_meters") val distanceMeters: Double?,
    @SerialName("moving_seconds") val movingSeconds: Long?,
    val description: String?,
    val bbox: List<Double>?,
    val pending: Boolean,
    val edited: Boolean,
    val private: Boolean,
    @SerialName("route_edit") val routeEdit: String? = null,
    val photos: String? = null,
    val trips: List<TripRefJson>,
)

/** `GET /v2/tracks` with `page`: one page of Library (root `docs/SPEC.md` FR-17.1). */
@Serializable
internal data class TrackPageJson(
    val tracks: List<TrackRowJson>,
    val types: Map<String, TrackTypeJson> = emptyMap(),
    @SerialName("page_size") val pageSize: Int? = null,
    val total: Int? = null,
    val bounds: TrackPageBoundsJson? = null,
)

/** The filters' bounds over every track of the account; null where no track sets one. */
@Serializable
internal data class TrackPageBoundsJson(
    @SerialName("min_distance_meters") val minDistanceMeters: Double?,
    @SerialName("max_distance_meters") val maxDistanceMeters: Double?,
    @SerialName("first_date") val firstDate: String?,
    @SerialName("last_date") val lastDate: String?,
    val types: List<TypeCountJson>,
)

@Serializable
internal data class TypeCountJson(val type: String, val count: Int)

@Serializable
internal data class TracksJson(
    val tracks: List<TrackRowJson>,
    val types: Map<String, TrackTypeJson> = emptyMap(),
)

/** A track as the area list's row shows it; `GET /v2/tracks/{id}` has the rest. */
@Serializable
internal data class AreaTrackRowJson(
    val id: String,
    @SerialName("started_at") val startedAt: String,
    @SerialName("date_only") val dateOnly: Boolean = false,
    val timezone: String,
    @SerialName("track_type") val trackType: String,
    val name: String?,
    @SerialName("distance_meters") val distanceMeters: Double?,
    @SerialName("moving_seconds") val movingSeconds: Long?,
    val bbox: List<Double>?,
    val pending: Boolean,
    val private: Boolean,
    val trips: List<TripRefJson>,
)

/** `GET /v2/tracks/area`. */
@Serializable
internal data class AreaTracksJson(
    val tracks: List<AreaTrackRowJson>,
    val types: Map<String, TrackTypeJson>,
    val total: Int? = null,
)

/** `GET /v2/tracks/pending`. */
@Serializable
internal data class PendingJson(val pending: List<String>)

/** What a client shows for one track type ([TrackTypeInfo]). */
@Serializable
internal data class TrackTypeJson(val kind: String, val label: String)

@Serializable
internal data class TrackTypesJson(val used: List<TypeCountJson>, val types: Map<String, TrackTypeJson>)

@Serializable
internal data class TrackPatchJson(
    @SerialName("track_type") val trackType: String,
    val name: String,
    val description: String,
)

@Serializable
internal data class HistogramBucketJson(
    val date: String,
    val count: Int,
    @SerialName("distance_meters") val distanceMeters: Double,
)

@Serializable
internal data class HistogramJson(val buckets: List<HistogramBucketJson>, val earliest: String? = null)

@Serializable
internal data class CoverageStatusJson(
    val rendering: Boolean,
    val version: Long,
    @SerialName("tile_version") val tileVersion: String,
    /** Null from a server before the counts, which the level menu then leaves out. */
    val explored: ExploredJson? = null,
)

@Serializable
internal data class ExploredJson(val countries: Int, val regions: Int, val counties: Int, val cities: Int)

@Serializable
internal data class RouteMetricPointJson(
    val lon: Double,
    val lat: Double,
    @SerialName("speed_mps") val speedMps: Double,
    @SerialName("time_s") val timeS: Long,
)

@Serializable
internal data class PaceBandJson(val band: Int, val start: Int, val end: Int)

@Serializable
internal data class RouteMetricsJson(
    @SerialName("track_id") val trackId: String,
    val points: List<RouteMetricPointJson>,
    val bands: List<PaceBandJson>,
    val stretches: List<Int>,
)

/** A route edit both ways: what the editor opens with and what Apply sends. Times are Unix ms; a
 *  pair is a two-element array, and [move] is keyed by a time, which JSON carries as a string. */
@Serializable
internal data class RouteEditJson(
    val keep: List<Long>? = null,
    val remove: List<List<Long>>? = null,
    @SerialName("break") val breaks: List<List<Long>>? = null,
    val drop: List<Long>? = null,
    val move: Map<String, List<Double>>? = null,
    val add: Map<String, List<Double>>? = null,
)

/** [points] are `[lon, lat, t]`, t in Unix ms. */
@Serializable
internal data class RoutePointsJson(val points: List<List<Double>>, val stretches: List<Int>, val edit: RouteEditJson?)

@Serializable
internal data class RouteEditRequestJson(
    val edit: RouteEditJson?,
    @SerialName("split_at") val splitAt: Long? = null,
    @SerialName("allow_hidden") val allowHidden: Boolean = false,
)

@Serializable
internal data class OverlapSpanJson(val key: String, val start: String, val end: String)

@Serializable
internal data class OverlapsRequestJson(val spans: List<OverlapSpanJson>)

/** `POST /v2/tracks/info`'s body. */
@Serializable
internal data class TrackInfoRequestJson(@SerialName("track_ids") val trackIds: List<String>)

/** `POST /v2/tracks/info`'s answer. */
@Serializable
internal data class TrackInfoJson(val lines: List<TrackInfoLineJson>, val note: String)

@Serializable
internal data class TrackInfoLineJson(val label: String, val value: String)

/** `POST /v2/tracks/stats-card`'s body: [theme] is `light` or `dark`. */
@Serializable
internal data class StatsCardRequestJson(
    @SerialName("track_ids") val trackIds: List<String>,
    val width: Int,
    val height: Int,
    val theme: String,
)

@Serializable
internal data class OverlapJson(
    val key: String,
    @SerialName("track_id") val trackId: String,
    val name: String,
    @SerialName("track_type") val trackType: String,
    @SerialName("started_at") val startedAt: String,
    val timezone: String?,
)

@Serializable
internal data class OverlapsJson(val overlaps: List<OverlapJson>)

@Serializable
internal data class UploadResultJson(val status: String, @SerialName("external_id") val externalId: String = "")

// Sync

/** One point of a synced track. [elevationM] is left out when unknown: no altitude is not
 *  sea level. */
@Serializable
internal data class SyncPointJson(
    val lat: Double,
    val lon: Double,
    @SerialName("elevation_m") val elevationM: Double? = null,
    val time: String,
)

@Serializable
internal data class SyncTrackJson(
    @SerialName("external_id") val externalId: String,
    @SerialName("track_type") val trackType: String,
    val name: String? = null,
    val description: String? = null,
    val points: List<SyncPointJson>,
    /** Where each stretch starts in [points] (ADR-0050); null for one stretch. */
    val stretches: List<Int>? = null,
)

@Serializable
internal data class SyncTracksRequestJson(val source: String, val tracks: List<SyncTrackJson>, val batch: String, val remaining: Int)

@Serializable
internal data class SyncResultJson(
    @SerialName("external_id") val externalId: String,
    val status: String,
    val error: String = "",
)

@Serializable
internal data class SyncResultsJson(val results: List<SyncResultJson>)

@Serializable
internal data class SyncKnownRequestJson(val source: String, @SerialName("external_ids") val externalIds: List<String>)

@Serializable
internal data class SyncKnownJson(val known: List<String>, val processing: List<String>)

// Private locations

@Serializable
internal data class PrivateLocationJson(
    val id: String,
    val name: String,
    val lon: Double,
    val lat: Double,
    @SerialName("radius_m") val radiusM: Int,
)

@Serializable
internal data class HiddenTracksJson(val count: Int)

@Serializable
internal data class PrivateLocationInputJson(
    val name: String,
    val lon: Double,
    val lat: Double,
    @SerialName("radius_m") val radiusM: Int,
)

// Trips

@Serializable
internal data class TripTypeStatsJson(
    @SerialName("track_type") val trackType: String,
    val label: String = "",
    val count: Int,
    @SerialName("distance_meters") val distanceMeters: Double,
    @SerialName("moving_seconds") val movingSeconds: Long,
)

@Serializable
internal data class TripStatsJson(
    val count: Int,
    @SerialName("distance_meters") val distanceMeters: Double,
    @SerialName("moving_seconds") val movingSeconds: Long,
    @SerialName("by_type") val byType: List<TripTypeStatsJson>,
)

@Serializable
internal data class TripJson(
    val id: String,
    val name: String,
    val description: String?,
    val from: String?,
    @SerialName("track_ids") val trackIds: List<String>,
    val stats: TripStatsJson,
)

@Serializable
internal data class TripsJson(val trips: List<TripJson>)

/** A plan (`docs/SPEC.md` FR-18.1) without its drawing: [route] is a line of `[lon, lat]` points
 *  per stretch. */
@Serializable
internal data class PlanJson(
    val id: String,
    val name: String,
    @SerialName("track_type") val trackType: String,
    @SerialName("distance_meters") val distanceMeters: Double,
    val route: List<List<List<Double>>>,
)

/** A point placed in a drawing. */
@Serializable
internal data class DrawnPointJson(val lat: Double, val lon: Double)

/** What joins two drawn points: `paths` with its [path] as `[lon, lat]`, `freehand` or `gap`. */
@Serializable
internal data class DrawnLegJson(val mode: String, val path: List<List<Double>>? = null)

/** A plan with the drawing it was saved as. */
@Serializable
internal data class PlanWithDrawingJson(
    val id: String,
    val name: String,
    @SerialName("track_type") val trackType: String,
    @SerialName("distance_meters") val distanceMeters: Double,
    val route: List<List<List<Double>>>,
    @SerialName("updated_at") val updatedAt: String,
    val points: List<DrawnPointJson>,
    val legs: List<DrawnLegJson>,
)

/** A new plan. */
@Serializable
internal data class PlanCreateJson(
    @SerialName("external_id") val externalId: String,
    val name: String,
    @SerialName("track_type") val trackType: String,
    val points: List<DrawnPointJson>,
    val legs: List<DrawnLegJson>,
)

/** A plan's Edit: what is null stays as it is. */
@Serializable
internal data class PlanPatchJson(
    val name: String? = null,
    @SerialName("track_type") val trackType: String? = null,
    val points: List<DrawnPointJson>? = null,
    val legs: List<DrawnLegJson>? = null,
    @SerialName("base_updated_at") val baseUpdatedAt: String? = null,
)

/** A track drawn on the map. */
@Serializable
internal data class DrawnTrackJson(
    @SerialName("external_id") val externalId: String,
    val date: String,
    @SerialName("track_type") val trackType: String,
    val name: String? = null,
    val points: List<DrawnPointJson>,
    val legs: List<DrawnLegJson>,
)

/** One leg's way along paths, asked for. */
@Serializable
internal data class PathLegRequestJson(
    val from: DrawnPointJson,
    val to: DrawnPointJson,
    val kind: String,
    @SerialName("snap_m") val snapM: Double,
)

/** [path] is `[lon, lat]` pairs, empty unless [result] is `found`. */
@Serializable
internal data class PathLegJson(val result: String, val path: List<List<Double>>)

/** A new Trip, with its first [trackIds]. */
@Serializable
internal data class TripCreateJson(
    val name: String,
    val description: String,
    @SerialName("track_ids") val trackIds: List<String>,
)

/** A rename: both fields every time, an empty description clearing it. */
@Serializable
internal data class TripInputJson(val name: String, val description: String)

@Serializable
internal data class TripTracksJson(@SerialName("track_ids") val trackIds: List<String>)

@Serializable
internal data class TripSendJson(
    val id: String,
    @SerialName("trip_name") val tripName: String,
    val from: String,
    @SerialName("track_count") val trackCount: Int,
)

@Serializable
internal data class TripCopyingJson(@SerialName("trip_name") val tripName: String, val from: String)

@Serializable
internal data class TripInboxJson(val sends: List<TripSendJson>, val copying: List<TripCopyingJson>)

// Photos

@Serializable
internal data class PhotoJson(
    val id: String,
    @SerialName("track_id") val trackId: String,
    @SerialName("taken_at") val takenAt: String?,
    @SerialName("route_at") val routeAt: String,
    val timezone: String,
    val lon: Double?,
    val lat: Double?,
    val caption: String?,
    val width: Int,
    val height: Int,
    val url: String,
    @SerialName("thumb_url") val thumbUrl: String,
)

@Serializable
internal data class PhotosJson(val photos: List<PhotoJson>)

@Serializable
internal data class PhotoPlaceRequestJson(
    @SerialName("track_id") val trackId: String,
    @SerialName("taken_at") val takenAt: String? = null,
    @SerialName("taken_local") val takenLocal: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
)

@Serializable
internal data class PhotoPlaceJson(@SerialName("route_at") val routeAt: String)

/** A field left null is left out, and so isn't changed. */
@Serializable
internal data class PhotoPatchJson(val caption: String? = null, @SerialName("route_at") val routeAt: String? = null)

// Spots

@Serializable
internal data class SpotJson(
    val id: Long,
    val category: String,
    val name: String? = null,
    val address: String? = null,
    val description: String? = null,
    val inscription: String? = null,
    val memorial: String? = null,
    @SerialName("start_date") val startDate: String? = null,
    val wikipedia: String? = null,
    val lon: Double,
    val lat: Double,
)

@Serializable
internal data class SpotsInAreaJson(val spots: List<SpotJson>, val total: Int)

/** A GeoJSON MultiPolygon: polygons, each rings, each `[lon, lat]` points. */
@Serializable
internal data class MultiPolygonJson(val coordinates: List<List<List<List<Double>>>>)

/** `GET /v2/spots/{id}`: the place's own fields beside its area, in one object. */
@Serializable
internal data class SpotDetailJson(
    val id: Long,
    val category: String,
    val name: String? = null,
    val address: String? = null,
    val description: String? = null,
    val inscription: String? = null,
    val memorial: String? = null,
    @SerialName("start_date") val startDate: String? = null,
    val wikipedia: String? = null,
    val lon: Double,
    val lat: Double,
    val area: MultiPolygonJson,
    @SerialName("captured_at") val capturedAt: String? = null,
)

@Serializable
internal data class SpotCaptureJson(@SerialName("spot_id") val spotId: Long, @SerialName("captured_at") val capturedAt: String)

@Serializable
internal data class SpotCapturesJson(val captures: List<SpotCaptureJson>)

@Serializable
internal data class SpotCaptureRequestJson(val lat: Double, val lon: Double)

@Serializable
internal data class PlaceJson(val name: String, val detail: String, val lat: Double, val lon: Double, val bbox: List<Double>)

@Serializable
internal data class PlaceSearchJson(val places: List<PlaceJson>, val source: String)

@Serializable
internal data class NotificationTargetJson(val kind: String, val id: String? = null, val day: String? = null)

@Serializable
internal data class NotificationItemJson(val title: String, val text: String, val target: NotificationTargetJson? = null)

@Serializable
internal data class NotificationJson(
    val id: Long,
    val at: String,
    @SerialName("announced_at") val announcedAt: String,
    val text: String,
    val failed: Boolean,
    val read: Boolean,
    val new: Boolean,
    val quiet: Boolean,
    val target: NotificationTargetJson? = null,
    val items: List<NotificationItemJson>,
)

/** `GET /v2/notifications`. */
@Serializable
internal data class NotificationsJson(
    val unseen: Int,
    val unread: Int,
    val latest: String? = null,
    @SerialName("unread_failure") val unreadFailure: Boolean,
    val notifications: List<NotificationJson>,
    val next: String? = null,
    val passing: List<NotificationJson>,
)

/** `POST /v2/notifications/read`: one, or all with no [id]. */
@Serializable
internal data class NotificationsReadJson(val id: Long? = null, val through: String? = null)

/** `POST /v2/uploads/batch`. */
@Serializable
internal data class UploadsBatchJson(val batch: String, val done: Boolean)

/** `GET /v2/uploads/{external_id}`: an uploaded file's state. */
@Serializable
internal data class UploadStatusJson(val status: String, val error: String? = null)
