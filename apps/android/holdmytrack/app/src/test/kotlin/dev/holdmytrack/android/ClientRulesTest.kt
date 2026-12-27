package dev.holdmytrack.android

import dev.holdmytrack.android.ui.LargeText
import dev.holdmytrack.android.ui.RowShares
import dev.holdmytrack.android.ui.RowStacks
import dev.holdmytrack.android.map.PlaceSearch
import dev.holdmytrack.android.map.MapChromeRules
import dev.holdmytrack.android.export.ExportStatsRules
import dev.holdmytrack.android.imports.ImportWatch
import dev.holdmytrack.android.imports.UploadPlan
import dev.holdmytrack.android.map.BasemapStatus
import dev.holdmytrack.android.map.FitBoxes
import dev.holdmytrack.android.map.FogLevels
import dev.holdmytrack.android.map.FrameRules
import dev.holdmytrack.android.map.FogPlaceLabel
import dev.holdmytrack.android.map.MapLayersDoc
import dev.holdmytrack.android.map.MapMode
import dev.holdmytrack.android.map.AreaLoad
import dev.holdmytrack.android.map.DateFilter
import dev.holdmytrack.android.map.MapSession
import dev.holdmytrack.android.map.OpeningView
import dev.holdmytrack.android.map.PendingDiff
import dev.holdmytrack.android.map.SatelliteStatus
import dev.holdmytrack.android.net.AttachmentName
import dev.holdmytrack.android.net.ApiException
import dev.holdmytrack.android.net.deleteDone
import dev.holdmytrack.android.net.Track
import dev.holdmytrack.android.net.RouteEdit
import dev.holdmytrack.android.net.SendBatch
import dev.holdmytrack.android.notifications.NotificationRules
import dev.holdmytrack.android.net.RoutePoint
import dev.holdmytrack.android.panel.DownloadRules
import dev.holdmytrack.android.panel.LibraryRules
import dev.holdmytrack.android.panel.TripFold
import dev.holdmytrack.android.panel.TripsList
import dev.holdmytrack.android.recording.FollowRules
import dev.holdmytrack.android.panel.TripForms
import dev.holdmytrack.android.panel.TrackFacets
import dev.holdmytrack.android.recording.RecordingTypes
import dev.holdmytrack.android.sync.Candidate
import dev.holdmytrack.android.sync.RecordingSendRules
import dev.holdmytrack.android.sync.SyncBatcher
import dev.holdmytrack.android.sync.SyncList
import dev.holdmytrack.android.sync.SyncVerdicts
import dev.holdmytrack.android.net.SyncResult
import dev.holdmytrack.android.sync.Similar
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import dev.holdmytrack.android.profile.AccountCard
import dev.holdmytrack.android.profile.YouRefresh
import dev.holdmytrack.android.profile.ProfileStats
import dev.holdmytrack.android.net.TrackDay
import dev.holdmytrack.android.recording.TypeCount
import dev.holdmytrack.android.recording.TypeSearch
import dev.holdmytrack.android.panel.TrackZone
import dev.holdmytrack.android.panel.DistanceKnob
import dev.holdmytrack.android.panel.DistanceRange
import dev.holdmytrack.android.panel.DistanceParts
import dev.holdmytrack.android.panel.DurationParts
import dev.holdmytrack.android.panel.EditOp
import dev.holdmytrack.android.panel.EditPlan
import dev.holdmytrack.android.map.Circle
import dev.holdmytrack.android.map.PrivateLocationsOverlay
import dev.holdmytrack.android.panel.EditRouteOps
import dev.holdmytrack.android.panel.RouteTool
import dev.holdmytrack.android.panel.RouteTools
import dev.holdmytrack.android.panel.ToolOutcome
import dev.holdmytrack.android.panel.ToolState
import dev.holdmytrack.android.panel.FormatParts
import dev.holdmytrack.android.panel.PanelRules
import dev.holdmytrack.android.panel.PanelState
import dev.holdmytrack.android.panel.PanelTab
import dev.holdmytrack.android.panel.ToolbarRules
import dev.holdmytrack.android.panel.TrackKind
import dev.holdmytrack.android.panel.TripPicker
import dev.holdmytrack.android.plans.PlanRules
import dev.holdmytrack.android.photos.PhotoClusters
import dev.holdmytrack.android.photos.PhotoMarkerScope
import dev.holdmytrack.android.photos.PhotoRoute
import dev.holdmytrack.android.photos.PhotoZoom
import dev.holdmytrack.android.photos.PlaceAnchor
import dev.holdmytrack.android.photos.ScreenPoint
import dev.holdmytrack.android.photos.TimedPoint
import dev.holdmytrack.android.web.WebRoute
import dev.holdmytrack.android.tour.TourCamera
import dev.holdmytrack.android.tour.TourCard
import dev.holdmytrack.android.tour.TourEvent
import dev.holdmytrack.android.tour.TourRules
import dev.holdmytrack.android.tour.TourSeen
import dev.holdmytrack.android.tour.TourStep
import dev.holdmytrack.android.tour.TourView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * The rules every client implements alike, run against the shared cases in
 * `testdata/client-rules` (its README has the format), so a rule can't change here without the
 * web's failing too.
 */
class ClientRulesTest {

    private val dir: File = run {
        var at: File? = File(System.getProperty("user.dir")).absoluteFile
        while (at != null && !File(at, "testdata/client-rules").isDirectory) at = at.parentFile
        File(at ?: error("testdata/client-rules not found above ${System.getProperty("user.dir")}"), "testdata/client-rules")
    }

