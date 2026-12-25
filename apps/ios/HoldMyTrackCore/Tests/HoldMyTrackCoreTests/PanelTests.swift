import Foundation
import Testing

@testable import HoldMyTrackCore

/// The Tracks panel's decisions that aren't shared rules (those run from
/// testdata/client-rules in ClientRulesTests).
struct PanelTests {
    private func track(_ id: String, _ type: String = "running", name: String? = nil, description: String? = nil) -> Track {
        Track(id: id, startedAt: "2026-10-11T09:39:00Z", trackType: type, name: name, description: description)
    }

    // MARK: Row tile

    @Test func aRowTileChecksUnlessPending() {
        #expect(PanelRules.tile(checks: true, pending: false, checked: false) == .init(enabled: true, interactive: true))
        #expect(PanelRules.tile(checks: true, pending: true, checked: false) == .init(enabled: false, interactive: false))
        #expect(PanelRules.tile(checks: true, pending: true, checked: true) == .init(enabled: true, interactive: true))
    }

    @Test func anOpenTripsRowTileKeepsItsLookAndTakesNoTap() {
        for pending in [false, true] {
            #expect(PanelRules.tile(checks: false, pending: pending, checked: false) == .init(enabled: true, interactive: false))
        }
    }

    // MARK: Toolbar

    @Test func withNoTargetNothingButTheMasterCheckboxApplies() {
        let use = ToolbarRules.actions(targets: 0, anyPending: false, demo: false)
        #expect([use.visibility, use.edit, use.addToTrip, use.info, use.delete, use.focus].allSatisfy { $0 == .noTarget })
    }

    @Test func theDemoAccountLooksButCantChange() {
        let use = ToolbarRules.actions(targets: 2, anyPending: true, demo: true)
        #expect(use.visibility == .ready && use.focus == .ready && use.info == .ready)
        #expect(use.edit == .demo && use.addToTrip == .demo && use.delete == .demo)
    }

    @Test func aPendingTargetBlocksDeleteAlone() {
        let use = ToolbarRules.actions(targets: 3, anyPending: true, demo: false)
        #expect(use.delete == .pending && !use.delete.enabled)
        #expect(use.edit == .ready && use.addToTrip == .ready)
    }

    @Test func theMasterCheckboxReadsTheListedRows() {
        #expect(ToolbarRules.checkAll(listed: 0, checked: 0) == .none)
        #expect(ToolbarRules.checkAll(listed: 3, checked: 1) == .some)
        #expect(ToolbarRules.checkAll(listed: 3, checked: 3) == .all)
    }

    // MARK: Types

    @Test func anUndescribedTypeFallsBackAsTheServerDoes() {
        let catalog = TrackTypeCatalog()
        #expect(catalog.label("open_water_swimming") == "Open Water Swimming")
        #expect(catalog.kind("open_water_swimming") == .other)
    }

    @Test func aMergeKeepsWhatEachPartSaysAndReportsChange() {
        var catalog = TrackTypeCatalog()
        let first = catalog.merge(["running": TrackTypeInfo(kind: .foot, label: "Run")])
        let again = catalog.merge(["running": TrackTypeInfo(kind: nil, label: "Run")])
        #expect(first && !again)
        #expect(catalog.kind("running") == .foot && catalog.label("running") == "Run")
        #expect(catalog.missing(["running", "", "cycling", "cycling"]) == ["cycling"])
    }

    @Test func theCatalogIsReadOnceAndThenOnlyForUnknownTypes() {
        var catalog = TrackTypeCatalog()
        #expect(catalog.toRead([], catalogRead: false) == [])
        #expect(catalog.toRead(["running"], catalogRead: false) == ["running"])
        catalog.merge(["running": TrackTypeInfo(kind: .foot, label: "Run")])
        #expect(catalog.toRead(["running"], catalogRead: true) == nil)
        #expect(catalog.toRead(["running", "kayaking"], catalogRead: true) == ["kayaking"])
    }

    @Test func aKindFromANewerServerIsOther() {
        #expect(TrackKind(wire: "hovercraft") == .other)
        #expect(TrackKind(wire: "e_scooter") == .eScooter)
    }

    // MARK: Edit

    @Test func aGroupOfMixedTypesOpensWithNone() {
        #expect(EditPlan.initialType([track("a"), track("b")]) == "running")
        #expect(EditPlan.initialType([track("a"), track("b", "cycling")]) == "")
    }

