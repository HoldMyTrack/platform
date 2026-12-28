package dev.holdmytrack.android.flows

import dev.holdmytrack.android.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.zip.ZipInputStream

/**
 * A fresh account on the dev stack the app was built against (`BuildConfig.API_BASE_URL`). By
 * default it has a Country and the sample tracks under `/static/testing/`: three around Cleveland
 * in October 2026 and three from the sample zip's Italy days in August, so the opening view lists
 * the newest two and Dates can split them by day. [create] can leave out the tracks, or the
 * Country for the first run. The class that creates it deletes it.
 */
class TestAccount private constructor(val email: String, val password: String, private val client: OkHttpClient) {

    /** Every track id the account holds. */
    var ids: List<String> = emptyList()
        private set

    /** The account's track ids by start day (`2026-10-01`, …): one per day, for accounts whose
     *  tracks start on different days. */
    lateinit var idsByDay: Map<String, String>
        private set

    fun createTrip(name: String, trackIds: List<String>) {
        call("POST", "/v2/trips", buildJsonObject {
            put("name", name)
            put("track_ids", buildJsonArray { trackIds.forEach { add(JsonPrimitive(it)) } })
        })
    }

    /** A plan named [name] along straight lines through [points], each lon to lat. */
    fun createPlan(name: String, type: String, points: List<Pair<Double, Double>>) {
        call("POST", "/v2/plans", buildJsonObject {
            put("external_id", "flows-${System.nanoTime()}")
            put("name", name)
            put("track_type", type)
            put("points", buildJsonArray { points.forEach { (lon, lat) -> add(buildJsonObject { put("lat", lat); put("lon", lon) }) } })
            put("legs", buildJsonArray { repeat(points.size - 1) { add(buildJsonObject { put("mode", "freehand") }) } })
        })
    }

    /** The account's plans, each name with its type, newest first. */
    fun plans(): List<Pair<String, String>> = call("GET", "/v2/plans", null)!!.jsonArray.map { it.jsonObject }
        .map { it["name"]!!.jsonPrimitive.content to it["track_type"]!!.jsonPrimitive.content }

    /** The length of the plan named [name]. */
    fun planMeters(name: String): Double = call("GET", "/v2/plans", null)!!.jsonArray.map { it.jsonObject }
        .first { it["name"]!!.jsonPrimitive.content == name }["distance_meters"]!!.jsonPrimitive.double

    /** Where the plan named [name] starts, lon and lat. */
    fun planStart(name: String): List<Double> = call("GET", "/v2/plans", null)!!.jsonArray.map { it.jsonObject }
        .first { it["name"]!!.jsonPrimitive.content == name }["route"]!!.jsonArray[0].jsonArray[0].jsonArray.map { it.jsonPrimitive.double }

    /** How many places the route of the plan named [name] goes through. */
    fun planVertices(name: String): Int = call("GET", "/v2/plans", null)!!.jsonArray.map { it.jsonObject }
        .first { it["name"]!!.jsonPrimitive.content == name }["route"]!!.jsonArray.sumOf { it.jsonArray.size }

    /** Each Trip's track ids, by its name. */
    fun trips(): Map<String, List<String>> =
        call("GET", "/v2/trips", null)!!.jsonObject["trips"]!!.jsonArray.map { it.jsonObject }.associate { trip ->
            trip["name"]!!.jsonPrimitive.content to trip["track_ids"]!!.jsonArray.map { it.jsonPrimitive.content }
        }

    /** The account's private locations, each as the server returns it. */
    fun privateLocations(): List<JsonObject> =
        call("GET", "/v2/private-locations", null)!!.jsonArray.map { it.jsonObject }

    /** One of `/static/testing/`'s samples, as a file holds it. */
    fun sample(name: String): ByteArray = download("/static/testing/$name")

    /** Uploads [bytes] as [name] and waits until it's parsed beside the tracks already there. */
    fun add(name: String, bytes: ByteArray) {
        upload(name, bytes)
        settle(ids.size + 1)
    }

    /** As [add], and waits until it's a notification. A track lands before its job ends, and the
     *  app coming back between the two finds none and doesn't read again for a minute. */
    fun addNotified(name: String, bytes: ByteArray) {
        val before = unread()
        add(name, bytes)
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (unread() <= before) {
            check(System.currentTimeMillis() < deadline) { "$name has no notification" }
            Thread.sleep(500)
        }
    }

    private fun unread(): Int = call("GET", "/v2/notifications", null)!!.jsonObject["unread"]!!.jsonPrimitive.int

    /** As [add], for many files, waiting once for them all. */
    fun addAll(files: List<Pair<String, ByteArray>>) {
        files.forEach { (name, bytes) -> upload(name, bytes) }
        settle(ids.size + files.size)
    }