    /** Every file whose `clients`, when it names any, include Android. */
    private val files: List<File> by lazy {
        dir.listFiles { file -> file.extension == "json" }.orEmpty().sortedBy { it.name }.filter { file ->
            val clients = Json.parseToJsonElement(file.readText()).jsonObject["clients"]?.jsonArray
            clients == null || clients.any { it.jsonPrimitive.content == "android" }
        }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun typeCountList(json: JsonElement?): List<TypeCount> =
        (json as? JsonArray).orEmpty().map { it.jsonObject.let { o -> TypeCount(o.string("type")!!, o["count"]!!.jsonPrimitive.int) } }

    private fun typeCounts(list: List<TypeCount>): JsonArray =
        buildJsonArray { list.forEach { add(buildJsonObject { put("type", it.type); put("count", it.count) }) } }

    private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

    /** A case's Fog levels, each a band without layers. */
    private fun fogLevels(input: JsonObject): List<FogLevels.Level> = input["levels"]!!.jsonArray.map {
        val l = it.jsonObject
        FogLevels.Level(l.string("level")!!, (l["from"] as? JsonPrimitive)?.doubleOrNull, (l["below"] as? JsonPrimitive)?.doubleOrNull)
    }

    /** A case's Library state; a field it leaves out is at its default. */
    private fun libraryState(json: JsonObject) = LibraryRules.State(
        sort = json.string("sort")?.let { LibraryRules.Sort.valueOf(enumName(it)) } ?: LibraryRules.Sort.STARTED,
        desc = (json["desc"] as? JsonPrimitive)?.booleanOrNull ?: true,
        page = (json["page"] as? JsonPrimitive)?.intOrNull ?: 1,
        q = json.string("q").orEmpty(),
        exclude = json.strings("exclude").toSet(),
        distance = (json["distance"] as? JsonObject)?.let { LibraryRules.Distance(it.number("min"), (it["max"] as? JsonPrimitive)?.doubleOrNull) },
        after = json.string("after"),
        before = json.string("before"),
        trip = json.string("trip"),
    )

    private fun enumName(name: String) = name.uppercase()
    private fun caseName(enumName: String) = enumName.lowercase()

    /** A case's tab: the web's panel tabs, which Android's bottom bar names alike. */
    private fun tourTab(name: String) = MainActivity.Tab.valueOf(enumName(name))

    private fun tourSeen(seen: JsonObject) = TourSeen(seen.bool("tour"), seen.strings("cards").map { TourCard.valueOf(enumName(it)) }.toSet())

    /** A Health Connect session with only an id: what syncVerdicts reads of one. */
    private fun ruleCandidate(id: String) = Candidate(
        key = id, source = "healthconnect", externalId = id, startedAt = Instant.EPOCH, endedAt = Instant.EPOCH, trackType = "",
        distanceM = 0.0, name = "", line = emptyList(), metrics = emptyList(), bbox = emptyList(), pointCount = 0, origin = null,
    )

    private fun ids(values: Collection<String>, sort: Boolean = true): JsonArray =
        buildJsonArray { (if (sort) values.sorted() else values).forEach { add(JsonPrimitive(it)) } }

    /** A case's plan route: each stretch's `[lon, lat]` points. */
    private fun planRoute(json: JsonElement): List<List<DoubleArray>> = json.jsonArray.map { planPoints(it) }

    private fun planPoints(json: JsonElement): List<DoubleArray> =
        json.jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double }.toDoubleArray() }

    private fun numbers(values: DoubleArray): JsonArray = JsonArray(values.map(::JsonPrimitive))

    private fun panelTab(input: JsonObject) = PanelTab.valueOf(input.string("tab")!!.uppercase())

    /** Each rule, from a case's input to the JSON its expected value is written in. */
    private val rules: Map<String, (JsonObject) -> JsonElement> = mapOf(
        "tourStart" to { input ->
            val hasTracks = (input["hasTracks"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.boolean
            JsonPrimitive(TourRules.start(input.bool("requested"), input.bool("isDemo"), hasTracks, tourSeen(input["seen"]!!.jsonObject)).name.lowercase())
        },
        "tourCard" to { input ->
            val event = input["event"]!!.jsonObject
            val tourEvent = when (event.string("kind")) {
                "mode" -> TourEvent.Mode(MapMode.valueOf(event.string("mode")!!.uppercase()))
                else -> TourEvent.Tab(PanelTab.valueOf(enumName(event.string("tab")!!)))
            }
            JsonPrimitive(TourRules.card(tourEvent, tourSeen(input["seen"]!!.jsonObject), input.bool("touring"))?.name?.let(::caseName))
        },
        "tourCamera" to { input ->
            fun view(element: JsonElement?): TourView? = (element as? JsonObject)?.let { TourView(it.number("lon"), it.number("lat"), it.number("zoom")) }
            fun json(v: TourView?): JsonElement = v?.let { buildJsonObject { put("lon", it.lon); put("lat", it.lat); put("zoom", it.zoom) } } ?: JsonNull
            val camera = TourCamera(view(input["start"]), view(input["shown"]))
            val step = input["step"] as? JsonObject
            if (step == null) {
                buildJsonObject { put("start", JsonNull); put("shown", JsonNull); put("move", json(TourRules.cameraEnd(camera))) }
            } else {
                val (next, move) = TourRules.camera(camera, view(step["view"]), tourTab(step.string("tab")!!), view(input["current"])!!)
                buildJsonObject { put("start", json(next.start)); put("shown", json(next.shown)); put("move", json(move)) }
            }
        },
        "tourStep" to { input ->
            val now = input["now"]!!.jsonObject
            val restore = input["restore"]!!.jsonObject
            val step = (input["step"] as? JsonObject)?.let {
                TourStep("case", null, tab = tourTab(it.string("tab")!!), mode = MapMode.valueOf(it.string("mode")!!.uppercase()), card = it.string("card")?.let { c -> TourCard.valueOf(enumName(c)) })
            }
            val changes = TourRules.changes(
                MapMode.valueOf(now.string("mode")!!.uppercase()), tourTab(now.string("tab")!!), step,
                MapMode.valueOf(restore.string("mode")!!.uppercase()), tourTab(restore.string("tab")!!),
            )
            buildJsonObject {
                put("mode", changes.mode?.name?.lowercase())
                put("tab", changes.tab?.name?.let(::caseName))
                put("card", changes.card?.name?.let(::caseName))
            }
        },
        "tourNextStep" to { input ->
            JsonPrimitive(TourRules.nextStep(input["shown"]!!.jsonArray.map { it.jsonPrimitive.boolean }, input.number("from").toInt(), input.number("dir").toInt()))
        },
        "placeSearchText" to { input -> JsonPrimitive(PlaceSearch.searchText(input.string("text")!!)) },
        "placeSearchReuse" to { input -> JsonPrimitive(PlaceSearch.reuses(PlaceSearch.Outcome.valueOf(input.string("outcome")!!.uppercase()))) },
        "placeSearchCredit" to { input ->
            val line = PlaceSearch.credit(outlines = input.string("source") == "outlines", demo = input["demo"]!!.jsonPrimitive.boolean)
            JsonPrimitive(if (line == PlaceSearch.Credit.OUTLINES_DEMO) "outlinesDemo" else caseName(line.name))
        },
        "placeSearchPin" to { input -> JsonPrimitive(PlaceSearch.keepsPin(input.string("pickedFor"), input.string("text")!!)) },
        "placeBox" to { input -> buildJsonArray { PlaceSearch.placeBox(input["bbox"]!!.jsonArray.map { it.jsonPrimitive.double }).forEach { add(JsonPrimitive(it)) } } },
        "pendingChange" to { input ->
            val change = PendingDiff.of(input.strings("previous").toSet(), input.strings("now").toSet(), input.strings("awaiting").toSet(), input.strings("listed").toSet())
            buildJsonObject {
                put("started", change.started)
                put("finished", change.finished)
                put("left", ids(change.left))
                put("landed", ids(change.landed))
                put("awaiting", ids(change.awaiting))
                put("pending", ids(change.pending))
            }
        },
        "boldTracks" to { input -> ids(PanelRules.boldIds(input.strings("checked").toSet(), input.string("focused"))) },
        "masterCheckboxTap" to { input -> JsonPrimitive(if (ToolbarRules.masterTap(input.int("listed"), input.int("checked")) == ToolbarRules.MasterTap.UNCHECK_ALL) "uncheckAll" else "checkAll") },
        "targetSummaryKind" to { input -> JsonPrimitive(PanelRules.targetSummaryKind(input.int("checked"), input.int("targets")).name.lowercase()) },
        "tripPicker" to { input ->
            val trips = input["trips"]!!.jsonArray.map { it.jsonObject }.map { TripPicker.Entry(it.string("id")!!, it.string("name")!!, it.strings("trackIds")) }
            val shown = TripPicker.shown(trips, input.strings("target"), input.string("query").orEmpty())
            JsonObject(mapOf(
                "search" to JsonPrimitive(shown.search),
                "rows" to JsonArray(shown.rows.map { JsonObject(mapOf("id" to JsonPrimitive(it.id), "holdsAll" to JsonPrimitive(it.holdsAll))) }),
            ))
        },
        "infoShowsBands" to { input -> JsonPrimitive(PanelRules.infoShowsBands(input.strings("checked").toSet(), input.string("focused"), input.int("bands"))) },
        "attachmentName" to { input -> JsonPrimitive(AttachmentName.of(input.string("header"))) },
        "libraryPageQuery" to { input ->
            LibraryRules.pageQuery(libraryState(input["state"]!!.jsonObject), input.strings("allTypes"))?.let { q ->
                buildJsonObject {
                    put("page", q.page)
                    put("sort", q.sort)
                    q.q?.let { put("q", it) }
                    q.types?.let { put("types", buildJsonArray { it.forEach { t -> add(JsonPrimitive(t)) } }) }
                    q.minDistance?.let { put("minDistance", it) }
                    q.maxDistance?.let { put("maxDistance", it) }
                    q.from?.let { put("from", it) }
                    q.to?.let { put("to", it) }
                    q.trip?.let { put("trip", it) }
                }
            } ?: JsonNull
        },
        "downloadBlock" to { input ->
            val target = input["tracks"]?.jsonArray?.map {
                val t = it.jsonObject
                DownloadRules.Target(t.string("id")!!, t.bool("pending"), t.bool("private"))
            } ?: List(input.int("plainTracks")) { DownloadRules.Target(it.toString(), pending = false, private = false) }
            val block = if (input.containsKey("max")) DownloadRules.block(target, input.int("max")) else DownloadRules.block(target)
            when (block) {
                null -> JsonNull
                is DownloadRules.Block.TooMany -> buildJsonObject { put("kind", "too_many"); put("count", block.count) }
                is DownloadRules.Block.Pending -> buildJsonObject { put("kind", "pending"); put("track", block.id) }
                is DownloadRules.Block.Private -> buildJsonObject { put("kind", "private"); put("track", block.id) }
            }
        },
        "tripFormAction" to { input -> JsonPrimitive(TripForms.actionEnabled(input.string("text")!!, input.bool("busy"))) },
        "tripFold" to { input ->
            val folded = input.string("foldedId")
            val open = input.string("openId")
            val clicked = input.string("clicked")
            val click = clicked?.let { TripFold.folderClick(folded, open, it) } ?: TripFold.Click(folded, open = false)
            buildJsonObject {
                put("foldedId", click.foldedId)
                put("open", click.open)
                put("folded", TripFold.isFolded(click.foldedId, if (click.open) clicked else open))
            }
        },
        "libraryTripChip" to { input -> JsonPrimitive(LibraryRules.tripChipEnabled(input.bool("loaded"), input.bool("hasTrips"), input.bool("tripSet"))) },
        "libraryPager" to { input ->
            LibraryRules.pager(input.int("page"), input.int("total"), input.int("pageSize"))?.let {
                buildJsonObject { put("from", it.from); put("to", it.to); put("prev", it.prev); put("next", it.next) }
            } ?: JsonNull
        },
        "libraryEmptyReason" to { input ->
            JsonPrimitive(caseName(LibraryRules.emptyReason(libraryState(input["state"]!!.jsonObject), input.int("total"), input.bool("anyTrack")).name))
        },
        "syncBatches" to { input ->
            val batcher = SyncBatcher<String>()
            val batches = mutableListOf<List<String>>()
            for (track in input["tracks"]!!.jsonArray.map { it.jsonObject }) {
                batcher.add(track.string("id")!!, track.int("points"))?.let { batches += it }
            }
            batcher.rest().takeIf { it.isNotEmpty() }?.let { batches += it }
            JsonArray(batches.map { ids(it, sort = false) })
        },
        "syncSelectAll" to { input -> ids(SyncList.toggledAll(input.strings("ticked").toSet(), input.strings("tickable"))) },
        "pauseStretches" to { input ->
            val times = input["times"]!!.jsonArray.map { it.jsonPrimitive.long }.toLongArray()
            val pauses = input["pauses"]!!.jsonArray.map { span(it) }
            buildJsonArray { dev.holdmytrack.android.sync.Stretches.fromPauses(times, pauses).forEach { add(JsonPrimitive(it)) } }
        },
        "stretchLines" to { input ->
            val points = input["marks"]!!.jsonArray.mapIndexed { i, mark ->
                dev.holdmytrack.android.recording.RecordedPoint(i.toDouble(), 0.0, null, java.time.Instant.EPOCH, mark.jsonPrimitive.boolean)
            }
            JsonArray(dev.holdmytrack.android.sync.Stretches.lines(points).map { line -> JsonArray(line.map { JsonPrimitive(it.lat.toInt()) }) })
        },
        "syncVerdicts" to { input ->
            val results = input["results"]!!.jsonArray.map { it.jsonObject }.map { SyncResult(it.string("id")!!, it.string("status")!!, it.string("error").orEmpty()) }
            val verdicts = SyncVerdicts.of(input.strings("batch").map(::ruleCandidate), results)
            buildJsonObject {
                put("enqueued", ids(verdicts.enqueued.map { it.key }, sort = false))
                put("alreadyPresent", ids(verdicts.alreadyPresent.map { it.key }, sort = false))
                put("refused", JsonArray(verdicts.refused.map { (candidate, result) ->
                    buildJsonObject {
                        put("id", candidate.key)
                        put("error", result?.error?.ifBlank { null })
                    }
                }))
            }
        },
        "recordingSendAllowed" to { input -> JsonPrimitive(RecordingSendRules.sends(signedIn = true, input.bool("emailVerified"), input.bool("isDemo"))) },
        "recordingSendOrder" to { input ->
            val recordings = input["recordings"]!!.jsonArray.map { it.jsonObject }
            val unsent = recordings.map { RecordingSendRules.Unsent(it.string("id")!!, Instant.ofEpochMilli(it["startedAt"]!!.jsonPrimitive.long)) }
            val onItsWay = recordings.filter { it.bool("sent") }.map { it.string("id")!! }.toSet()
            ids(
                RecordingSendRules.toSend(
                    unsent, onItsWay, input.strings("hidden").toSet(), input.strings("held").toSet(), input.strings("refused").toSet(),
                    input.strings("setBack"), input.bool("retry"),
                ),
                sort = false,
            )
        },
        "recordingSendFailure" to { input ->
            val failure = when (val answer = input.string("answer")!!) {
                "none" -> java.net.SocketTimeoutException()
                "unreadable" -> IllegalArgumentException()
                else -> ApiException(answer.toInt(), "")
            }
            buildJsonObject {
                put("outcome", RecordingSendRules.failure(failure, input.bool("afterUnanswered")).name.lowercase())
                put("unanswered", RecordingSendRules.unanswered(failure))
            }
        },
        "recordingSendDeletion" to { input ->
            JsonPrimitive(RecordingSendRules.deletion(input.bool("stored"), input.bool("going"), input.bool("landed")).name.lowercase())
        },
        "recordingSendNote" to { input ->
            val reason = if (input.bool("refused")) "why" else null
            when (RecordingSendRules.note(input.bool("sent"), input.bool("sending"), input.bool("hidden"), reason, input.bool("isDemo"))) {
                null -> JsonNull
                RecordingSendRules.Note.Processing -> JsonPrimitive("processing")
                RecordingSendRules.Note.Sending -> JsonPrimitive("sending")
                RecordingSendRules.Note.Waiting -> JsonPrimitive("waiting")
                is RecordingSendRules.Note.Refused -> JsonPrimitive("refused")
            }
        },
        "recordingSendWaiting" to { input ->
            val keys = input["recordings"]!!.jsonArray.map { it.jsonObject }.filterNot { it.bool("sent") }.map { it.string("id")!! }
            JsonPrimitive(RecordingSendRules.waiting(keys, input.strings("hidden").toSet(), input.bool("isDemo")))
        },
        "editWrites" to { input ->
            val tracks = input["tracks"]!!.jsonArray.map { it.jsonObject }.map {
                track(it.string("id")!!).copy(trackType = it.string("trackType")!!, name = it.string("name"), description = it.string("description"))
            }
            val written = input["written"]!!.jsonArray.map { it.jsonObject }.map {
                EditPlan.Write(it.string("id")!!, it.string("trackType")!!, it.string("name")!!, it.string("description")!!)
            }
            JsonArray(EditPlan.writes(tracks, input.string("type")!!, input.string("name")!!, input.string("description")!!, written, input.strings("unsure").toSet()).map {
                buildJsonObject { put("id", it.id); put("trackType", it.trackType); put("name", it.name); put("description", it.description) }
            })
        },
        "openingMove" to { input ->
            JsonPrimitive(OpeningView.move(input.bool("found"), input.bool("following"), input.bool("tripOpen"), input.bool("flightAsked"), input.bool("moved")).name.lowercase())
        },
        "tripListAnswer" to { input ->
            val failed = input.bool("failed")
            buildJsonObject {
                put("openGone", TripsList.openGone(input.bool("quiet"), input.string("open"), input.strings("listed").toSet(), failed))
                put("showsError", TripsList.showsError(input.bool("quiet"), input.bool("ready"), failed))
            }
        },
        "uploadWatch" to { input ->
            val step = ImportWatch.step(input.string("status")!!)
            buildJsonObject { put("landed", step.landed); put("done", step.done) }
        },
        "framePadding" to { input ->
            val (top, bottom) = FrameRules.fit(input.int("height"), input.int("top"), input.int("coveredBelow"), input.int("pad"), input.int("minSpan"))
            buildJsonObject { put("top", top); put("bottom", bottom) }
        },
        "importRetry" to { input -> ImportWatch.delay(input.int("failures"), input.int("watched").toLong())?.let { JsonPrimitive(it) } ?: JsonNull },
        "notificationPopUps" to { input ->
            fun heard(key: String) = input[key]!!.jsonArray.map { it.jsonObject }.map {
                NotificationRules.Heard(it["id"]!!.jsonPrimitive.long, it["at"]!!.jsonPrimitive.long, it["announcedAt"]!!.jsonPrimitive.long, it.bool("new"), it.bool("quiet"))
            }
            val known = NotificationRules.Known(input["since"]?.jsonPrimitive?.longOrNull, input["passed"]!!.jsonPrimitive.long)
            val (next, show) = NotificationRules.popUps(known, heard("listed"), heard("passing"), input.bool("listOpen"))
            buildJsonObject {
                put("since", next.since)
                put("passed", next.passed)
                put("show", buildJsonArray { show.forEach { add(JsonPrimitive(it)) } })
            }
        },
        "notificationGivesWay" to { input ->
            val shown = input["shown"]!!.jsonArray.map { it.jsonObject }.map { NotificationRules.Shown(it["id"]!!.jsonPrimitive.long, it.bool("failed"), it.bool("passing")) }
            NotificationRules.givesWay(shown)?.let { JsonPrimitive(it) } ?: JsonNull
        },
        "notificationTap" to { input ->
            val place = if (input.string("place") == "popUp") NotificationRules.Place.POP_UP else NotificationRules.Place.LIST
            JsonPrimitive(caseName(NotificationRules.tap(place, input.int("items"), input.bool("opens")).name))
        },
        "notificationTarget" to { input ->
            val target = input["target"] as? JsonObject
            when (val screen = NotificationRules.screen(target?.string("kind"), target?.string("id"), target?.string("day"))) {
                null -> JsonNull
                is NotificationRules.Screen.Track -> buildJsonObject { put("screen", "track"); put("id", screen.id); put("day", screen.day) }
                NotificationRules.Screen.Library -> buildJsonObject { put("screen", "library") }
                NotificationRules.Screen.Privacy -> buildJsonObject { put("screen", "privacy") }
                NotificationRules.Screen.DataDownload -> buildJsonObject { put("screen", "dataDownload") }
                NotificationRules.Screen.Trips -> buildJsonObject { put("screen", "trips") }
                is NotificationRules.Screen.Page -> buildJsonObject { put("screen", "page"); put("path", screen.path) }
            }
        },
        "notificationBadge" to { input ->
            NotificationRules.badge(input.int("unseen"), input.bool("unreadFailure"))?.let { buildJsonObject { put("text", it.text); put("failed", it.failed) } } ?: JsonNull
        },
        "notificationPages" to { input ->
            fun pages(json: JsonObject) = NotificationRules.Pages(
                json["rows"]!!.jsonArray.map { it.jsonObject }.map { it["id"]!!.jsonPrimitive.long to it["at"]!!.jsonPrimitive.long }, json.string("next"),
            )
            val next = NotificationRules.pages(pages(input), pages(input["page"]!!.jsonObject), { it.first }, { it.second })
            buildJsonObject {
                put("ids", buildJsonArray { next.rows.forEach { add(JsonPrimitive(it.first)) } })
                put("next", next.next)
            }
        },
        "notificationCheck" to { input -> JsonPrimitive(NotificationRules.check(input.bool("processing"))) },
        "batchDone" to { input ->
            JsonPrimitive(SendBatch.done(SendBatch.Kind.valueOf(enumName(input.string("kind")!!)), input["status"]?.jsonPrimitive?.intOrNull, input.int("remaining")))
        },
        "deleteDone" to { input -> JsonPrimitive(deleteDone(input.int("status"))) },
        "privateDrawOrder" to { input ->
            val circle = { id: String -> Circle(id, 0.0, 0.0, 200) }
            ids(PrivateLocationsOverlay.drawOrder(input.strings("saved").map(circle), input.string("editing")?.let(circle)).map { it.id!! }, sort = false)
        },
        "profileStats" to { input ->
            val days = input["days"]!!.jsonArray.map { it.jsonObject }.map { TrackDay(it.string("date")!!, it.int("count"), it["distanceMeters"]!!.jsonPrimitive.double) }
            val totals = ProfileStats.statsOf(days)
            val weeks = ProfileStats.recentWeeks(days, LocalDate.parse(input.string("today")!!), input.int("weeks"))
            buildJsonObject {
                put("count", totals.count)
                put("distanceMeters", totals.distanceMeters)
                put("activeDays", totals.activeDays)
                put("longestStreakDays", totals.longestStreakDays)
                put("weeks", buildJsonArray { weeks.forEach { add(JsonPrimitive(it)) } })
            }
        },
        "youRefresh" to { input ->
            fun mark(json: JsonElement?): YouRefresh.Mark? = (json as? JsonObject)?.let {
                YouRefresh.Mark(it["atMs"]!!.jsonPrimitive.long, it.string("tileVersion")!!, LocalDate.parse(it.string("today")!!), it.string("notified").orEmpty())
            }
            val reads = YouRefresh.of(mark(input["numbers"]), input["accountAtMs"]?.jsonPrimitive?.longOrNull, mark(input["now"])!!, input["resumed"]!!.jsonPrimitive.boolean)
            buildJsonObject {
                put("account", reads.account)
                put("numbers", reads.numbers)
            }
        },
        "similarSpans" to { input ->
            fun at(span: String, end: String) = Instant.EPOCH.plusNanos(Math.round(input[span]!!.jsonObject[end]!!.jsonPrimitive.double * 1_000_000))
            JsonPrimitive(Similar.overlaps(at("a", "start"), at("a", "end"), at("b", "start"), at("b", "end")))
        },
        "signInFields" to { input ->
            when (val fields = SignInFields.of(input.string("email")!!, input.string("password")!!)) {
                SignInFields.Missing -> JsonPrimitive("missing")
                is SignInFields.Submit -> buildJsonObject {
                    put("submit", buildJsonObject {
                        put("email", fields.email)
                        put("password", fields.password)
                    })
                }
            }
        },
        "verifyAction" to { input ->
            when (val action = VerifyAction.of(input.string("typed")!!)) {
                VerifyAction.Check -> JsonPrimitive("check")
                is VerifyAction.Submit -> buildJsonObject { put("submit", action.code) }
            }
        },
        "uploadPlan" to { input ->
            val files = input["files"]!!.jsonArray.map { it.jsonObject }.map { UploadPlan.Picked(it.string("name")!!, it.int("size").toLong()) }
            val plan = UploadPlan.of(files)
            buildJsonObject {
                put("send", JsonArray(plan.send.map { JsonPrimitive(it) }))
                put("refusals", JsonArray(plan.refusals.map { refusal ->
                    when (refusal) {
                        is UploadPlan.Refusal.Zip -> buildJsonObject { put("kind", "zip"); put("name", refusal.name) }
                        is UploadPlan.Refusal.WrongType -> buildJsonObject { put("kind", "wrongType"); put("name", refusal.name) }
                        is UploadPlan.Refusal.TooMany -> buildJsonObject { put("kind", "tooMany"); put("count", refusal.count) }
                        is UploadPlan.Refusal.TooLarge -> buildJsonObject { put("kind", "tooLarge"); put("name", refusal.name) }
                    }
                }))
            }
        },
        "pendingBatches" to { input ->
            JsonArray(PendingDiff.batches(input.strings("ids"), input.int("size")).map { ids(it, sort = false) })
        },
        "pendingCheck" to { input ->
            val watched = PendingDiff.watched(input.strings("pending"), input.strings("awaiting"))
            val answer = PendingDiff.answer(watched, input.strings("stillPending"), input.strings("listed").toSet())
            buildJsonObject {
                put("watched", ids(watched, sort = false))
                put("moved", answer.moved)
                put("finished", ids(answer.finished))
            }
        },
        "toolbarTarget" to { input -> ids(PanelRules.targetIds(input.strings("checked").toSet(), input.string("focused"))) },
        "satelliteStatus" to { input ->
            val status = SatelliteStatus.of(input.bool("loaded"), input.bool("failed"), input.number("waitedMs").toLong())
            buildJsonObject { put("status", status.name.lowercase()); put("look", SatelliteStatus.look(input.bool("on"), status)) }
        },
        "statsOffered" to { input -> JsonPrimitive(ExportStatsRules.offered(input.strings("checked").toSet(), input.string("tripId"))) },
        "statsCardPlacement" to { input ->
            val card = input["card"]!!.jsonObject
            val (x, y) = ExportStatsRules.placement(input.int("width"), input.int("height"), card.int("width"), card.int("height"))
            buildJsonObject { put("x", x); put("y", y) }
        },
        "targetVisibility" to { input -> ids(PanelRules.toggledVisibility(input.strings("hidden").toSet(), input.strings("target").toSet())) },
        "photoScope" to { input ->
            val edit = (input["editWindowIds"] as? JsonArray)?.map { it.jsonPrimitive.content }
            val scope = PhotoMarkerScope.scope(
                MapMode.valueOf(input.string("mode")!!.uppercase()),
                editOpen = edit != null,
                editSingleId = edit?.singleOrNull(),
                focused = input.string("focused"),
                tripId = input.string("tripId"),
            )
            scope?.split(':', limit = 2)?.let { (kind, id) -> buildJsonObject { put(kind, id) } } ?: JsonNull
        },
        "photoGroup" to { input ->
            val points = input["photos"]!!.jsonArray.map { it.jsonObject["lat"]!!.jsonPrimitive.double to it.jsonObject["lon"]!!.jsonPrimitive.double }
            PhotoMarkerScope.groupFit(points)?.let { box ->
                buildJsonObject { put("fit", buildJsonArray { box.forEach { add(JsonPrimitive(it)) } }) }
            } ?: JsonPrimitive("open")
        },
        "distanceBounds" to { input -> distanceJson(TrackFacets.distanceBounds(tracks(input["tracks"]))) },
        "distanceFilter" to { input ->
            val knob = DistanceKnob.valueOf(input.string("knob")!!.uppercase())
            distanceJson(TrackFacets.nextDistanceFilter(distance(input["bounds"])!!, distance(input["current"])!!, knob, input.number("value"), input.string("system") == "imperial"))
        },
        "distanceWholeBounds" to { input -> distanceJson(TrackFacets.wholeDistanceBounds(distance(input["bounds"]), input.string("system") == "imperial")) },
        "typeFacets" to { input ->
            buildJsonArray {
                TrackFacets.typeFacets(tracks(input["tracks"]), distance(input["distanceFilter"])).forEach { facet ->
                    add(buildJsonObject { put("type", facet.type); put("count", facet.count) })
                }
            }
        },
        "typeSearch" to { input ->
            val options = input["options"]!!.jsonArray.map { it.jsonObject.let { o -> TypeSearch.Option(o.string("value")!!, o.string("label")!!) } }
            val result = TypeSearch.search(options, input.string("query")!!, input["maxLength"]!!.jsonPrimitive.int)
            buildJsonObject {
                put("shown", buildJsonArray { result.shown.forEach { add(JsonPrimitive(it.value)) } })
                put("add", result.add?.let(::JsonPrimitive) ?: JsonNull)
            }
        },
        "typeOptions" to { input ->
            typeCounts(TypeSearch.options(input.string("current")!!, typeCountList(input["known"])))
        },
        "recordingTypes" to { input ->
            val server = LinkedHashMap<String, Int>().apply { typeCountList(input["server"]).forEach { put(it.type, it.count) } }
            typeCounts(RecordingTypes.known(server, input.strings("local")))
        },
        "passesFilters" to { input ->
            JsonPrimitive(TrackFacets.passesFilters(facetTrack(input["track"]!!.jsonObject), input.strings("excludedTypes").toSet(), distance(input["distanceFilter"])))
        },
        "trackZone" to { input ->
            // A phone zone no case names, so falling through to it reads as null.
            val phone = ZoneId.of("Pacific/Kiritimati")
            JsonPrimitive(TrackZone.of(input.string("own"), input.string("account"), phone).takeIf { it != phone }?.id)
        },
        "photoClusters" to { input ->
            val points = input["points"]!!.jsonArray.map { it.jsonObject }.map { ScreenPoint(it.string("id")!!, it.number("x").toFloat(), it.number("y").toFloat()) }
            buildJsonArray {
                PhotoClusters.cluster(points, input.number("radius").toFloat()).forEach { group ->
                    add(buildJsonObject { put("ids", ids(group.ids, sort = false)); put("x", group.x); put("y", group.y) })
                }
            }
        },
        "fogLevelInView" to { input -> JsonPrimitive(FogLevels.inView(fogLevels(input), input.number("zoom"), input.string("locked"))) },
        "fogLevelPick" to { input ->
            val pick = FogLevels.pick(fogLevels(input), input.number("zoom"), input.string("locked"), input.string("picked")!!)
            buildJsonObject {
                put("locked", pick.locked?.let(::JsonPrimitive) ?: JsonNull)
                put("zoom", pick.zoom?.let(::JsonPrimitive) ?: JsonNull)
            }
        },
        "fogPlaceLabel" to { input ->
            val catalog = input.strings("catalog").toSet()
            val props = input["props"]!!.jsonObject.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.let { p -> p.booleanOrNull ?: p.doubleOrNull ?: p.content }
            }
            val label = FogPlaceLabel.of(props) { it in catalog }
            label?.let { l ->
                buildJsonObject {
                    put("name", l.name)
                    put("kindKey", l.kindKey)
                    put("within", l.within)
                    put("visitedKey", l.visitedKey)
                    put("counts", buildJsonArray {
                        l.counts.forEach { c -> add(buildJsonObject { put("key", c.key); put("explored", c.explored); put("total", c.total) }) }
                    })
                }
            } ?: JsonNull
        },
        "basemapStatus" to { input -> JsonPrimitive(BasemapStatus.of(input.bool("loaded"), input.bool("failed"), input.number("waitedMs").toLong()).name.lowercase()) },
        "accountEmail" to { input -> JsonPrimitive(AccountCard.showsEmail(input.string("displayName")!!, input.string("email")!!, input.bool("demo"))) },
        "largeText" to { input -> JsonPrimitive(LargeText.isOn(input.number("scale").toFloat())) },
        "rowStacks" to { input ->
            val widths = input["widths"]!!.jsonArray.map { it.jsonPrimitive.content.toFloat() }
            JsonPrimitive(RowStacks.stacks(widths, input.number("gap").toFloat(), input.number("available").toFloat(), RowShares.valueOf(input.string("shares")!!.uppercase())))
        },
        "mapTracksFilters" to { input -> JsonPrimitive(MapChromeRules.tracksFiltersApply(PanelTab.valueOf(input.string("tab")!!.uppercase()))) },
        "recordingFollow" to { input ->
            val tab = PanelTab.valueOf(input.string("tab")!!.uppercase())
            val recording = input.bool("recording")
            val following = FollowRules.next(input.bool("following"), FollowRules.Event.valueOf(input.string("event")!!.uppercase()), tab)
            buildJsonObject {
                put("following", following)
                put("follows", FollowRules.follows(recording, following, tab))
                put("locateIsToggle", FollowRules.locateIsToggle(recording, tab))
            }
        },
        "planBox" to { input -> PlanRules.box(planRoute(input["route"]!!))?.let(::numbers) ?: JsonNull },
        "planWaypoints" to { input -> JsonArray(PlanRules.waypoints(planRoute(input["route"]!!), input.int("between")).map(::numbers)) },
        "planTravelMode" to { input -> JsonPrimitive(PlanRules.travelMode(TrackKind.fromWire(input.string("kind")!!))) },
        "planGoogleUrl" to { input -> JsonPrimitive(PlanRules.googleUrl(planPoints(input["points"]!!), input.string("mode"))) },
        "planStartGoogleUrl" to { input -> JsonPrimitive(PlanRules.startGoogleUrl(planRoute(input["route"]!!))) },
        "planEdit" to { input ->
            val plan = input["plan"]!!.jsonObject
            PlanRules.edit(plan.string("name")!!, plan.string("trackType")!!, input.string("name")!!, input.string("trackType")!!)?.let { edit ->
                buildJsonObject {
                    edit.name?.let { put("name", it) }
                    edit.trackType?.let { put("trackType", it) }
                }
            } ?: JsonNull
        },
        "plansRead" to { input ->
            val marks = PlanRules.afterRead(input.strings("listed"), PlanRules.Marks(input.string("focused"), input.string("pinned")))
            buildJsonObject { put("focused", marks.focused); put("pinned", marks.pinned) }
        },
        "plansShown" to { input -> ids(PlanRules.shown(panelTab(input), input.strings("plans"), input.string("pinned")), sort = false) },
        "planTap" to { input -> JsonPrimitive(PlanRules.tapped(panelTab(input), input.string("track"), input.string("plan"))) },
        "mapTapFocusesTrack" to { input -> JsonPrimitive(MapChromeRules.tapFocusesTrack(PanelTab.valueOf(input.string("tab")!!.uppercase()))) },
        "photoMarkerSize" to { input -> JsonPrimitive(PhotoClusters.markerSize(input.number("zoom")).name.lowercase()) },
        "photoMarkerLayout" to { input ->
            val points = input["points"]!!.jsonArray.map { it.jsonObject }.map { ScreenPoint(it.string("id")!!, it.number("x").toFloat(), it.number("y").toFloat()) }
            val placed = PhotoClusters.layout(
                points, input.number("zoom"), input.string("activeId"), input.string("loneId"),
                input.number("width").toFloat(), input.number("height").toFloat(), input.number("scale").toFloat(),
            )
            buildJsonArray {
                placed.forEach { m ->
                    add(buildJsonObject {
                        put("ids", ids(m.ids, sort = false)); put("x", m.x); put("y", m.y); put("diameter", m.diameter)
                        put("active", m.active); put("small", m.small)
                    })
                }
            }
        },
        "photoRoutePoint" to { input ->
            val point = photoRoute(input).pointAt(input.number("fraction"))
            buildJsonObject { put("lon", point.lon); put("lat", point.lat); put("t", point.t) }
        },
        "photoRouteFraction" to { input -> JsonPrimitive(photoRoute(input).fractionAt(input["t"]!!.jsonPrimitive.long)) },
        "photoRouteStart" to { input ->
            val placed = input["placed"]!!.jsonObject.mapValues { (it.value as? JsonPrimitive)?.takeIf { v -> v !is JsonNull }?.double }
            val anchors = input["anchors"]!!.jsonObject.mapValues { anchor(it.value) }
            JsonPrimitive(photoRoute(input).startFraction(anchor(input["anchor"]), placed, anchors))
        },
        "photoFit" to { input -> sizeJson(PhotoZoom.fitSize(size(input["image"]), size(input["stage"]))) },
        "photoZoom" to { input ->
            val point = input["point"]!!.jsonObject
            viewJson(PhotoZoom.zoomAt(view(input), input.number("factor").toFloat(), point.number("x").toFloat(), point.number("y").toFloat(), size(input["fitted"]), size(input["stage"])))
        },
        "photoPan" to { input ->
            viewJson(PhotoZoom.panBy(view(input), input.number("dx").toFloat(), input.number("dy").toFloat(), size(input["fitted"]), size(input["stage"])))
        },
        "photoClamp" to { input -> viewJson(PhotoZoom.clamp(view(input), size(input["fitted"]), size(input["stage"]))) },
        "distanceParts" to { input -> partsJson(FormatParts.distance(input.number("meters"), input.string("system") == "imperial")) },
        "totalDistanceParts" to { input -> partsJson(FormatParts.totalDistance(input.number("meters"), input.string("system") == "imperial")) },
        "distanceBandParts" to { input -> partsJson(FormatParts.distanceBand(input.number("meters"), input.string("system") == "imperial")) },
        "durationParts" to { input ->
            val (key, args) = when (val parts = FormatParts.duration(input["seconds"]!!.jsonPrimitive.long)) {
                is DurationParts.HoursMinutes -> "duration.hm" to buildJsonObject { put("h", parts.h); put("m", parts.m) }
                is DurationParts.Minutes -> "duration.m" to buildJsonObject { put("m", parts.m) }
                is DurationParts.Seconds -> "duration.s" to buildJsonObject { put("s", parts.s) }
            }
            buildJsonObject { put("key", key); put("args", args) }
        },
        "editRouteFold" to { input -> editJson(EditRouteOps.fold(edit(input["base"]), ops(input))) },
        "editRouteApply" to { input -> buildJsonArray { EditRouteOps.apply(points(input["points"]), edit(input["edit"])!!).forEach { add(pointJson(it)) } } },
        "editRouteChop" to { input -> opJson(EditRouteOps.chop(points(input["visible"]), input.int("lo"), input.int("hi"))) },
        "editRouteBridge" to { input -> opJson(EditRouteOps.bridge(points(input["visible"]), input.int("lo"), input.int("hi"))) },
        "editRouteBreak" to { input -> opJson(EditRouteOps.breakAt(points(input["visible"]), ints(input["stretches"]), input.int("lo"), input.int("hi"))) },
        "editRouteStretches" to { input ->
            buildJsonArray { EditRouteOps.applyStretched(points(input["points"]), ints(input["stretches"]), edit(input["edit"])!!).starts.forEach { add(JsonPrimitive(it)) } }
        },
        "editRouteStep" to { input ->
            val visible = points(input["visible"])
            JsonPrimitive(
                RouteTools.step(
                    visible, stretchesOrStart(input), input.flag("smooth"), input.number("pos"), input.int("dir"),
                    input.numberOrNull("min") ?: 0.0, input.numberOrNull("max") ?: (visible.size - 1).toDouble(),
                ),
            )
        },
        "editRouteNearest" to { input ->
            JsonPrimitive(RouteTools.nearest(points(input["visible"]), stretchesOrStart(input), input.flag("smooth"), input.number("lon"), input.number("lat")))
        },
        "editRouteTapKnob" to { input -> JsonPrimitive(RouteTools.tapKnob(input.int("lo"), input.int("hi"), input.int("index")).name.lowercase()) },
        "editRouteTool" to { input ->
            fun pair(key: String) = input[key]?.takeUnless { it is JsonNull }?.jsonArray?.let { it[0].jsonPrimitive.double to it[1].jsonPrimitive.double }
            val state = ToolState(
                RouteTool.of(input.string("tool")!!), points(input["visible"]), stretchesOrStart(input),
                input.numberOrNull("lo")?.toInt() ?: 0, input.numberOrNull("hi")?.toInt() ?: 0, input.numberOrNull("at") ?: 0.0,
                pair("place"), pair("moveTo"), input.numberOrNull("splitAt")?.toLong(),
                input["recorded"]?.jsonArray.orEmpty().mapTo(HashSet()) { it.jsonPrimitive.long },
            )
            when (val outcome = RouteTools.outcome(state)) {
                is ToolOutcome.Op -> buildJsonObject { put("op", opJson(outcome.op)) }
                is ToolOutcome.Reason -> buildJsonObject { put("reason", outcome.reason.wire) }
            }
        },
        "editRouteSplitPoint" to { input -> JsonPrimitive(EditRouteOps.splitPoint(ops(input))) },
        "editRouteMove" to { input -> opJson(EditRouteOps.move(input["t"]!!.jsonPrimitive.long, input.number("lon"), input.number("lat"))) },
        "editRouteDistances" to { input ->
            buildJsonArray { EditRouteOps.cumulativeDistances(points(input["points"]), stretchesOrStart(input)).forEach { add(JsonPrimitive(it)) } }
        },
        "layerInsertion" to { input ->
            MapLayersDoc.insertionPoint(input.strings("current"), input.strings("order"), input.string("id")!!, input.strings("own").toSet(), input.string("fallback"))
                ?.let(::JsonPrimitive) ?: JsonNull
        },
        "webPageRoute" to { input ->
            val link = input["link"]!!.jsonObject
            val base = input["base"]!!.jsonObject
            val route = WebRoute.of(
                link.string("scheme"), link.string("authority"), link.string("path"),
                base.string("scheme"), base.string("authority"), input.string("page")!!,
                input["leaving"]?.jsonPrimitive?.booleanOrNull == true, input["onboarding"]?.jsonPrimitive?.booleanOrNull == true,
                input["post"]?.jsonPrimitive?.booleanOrNull == true,
            )
            when (route) {
                WebRoute.Route.Stay -> JsonPrimitive("stay")
                WebRoute.Route.Outside -> JsonPrimitive("outside")
                WebRoute.Route.Ignore -> JsonPrimitive("ignore")
                WebRoute.Route.Close -> JsonPrimitive("close")
                WebRoute.Route.Onboarded -> JsonPrimitive("onboarded")
            }
        },
        "layerLift" to { input -> JsonPrimitive(MapLayersDoc.needsLift(input.strings("current"), input.string("id")!!, input.strings("own").toSet())) },
        "panelState" to { input ->
            val all = input["tracks"]!!.jsonArray.map { it.jsonObject }.map { facetTrack(it).copy(id = it.string("id")!!) }
            val state = input["state"]!!.jsonObject
            val panel = PanelState()
            panel.setTracks(all)
            // Hidden first: hiding goes through the toolbar's target, the checked group.
            state.strings("hidden").forEach { panel.toggleChecked(it) }
            panel.toggleTargetVisibility()
            panel.clearChecked()
            // Filters before checks: setting a filter unchecks what it hides.
            state.strings("excludedTypes").forEach(panel::toggleType)
            panel.setDistanceFilter(distance(state["distanceFilter"]))
            state.strings("checked").forEach { panel.toggleChecked(it) }
            state.string("focused")?.let(panel::focus)
            val event = input["event"]!!.jsonObject
            when (val type = event.string("type")) {
                "checkToggled" -> panel.toggleChecked(event.string("id")!!)
                "checkAll" -> panel.checkAll()
                "checksCleared" -> panel.clearChecked()
                "checksInverted" -> panel.invertChecked()
                "visibilityToggled" -> panel.toggleTargetVisibility()
                "typeToggled" -> panel.toggleType(event.string("trackType")!!)
                "distanceSet" -> panel.setDistanceFilter(distance(event["filter"]))
                "filtersReset" -> panel.resetFilters()
                "listLoaded" -> event.strings("ids").toSet().let { ids -> panel.setTracks(all.filter { it.id in ids }) }
                else -> error("no Android event $type")
            }
            buildJsonObject {
                put("checked", ids(panel.checked))
                put("focused", panel.focused?.let(::JsonPrimitive) ?: JsonNull)
                put("hidden", ids(panel.hidden))
                put("excludedTypes", ids(panel.excludedTypes))
                put("distanceFilter", distanceJson(panel.distanceFilter))
            }
        },
        "areaLoad" to { input ->
            val total = (input["total"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int
            val result = AreaLoad.of(input.number("zoom"), input.int("listed"), total)
            buildJsonObject {
                put("load", result.load.name.lowercase())
                put("capped", result.capped)
            }
        },
        "fitBoxes" to { input -> boxesJson(FitBoxes.of(framable(input))) },
        "selectionBoxes" to { input -> boxesJson(FitBoxes.selection(framable(input))) },
        "openingView" to { input ->
            val boxes = input["boxes"]!!.jsonArray.map { box -> box.jsonArray.map { it.jsonPrimitive.double } }
            val viewport = input["viewport"]!!.jsonObject
            OpeningView.of(boxes, viewport.number("width"), viewport.number("height"))?.let { view ->
                buildJsonObject {
                    put("center", buildJsonArray { add(JsonPrimitive(view.lon)); add(JsonPrimitive(view.lat)) })
                    put("zoom", view.zoom)
                }
            } ?: JsonNull
        },
        "dateFilterBounds" to { input ->
            val bounds = DateFilter.bounds(input.string("earliest"), input.string("latest"), input.string("today")!!)
            buildJsonObject {
                put("min", bounds.min)
                put("max", bounds.max)
            }
        },
        "dateFilterLabel" to { input ->
            when (val label = DateFilter(input.string("after"), input.string("before")).label) {
                DateFilter.Label.All -> buildJsonObject { put("kind", "all") }
                is DateFilter.Label.Between -> buildJsonObject {
                    put("kind", "between")
                    put("after", label.after)
                    put("before", label.before)
                }
                is DateFilter.Label.After -> buildJsonObject {
                    put("kind", "after")
                    put("after", label.after)
                }
                is DateFilter.Label.Before -> buildJsonObject {
                    put("kind", "before")
                    put("before", label.before)
                }
            }
        },
        "dateFilterSet" to { input ->
            val bounds = input["bounds"]!!.jsonObject
            val end = if (input.string("end") == "after") DateFilter.End.AFTER else DateFilter.End.BEFORE
            val change = dates(input["current"]!!.jsonObject).setting(end, input.string("value"), DateFilter.Bounds(bounds.string("min")!!, bounds.string("max")!!))
            buildJsonObject {
                put("filter", datesJson(change.filter))
                put("fly", change.fly)
            }
        },
        "webSession" to { input ->
            val state = input["state"]!!.jsonObject
            val panel = PanelState()
            val session = MapSession(panel)
            // The Trip first: opening one starts the selection set up below over.
            state.string("tripId")?.let { session.enterTrip(it); session.consumeFly() }
            (state["dates"] as? JsonObject)?.let { session.setDates(dates(it), fly = false) }
            (state["area"] as? JsonArray)?.let { area -> session.areaLoaded(area.map { it.jsonPrimitive.double }) }
            val ids = (state.strings("checked") + state.strings("hidden")).distinct()
            panel.setTracks(ids.map(::track))
            // Hidden first: hiding goes through the toolbar's target, the checked group.
            state.strings("hidden").forEach { panel.toggleChecked(it) }
            panel.toggleTargetVisibility()
            panel.clearChecked()
            state.strings("checked").forEach { panel.toggleChecked(it) }
            state.strings("excludedTypes").forEach(panel::toggleType)
            val event = input["event"]!!.jsonObject
            when (val type = event.string("type")) {
                "datesSet" -> session.setDates(dates(event["dates"]!!.jsonObject), event.bool("fly"))
                "areaLoaded" -> session.areaLoaded(event["area"]!!.jsonArray.map { it.jsonPrimitive.double })
                "dayViewed" -> session.viewDay(event.string("day")!!)
                "tripEntered" -> session.enterTrip(event.string("id")!!)
                "tripExited" -> session.exitTrip()
                else -> error("no Android event $type")
            }
            buildJsonObject {
                put("dates", datesJson(session.dates))
                put("area", session.area?.let { area -> buildJsonArray { area.forEach { add(JsonPrimitive(it)) } } } ?: JsonNull)
                session.tripId?.let { put("tripId", it) }
                put("checked", ids(panel.checked))
                put("hidden", ids(panel.hidden))
                put("excludedTypes", ids(panel.excludedTypes))
                put("flyRequest", session.flyRequest)
            }
        },
    )

    private fun dates(json: JsonObject) = DateFilter(json.string("after"), json.string("before"))

    private fun datesJson(filter: DateFilter) = buildJsonObject {
        put("after", filter.after?.let(::JsonPrimitive) ?: JsonNull)
        put("before", filter.before?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.int

    private fun JsonObject.number(key: String): Double = this[key]!!.jsonPrimitive.double

    private fun partsJson(parts: DistanceParts) = buildJsonObject {
        put("value", parts.value)
        put("minDecimals", parts.minDecimals)
        put("maxDecimals", parts.maxDecimals)
        put("grouping", parts.grouping)
        put("unit", parts.unit.name.lowercase())
    }

    private fun distance(json: JsonElement?): DistanceRange? = (json as? JsonObject)?.let { DistanceRange(it.number("min"), it.number("max")) }

    private fun distanceJson(range: DistanceRange?): JsonElement = range?.let { buildJsonObject { put("min", it.min); put("max", it.max) } } ?: JsonNull

    private fun tracks(json: JsonElement?) = json!!.jsonArray.map { facetTrack(it.jsonObject) }

    private fun framable(input: JsonObject) = input["tracks"]!!.jsonArray.map { it.jsonObject }.map { json ->
        track("a").copy(
            bbox = (json["bbox"] as? JsonArray)?.map { it.jsonPrimitive.double },
            pending = json.bool("pending"),
            isPrivate = json.bool("private"),
        )
    }

    private fun boxesJson(boxes: List<List<Double>>) = buildJsonArray { boxes.forEach { box -> add(buildJsonArray { box.forEach { add(JsonPrimitive(it)) } }) } }

    private fun facetTrack(json: JsonObject) = track("a").copy(
        trackType = json.string("trackType")!!,
        distanceMeters = (json["distanceMeters"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.double,
        isPrivate = json["private"]?.jsonPrimitive?.booleanOrNull ?: false,
    )

    private fun photoRoute(input: JsonObject) = PhotoRoute(
        input["points"]!!.jsonArray.map { it.jsonObject }.map { TimedPoint(it.number("lon"), it.number("lat"), it["t"]!!.jsonPrimitive.long) },
        stretchesOrStart(input),
    )

    private fun ints(json: JsonElement?): List<Int> = json!!.jsonArray.map { it.jsonPrimitive.int }

    /** A rule's `stretches`, or one stretch when it has none. */
    private fun stretchesOrStart(input: JsonObject): List<Int> = (input["stretches"] as? JsonArray)?.let(::ints) ?: listOf(0)

    private fun anchor(json: JsonElement?): PlaceAnchor? = (json as? JsonObject)?.let {
        it.string("waiting")?.let(PlaceAnchor::Waiting) ?: PlaceAnchor.At(it["t"]!!.jsonPrimitive.long)
    }

    private fun size(json: JsonElement?) = json!!.jsonObject.let { PhotoZoom.Size(it.number("width").toFloat(), it.number("height").toFloat()) }

    private fun sizeJson(size: PhotoZoom.Size) = buildJsonObject { put("width", size.width); put("height", size.height) }

    private fun view(input: JsonObject) = input["view"]!!.jsonObject.let { PhotoZoom.View(it.number("scale").toFloat(), it.number("x").toFloat(), it.number("y").toFloat()) }

    private fun viewJson(view: PhotoZoom.View) = buildJsonObject { put("scale", view.scale); put("x", view.x); put("y", view.y) }

    private fun points(json: JsonElement?): List<RoutePoint> = json!!.jsonArray.map { point ->
        val (lon, lat, t) = point.jsonArray.map { it.jsonPrimitive }
        RoutePoint(lon.double, lat.double, t.long)
    }

    private fun pointJson(point: RoutePoint) = buildJsonArray {
        add(JsonPrimitive(point.lon))
        add(JsonPrimitive(point.lat))
        add(JsonPrimitive(point.t))
    }

    private fun span(json: JsonElement): Pair<Long, Long> = json.jsonArray.let { it[0].jsonPrimitive.long to it[1].jsonPrimitive.long }

    private fun spanJson(span: Pair<Long, Long>) = buildJsonArray {
        add(JsonPrimitive(span.first))
        add(JsonPrimitive(span.second))
    }

    private fun edit(json: JsonElement?): RouteEdit? = (json as? JsonObject)?.let { edit ->
        RouteEdit(
            keep = (edit["keep"] as? JsonArray)?.let(::span),
            remove = (edit["remove"] as? JsonArray)?.map(::span).orEmpty(),
            breaks = (edit["break"] as? JsonArray)?.map(::span).orEmpty(),
            drop = (edit["drop"] as? JsonArray)?.map { it.jsonPrimitive.long }.orEmpty(),
            move = positions(edit["move"]),
            add = positions(edit["add"]),
        )
    }

    private fun positions(json: JsonElement?): Map<Long, Pair<Double, Double>> =
        (json as? JsonObject)?.entries?.associate { (t, to) -> t.toLong() to (to.jsonArray[0].jsonPrimitive.double to to.jsonArray[1].jsonPrimitive.double) }.orEmpty()

    private fun positionsJson(positions: Map<Long, Pair<Double, Double>>) = buildJsonObject {
        positions.forEach { (t, to) -> put(t.toString(), buildJsonArray { add(JsonPrimitive(to.first)); add(JsonPrimitive(to.second)) }) }
    }

    /** The edit with its empty fields left out, as the web folds it. */
    private fun editJson(edit: RouteEdit) = buildJsonObject {
        edit.keep?.let { put("keep", spanJson(it)) }
        if (edit.remove.isNotEmpty()) put("remove", buildJsonArray { edit.remove.forEach { add(spanJson(it)) } })
        if (edit.breaks.isNotEmpty()) put("break", buildJsonArray { edit.breaks.forEach { add(spanJson(it)) } })
        if (edit.drop.isNotEmpty()) put("drop", buildJsonArray { edit.drop.forEach { add(JsonPrimitive(it)) } })
        if (edit.move.isNotEmpty()) put("move", positionsJson(edit.move))
        if (edit.add.isNotEmpty()) put("add", positionsJson(edit.add))
    }

    private fun ops(input: JsonObject): List<EditOp> = input["ops"]!!.jsonArray.map { it.jsonObject }.map { op ->
        when (val kind = op.string("kind")) {
            "chop" -> EditOp.Chop(span(op["keep"]!!))
            "bridge" -> EditOp.Bridge(span(op["remove"]!!))
            "break" -> EditOp.Break(span(op["ends"]!!))
            "drop" -> EditOp.Drop(op["t"]!!.jsonPrimitive.long)
            "move" -> op["to"]!!.jsonArray.let { EditOp.Move(op["t"]!!.jsonPrimitive.long, it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
            "add" -> op["at"]!!.jsonArray.let { EditOp.Add(op["t"]!!.jsonPrimitive.long, it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) }
            "reset" -> EditOp.Reset
            "split" -> EditOp.Split(op["t"]!!.jsonPrimitive.long)
            else -> error("no Android op $kind")
        }
    }

    private fun opJson(op: EditOp?): JsonElement = when (op) {
        null -> JsonNull
        is EditOp.Chop -> buildJsonObject { put("kind", "chop"); put("keep", spanJson(op.keep)) }
        is EditOp.Bridge -> buildJsonObject { put("kind", "bridge"); put("remove", spanJson(op.remove)) }
        is EditOp.Break -> buildJsonObject { put("kind", "break"); put("ends", spanJson(op.ends)) }
        is EditOp.Add -> buildJsonObject {
            put("kind", "add")
            put("t", op.t)
            put("at", buildJsonArray { add(JsonPrimitive(op.lon)); add(JsonPrimitive(op.lat)) })
        }
        is EditOp.Drop -> buildJsonObject { put("kind", "drop"); put("t", op.t) }
        is EditOp.Move -> buildJsonObject {
            put("kind", "move")
            put("t", op.t)
            put("to", buildJsonArray { add(JsonPrimitive(op.lon)); add(JsonPrimitive(op.lat)) })
        }
        EditOp.Reset -> buildJsonObject { put("kind", "reset") }
        is EditOp.Split -> buildJsonObject { put("kind", "split"); put("t", op.t) }
    }

    private fun track(id: String) = Track(
        id = id, startedAt = "2026-10-01T08:00:00Z", trackType = "walking", name = null, distanceMeters = 1000.0,
        movingSeconds = 600, description = null, bbox = listOf(0.0, 0.0, 1.0, 1.0), pending = false, edited = false,
    )

    /** Numbers compared as numbers, so 24.75 and 24.750 agree; a missing field means the same as null. */
    private fun normalized(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.filterValues { it !is JsonNull }.mapValues { normalized(it.value) })
        is JsonArray -> JsonArray(element.map(::normalized))
        is JsonPrimitive -> if (element.isString || element.booleanOrNull != null || element is JsonNull) element else JsonPrimitive(element.double)
    }

    /** Equal as JSON, numbers within [tolerance]. */
    private fun assertClose(message: String, expected: JsonElement, actual: JsonElement, tolerance: Double) {
        when {
            expected is JsonPrimitive && !expected.isString && expected !is JsonNull && expected.booleanOrNull == null -> {
                val value = (actual as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull && it.booleanOrNull == null }
                    ?: throw AssertionError("$message: $actual is not a number")
                assertTrue("$message: ${value.double} is not within $tolerance of ${expected.double}", kotlin.math.abs(value.double - expected.double) <= tolerance)
            }
            expected is JsonArray -> {
                val items = actual as? JsonArray
                assertTrue("$message: $actual is not $expected", items != null && items.size == expected.size)
                expected.forEachIndexed { i, item -> assertClose("$message[$i]", item, items!![i], tolerance) }
            }
            expected is JsonObject -> {
                val fields = actual as? JsonObject ?: throw AssertionError("$message: $actual is not an object")
                for (key in expected.keys + fields.keys) assertClose("$message.$key", expected[key] ?: JsonNull, fields[key] ?: JsonNull, tolerance)
            }
            else -> assertEquals(message, expected, actual)
        }
    }

    private fun JsonElement?.double(): Double? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.double

    @Test
    fun `every shared rule file has an Android implementation`() {
        assertTrue("no cases in $dir", files.isNotEmpty())
        for (file in files) {
            val rule = Json.parseToJsonElement(file.readText()).jsonObject.string("rule")
            assertTrue("${file.name}: no Android implementation of $rule", rule in rules)
        }
    }

    @Test
    fun `every shared case holds`() {
        for (file in files) {
            val doc = Json.parseToJsonElement(file.readText()).jsonObject
            val rule = doc.string("rule")!!
            val run = rules[rule] ?: continue
            val cases = doc["cases"]!!.jsonArray + (doc["generated"]?.jsonArray ?: JsonArray(emptyList()))
            for (case in cases.map { it.jsonObject }) {
                val message = "$rule: ${case.string("name")}"
                val expected = case["expected"] ?: JsonNull
                val input = case["input"]!!.jsonObject
                if ((expected as? JsonObject)?.get("throws")?.jsonPrimitive?.booleanOrNull == true) {
                    assertThrows(message, Throwable::class.java) { run(input) }
                    continue
                }
                val tolerance = case["tolerance"].double() ?: doc["tolerance"].double()
                if (tolerance == null) assertEquals(message, normalized(expected), normalized(run(input)))
                else assertClose(message, normalized(expected), normalized(run(input)), tolerance)
            }
        }
    }
}

/** A true or false a case may leave out: missing is false. */
private fun JsonObject.flag(key: String): Boolean = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.boolean ?: false

/** A number a case may leave out or give as null. */
private fun JsonObject.numberOrNull(key: String): Double? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.double