    @Test func editRefusesWhatTheServerWould() {
        let one = [track("a")]
        #expect(EditPlan.invalid(group: one, type: " ", name: "", description: "") == .typeRequired)
        #expect(EditPlan.invalid(group: [track("a"), track("b", "cycling")], type: "", name: "", description: "") == nil)
        #expect(EditPlan.invalid(group: one, type: String(repeating: "x", count: 51), name: "", description: "") == .typeTooLong)
        #expect(EditPlan.invalid(group: one, type: "running", name: String(repeating: "x", count: 201), description: "") == .nameTooLong)
        #expect(EditPlan.invalid(group: one, type: "running", name: "", description: String(repeating: "x", count: 2001)) == .descriptionTooLong)
    }

    // MARK: The sheet

    @Test func theSheetsHeightsKeepItsHeadAndOpenToTheTop() {
        let h = SheetRules.heights(container: 800, head: 150)
        #expect(h == [.collapsed: 150, .half: 400, .expanded: 800])
        // Half a landscape phone is too short for the filters and a row.
        #expect(SheetRules.heights(container: 300, head: 45, least: 150)[.half] == 195)
        #expect(SheetRules.heights(container: 800, head: 45, least: 150)[.half] == 400)
        #expect(SheetRules.heights(container: 180, head: 45, least: 150)[.half] == 180)
        let short = SheetRules.heights(container: 300, head: 180)
        #expect(short[.expanded] == 300 && short[.half] == 180)
    }

    @Test func aReleaseSettlesOnTheNearestDetentAndAFlickMovesOn() {
        let h = SheetRules.heights(container: 800, head: 150)
        #expect(SheetRules.resting(height: 380, velocity: 0, heights: h) == .half)
        #expect(SheetRules.resting(height: 380, velocity: 1600, heights: h) == .expanded)
        #expect(SheetRules.resting(height: 380, velocity: -1400, heights: h) == .collapsed)
        #expect(SheetRules.toggled(.collapsed) == .half && SheetRules.toggled(.expanded) == .collapsed)
    }

    @Test func aRowTapBringsAnOpenSheetDownToHalfAndLeavesTheRest() {
        #expect(SheetRules.afterRowTap(.expanded) == .half)
        #expect(SheetRules.afterRowTap(.half) == .half)
        #expect(SheetRules.afterRowTap(.collapsed) == .collapsed)
    }

    // MARK: A tap on the map

    @Test func aTapPicksTheTopmostListedTrack() {
        #expect(TrackTap.pick([nil, "gone", "b", "a"], listed: ["a", "b"]) == "b")
        #expect(TrackTap.pick(["gone"], listed: ["a"]) == nil)
    }