    /** Uploads a GPX file the server refuses as [name] and waits until its failure is a notification. */
    fun addFailing(name: String) {
        upload(name, REFUSED_GPX, refused = true)
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (call("GET", "/v2/notifications", null)!!.jsonObject["unread_failure"]?.jsonPrimitive?.boolean != true) {
            check(System.currentTimeMillis() < deadline) { "$name never failed" }
            Thread.sleep(500)
        }
    }

    /** Asks for an archive of the account and waits until it's ready, so its notification is. */
    fun requestExport() {
        call("POST", "/v2/account/export", buildJsonObject {})
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (call("GET", "/v2/account/export", null)!!.jsonObject["state"]!!.jsonPrimitive.content != "ready") {
            check(System.currentTimeMillis() < deadline) { "the archive isn't ready" }
            Thread.sleep(500)
        }
    }

    /** A place to capture: its id, a point inside its area, and one north of the area's bounds. */
    data class Place(val id: Long, val inside: Pair<Double, Double>, val outside: Pair<Double, Double>)

    /** The first place of [category] in [box] (west, south, east, north) with an area, null where
     *  the stack has none. Inside is the outer ring's mean where that lies inside the area, else
     *  the first midpoint of two corners that does, so a concave area or a hole can't put it out. */
    fun place(category: String, box: List<Double>): Place? {
        val found = call("GET", "/v2/spots?bbox=${box.joinToString(",")}&categories=$category", null)!!.jsonObject
        val id = found["spots"]?.jsonArray?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.content?.toLong() ?: return null
        val area = call("GET", "/v2/spots/$id", null)!!.jsonObject["area"]?.takeIf { it is JsonObject }?.jsonObject ?: return null
        // A MultiPolygon: its first polygon, an outer ring then any holes, each [lon, lat] points.
        val rings = area["coordinates"]!!.jsonArray[0].jsonArray.map { ring ->
            ring.jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.content.toDouble() } }.let { it.dropLast(1) }
        }
        val outer = rings.firstOrNull()?.takeIf { it.size >= 3 } ?: return null
        fun inside(lon: Double, lat: Double) = inRing(outer, lon, lat) && rings.drop(1).none { inRing(it, lon, lat) }
        val mean = outer.sumOf { it[0] } / outer.size to outer.sumOf { it[1] } / outer.size
        val corners = outer.indices.flatMap { i -> (i + 1 until outer.size).map { j -> (outer[i][0] + outer[j][0]) / 2 to (outer[i][1] + outer[j][1]) / 2 } }
        val (lon, lat) = (listOf(mean) + corners).firstOrNull { (x, y) -> inside(x, y) } ?: return null
        return Place(id, lat to lon, outer.maxOf { it[1] } + PLACE_OUTSIDE_DEG to lon)
    }

    /** Whether [lon], [lat] lies inside [ring], by the crossings of a ray east from it. */
    private fun inRing(ring: List<List<Double>>, lon: Double, lat: Double): Boolean {
        var inside = false
        for (i in ring.indices) {
            val (x1, y1) = ring[i]
            val (x2, y2) = ring[(i + 1) % ring.size]
            if ((y1 > lat) != (y2 > lat) && lon < x1 + (lat - y1) / (y2 - y1) * (x2 - x1)) inside = !inside
        }
        return inside
    }

    /** The places the account has captured. */
    fun captures(): List<Long> =
        call("GET", "/v2/spots/captures", null)!!.jsonObject["captures"]!!.jsonArray.map { it.jsonObject["spot_id"]!!.jsonPrimitive.content.toLong() }

    /** The track's photos' captions, in route order, an empty string for none. */
    fun photoCaptions(trackId: String): List<String> =
        call("GET", "/v2/photos?track=$trackId", null)!!.jsonObject["photos"]!!.jsonArray.map {
            it.jsonObject["caption"]?.takeIf { c -> c is JsonPrimitive }?.jsonPrimitive?.content.orEmpty()
        }

    /** The track's distance as the server last processed it, null while it has none. */
    fun distance(trackId: String): Double? =
        call("GET", "/v2/tracks", null)!!.jsonObject["tracks"]!!.jsonArray.map { it.jsonObject }
            .firstOrNull { it["id"]!!.jsonPrimitive.content == trackId }?.get("distance_meters")?.jsonPrimitive?.content?.toDoubleOrNull()

    /** The route edit saved on [trackId], null while it has none. */
    fun routeEdit(trackId: String): JsonObject? =
        call("GET", "/v2/tracks/$trackId/route-points", null)!!.jsonObject["edit"]?.takeIf { it is JsonObject }?.jsonObject

    /** Whether the account holds [count] tracks, none pending, within [timeoutMs]: asked at least once. */
    fun waitForTracks(count: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val tracks = call("GET", "/v2/tracks", null)!!.jsonObject["tracks"]!!.jsonArray.map { it.jsonObject }
            if (tracks.size == count && tracks.none { it["pending"]!!.jsonPrimitive.boolean }) return true
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(1_000)
        }
    }

    fun delete() {
        runCatching { call("DELETE", "/v2/account", buildJsonObject { put("email", email) }) }
    }

    /** Makes the account on the /signup page's form, the only way to make one (`docs/SPEC.md`
     *  FR-1.1), with the app's origin a form needs. Its 303 sets the session cookie, which the
     *  client's jar keeps for every later call. */
    private fun signUp() {
        val form = FormBody.Builder().add("email", email).add("password", password).build()
        val request = Request.Builder().url("$BASE/signup").header("Origin", BASE).post(form).build()
        client.newBuilder().followRedirects(false).build().newCall(request).execute().use { response ->
            check(response.code == 303) { "POST /signup: ${response.code} ${response.body.string()}" }
        }
    }

    private fun upload(name: String, bytes: ByteArray, refused: Boolean = false) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", name, bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        send(Request.Builder().url("$BASE/v2/tracks/upload").post(body).build(), refused)
    }

    private fun download(path: String): ByteArray =
        client.newCall(Request.Builder().url("$BASE$path").build()).execute().use { response ->
            check(response.isSuccessful) { "GET $path: ${response.code}" }
            response.body.bytes()
        }

    /** Waits until the uploads are parsed: [count] tracks, none pending. */
    private fun settle(count: Int) {
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (true) {
            val tracks = call("GET", "/v2/tracks", null)!!.jsonObject["tracks"]!!.jsonArray.map { it.jsonObject }
            if (tracks.size == count && tracks.none { it["pending"]!!.jsonPrimitive.boolean }) {
                ids = tracks.map { it["id"]!!.jsonPrimitive.content }
                idsByDay = tracks.associate { it["started_at"]!!.jsonPrimitive.content.take(10) to it["id"]!!.jsonPrimitive.content }
                return
            }
            check(System.currentTimeMillis() < deadline) { "uploads not settled: ${tracks.size} of $count" }
            Thread.sleep(500)
        }
    }

    private fun call(method: String, path: String, body: JsonObject?): JsonElement? {
        val request = Request.Builder().url("$BASE$path")
            .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()))
            .build()
        val text = send(request)
        return text.takeIf { it.isNotBlank() }?.let(Json::parseToJsonElement)
    }

    private fun send(request: Request, refused: Boolean = false): String = client.newCall(request).execute().use { response ->
        val text = response.body.string()
        check(if (refused) response.code == 422 else response.isSuccessful) { "${request.method} ${request.url}: ${response.code} $text" }
        text
    }

    /** Its Country, unless [country] is false, and the sample tracks, unless [tracks] is false. */
    private fun fill(tracks: Boolean, country: Boolean) {
        // A fresh account goes to the first-run setup until it has a Country.
        if (country) {
            call("PATCH", "/v2/account/settings", buildJsonObject {
                put("display_name", "")
                put("country", "US")
                put("timezone", "America/New_York")
            })
        }
        if (!tracks) {
            settle(0)
            return
        }
        SAMPLES.forEach { name -> upload(name, download("/static/testing/$name")) }
        ZipInputStream(download("/static/testing/holdmytrack-sample.zip").inputStream()).use { zip ->
            generateSequence { zip.nextEntry }.filter { it.name in FROM_ZIP }.forEach { entry ->
                upload(entry.name, zip.readBytes())
            }
        }
        settle(SAMPLES.size + FROM_ZIP.size)
    }

    companion object {
        private val BASE = BuildConfig.API_BASE_URL
        private const val SETTLE_TIMEOUT_MS = 120_000L
        /** About 120 m of latitude: how far north of a place's area its outside point is. */
        private const val PLACE_OUTSIDE_DEG = 0.0011
        /** Refused as it's uploaded, which is a failure in the notifications all the same: it has no points. */
        private val REFUSED_GPX = "<gpx version=\"1.1\" creator=\"flows\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><trkseg/></trk></gpx>".toByteArray()
        /** The samples under `/static/testing/`, the three around Cleveland. */
        val SAMPLES = listOf("west-side.gpx", "evening-loop.tcx", "mill-creek-falls.fit")
        private val FROM_ZIP = listOf("2026-08-02 Italy.gpx", "2026-08-03 Italy.gpx", "2026-08-04 Italy.gpx")

        /** [tracks] false leaves it with none, [country] false leaves its Country unset for the
         *  first run. */
        fun create(tracks: Boolean = true, country: Boolean = true): TestAccount {
            val cookies = mutableMapOf<String, Cookie>()
            val client = OkHttpClient.Builder()
                .cookieJar(object : CookieJar {
                    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = cookies.forEach { put(it) }
                    private fun put(cookie: Cookie) {
                        cookies[cookie.name] = cookie
                    }
                    override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.values.toList()
                })
                .build()
            val account = TestAccount("flows-${System.currentTimeMillis()}@holdmytrack.local", "flows-test-password", client)
            account.signUp()
            // Signed up: an account a later step fails on is deleted, not left on the stack.
            try {
                account.fill(tracks, country)
            } catch (e: Throwable) {
                account.delete()
                throw e
            }
            return account
        }
    }
}