    @Test func aTapAsksTheTracksLines() throws {
        let json = try #require(JSONValue.parse(Data(#"""
        {"views": {}, "groups": [
          {"id": "tracks", "layers": [{"id": "tracks-line", "type": "line"}, {"id": "tracks-arrows", "type": "symbol"}]},
          {"id": "route-bands", "layers": [{"id": "route-bands-line", "type": "line"}]}
        ]}
        """#.utf8)))
        let document = try #require(LayersDocument(json))
        #expect(TrackTap.layerIDs(document) == ["tracks-line"])
    }
}
/// The You tab's decisions over plain values.
struct AccountTests {
    @Test func anUploadsAnswerSaysWhetherItWent() {
        #expect(APIClient.uploadOutcome(status: 202, body: Data(#"{"status":"enqueued","external_id":"abc","filename":"a.gpx"}"#.utf8)) == .sent("abc"))
        #expect(APIClient.uploadOutcome(status: 200, body: Data(#"{"status":"already_processed","external_id":"abc","filename":"a.gpx"}"#.utf8)) == .already)
        #expect(APIClient.uploadOutcome(status: 200, body: Data(#"{"status":"already_processed"}"#.utf8)) == .already, "an answer without its ids")
        #expect(APIClient.uploadOutcome(status: 202, body: Data(#"{"status":"enqueued"}"#.utf8)) == .sent(""))
        #expect(APIClient.uploadOutcome(status: 413, body: Data(#"{"error":"too_large","message":"Too big."}"#.utf8)) == .refused("Too big."))
        #expect(APIClient.uploadOutcome(status: 500, body: Data()) == .refused(""))
    }

    @Test func anUploadWithNoAnswerWasntSent() {
        #expect(APIClient.uploadOutcome(error: URLError(.cancelled), status: 0, body: Data()) == .unreachable)
        #expect(APIClient.uploadOutcome(error: URLError(.timedOut), status: 0, body: Data()) == .unreachable)
    }

    @Test func onlyAnEndedSessionsTasksAreItsOwn() {
        let ended: Set<String> = ["old"]
        #expect(UploadTasks.ofEndedSession("Bearer old", ended: ended))
        #expect(!UploadTasks.ofEndedSession("Bearer new", ended: ended))
        #expect(!UploadTasks.ofEndedSession(nil, ended: ended))
        #expect(!UploadTasks.ofEndedSession("old", ended: ended))
    }

    @Test func onlyTheInboxsCopiesAreTheAppsToDelete() {
        let inbox = URL(fileURLWithPath: "/app/Documents/Inbox")
        #expect(UploadTasks.isInboxCopy(URL(fileURLWithPath: "/app/Documents/Inbox/walk.gpx"), inbox: inbox))
        #expect(!UploadTasks.isInboxCopy(URL(fileURLWithPath: "/app/Documents/Inbox2/walk.gpx"), inbox: inbox))
        #expect(!UploadTasks.isInboxCopy(URL(fileURLWithPath: "/tmp/walk.gpx"), inbox: inbox))
    }

    @Test func filesFromAnotherAppAreListedOnceUntilTaken() {
        var shared = SharedFiles()
        let a = URL(fileURLWithPath: "/Inbox/a.gpx"), b = URL(fileURLWithPath: "/Inbox/b.fit")
        shared.add([a])
        shared.add([b, a])
        #expect(shared.names == ["a.gpx", "b.fit"])
        #expect(shared.take() == [a, b])
        #expect(shared.urls.isEmpty)
    }

    @Test func theMultipartBodyHoldsTheFileUnderItsName() throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = dir.appending(path: "in.gpx"), out = dir.appending(path: "body")
        try Data("<gpx/>".utf8).write(to: file)
        try UploadBody.write(file: file, name: "My \"walk\".gpx", part: SendBatch.Part(batch: "p1", remaining: 2), boundary: "B", to: out)
        let text = String(decoding: try Data(contentsOf: out), as: UTF8.self)
        #expect(text == "--B\r\nContent-Disposition: form-data; name=\"batch\"\r\n\r\np1\r\n"
            + "--B\r\nContent-Disposition: form-data; name=\"remaining\"\r\n\r\n2\r\n"
            + "--B\r\nContent-Disposition: form-data; name=\"file\"; filename=\"My 'walk'.gpx\"\r\nContent-Type: application/octet-stream\r\n\r\n<gpx/>\r\n--B--\r\n")
    }
}

/// Trips is Normal mode's; the Tracks tab keeps its own pick.
struct TourCheckedTests {
    @Test func theTourChecksItsRowsAgainOnlyWhereTheyAreStillListed() {
        var panel = PanelState()
        panel.setTracks(["a", "b", "c"].map { TrackSummary(id: $0, trackType: "walking", distanceMeters: 1000, isPrivate: false) })
        panel.restoreChecked(["a", "c", "gone"])
        #expect(panel.checked == ["a", "c"])
    }
}

/// The map under Library leaves the Tracks tab's filters out, not Hidden or Pending.
struct MapHiddenTests {
    @Test func unfilteredTheMapKeepsWhatTypeAndDistanceTakeOut() {
        var panel = PanelState()
        panel.setTracks([
            TrackSummary(id: "a", trackType: "walking", distanceMeters: 1200, isPrivate: false),
            TrackSummary(id: "b", trackType: "running", distanceMeters: 10400, isPrivate: false),
            TrackSummary(id: "c", trackType: "cycling", distanceMeters: 21000, isPrivate: false),
            TrackSummary(id: "d", trackType: "walking", distanceMeters: 1000, isPrivate: false, isPending: true),
        ])
        panel.toggleType("running")
        panel.distanceFilter = DistanceRange(min: 0, max: 15000)
        panel.focus("a")
        panel.toggleTargetVisibility()
        #expect(panel.mapHidden(filtered: true) == ["a", "b", "c", "d"])
        #expect(panel.mapHidden(filtered: false) == ["a", "d"])
        #expect(panel.mapHidden == panel.mapHidden(filtered: true))
    }
}

struct TabModeTests {
    @Test func tripsShowNormalWithNoToggleAndTheTracksTabGetsItsPickBack() {
        #expect(TabMode.shown(picked: .fog, onTracksTab: false) == .normal)
        #expect(!MapChrome.modeBarShown(editOpen: false, onTracksTab: false))
        #expect(TabMode.shown(picked: .fog, onTracksTab: true) == .fog)
        #expect(MapChrome.modeBarShown(editOpen: false, onTracksTab: true))
    }
}
