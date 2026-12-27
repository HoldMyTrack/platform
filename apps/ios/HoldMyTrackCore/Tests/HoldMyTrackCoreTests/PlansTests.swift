import Foundation
import Testing

@testable import HoldMyTrackCore

/// Plans (apps/docs/SPEC.md FR-2.15) beside what testdata/client-rules covers.
struct PlansTests {
    private let plan = Plan(id: "a", name: "Appia Antica ride", trackType: "cycling", distanceMeters: 24_600.5,
                            route: [[[1, 2], [3, 4]], [[5, 6], [7, 8]]])

    @Test func aPlanIsALinePerStretchThenItsFinishAndItsStart() {
        let features = PlanLines.features([plan])["features"]?.array ?? []
        #expect(features.map { $0["properties"]?["end"]?.string } == [nil, "finish", "start"])
        #expect(features.allSatisfy { $0["properties"]?["id"]?.string == "a" })
        #expect(features[0]["geometry"]?["coordinates"]?.array?.count == 2)
        #expect(features[1]["geometry"]?["coordinates"] == .array([.number(7), .number(8)]))
        #expect(features[2]["geometry"]?["coordinates"] == .array([.number(1), .number(2)]))
        #expect(PlanLines.features([Plan(id: "b", name: "", trackType: "", distanceMeters: 0, route: [])])["features"]?.array == [])
    }

    @Test func appleMapsTakesStopsFrom184AndTheTwoEndsBefore() {
        let points = [[12.5, 41.9], [12.55, 41.8], [12.6, 41.7]]
        #expect(PlanRules.appleURL(points, mode: "bicycling", stops: true)
            == "https://maps.apple.com/directions?source=41.900000,12.500000&waypoint=41.800000,12.550000&destination=41.700000,12.600000&mode=cycling")
        #expect(PlanRules.appleURL(points, mode: nil, stops: true)?.contains("mode=") == false)
        #expect(PlanRules.appleURL(points, mode: "walking", stops: false) == "https://maps.apple.com/?saddr=41.900000,12.500000&daddr=41.700000,12.600000&dirflg=w")
        #expect(PlanRules.appleURL(points, mode: "bicycling", stops: false)?.contains("dirflg") == false)
        #expect(PlanRules.appleURL([[12.5, 41.9]], mode: nil, stops: true) == nil)
    }

    @Test func appleMapsTakesItsOlderLinkToTheStartBefore184() {
        #expect(PlanRules.startAppleURL([[[12.5, 41.9], [12.6, 41.7]]], unified: false) == "https://maps.apple.com/?daddr=41.900000,12.500000")
        #expect(PlanRules.startAppleURL([], unified: false) == nil)
    }

    @Test func theStoreKeepsPlansAndThePinForItsAccountAlone() throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = PlanStore(url: dir.appending(path: "plans.json"))
        #expect(store.read(account: "me") == nil)
        let kept = PlanStore.Kept(plans: [plan], pinned: "a")
        store.write(kept, account: "me")
        #expect(store.read(account: "me") == kept)
        #expect(store.read(account: "you") == nil)
        store.clear()
        #expect(store.read(account: "me") == nil)
    }

    @Test func plansLeaveTheExportAndTheRouteEditor() {
        var live = MapState()
        live.geojson[PlanLines.group] = PlanLines.features([plan])
        let image = ExportStyle.state(live)
        #expect(image.hiddenGroups.contains(PlanLines.group))
        #expect(image.geojson[PlanLines.group] == nil)
        #expect(TabMode.hiddenGroups(editingRoute: true).contains(PlanLines.group))
        #expect(!TabMode.hiddenGroups().contains(PlanLines.group))
    }

    @Test func leavingPlansReturnsToWhereItWasOpened() {
        #expect(PlanRules.back(fromMap: true) == .map)
        #expect(PlanRules.back(fromMap: false) == .you)
    }

    @Test func tracksKeepTheirUsualLookOnPlansAlone() {
        #expect(PanelTab.allCases.filter { !MapChrome.tracksBold($0) } == [.plans])
        #expect(PanelTab.allCases.filter { MapChrome.photosFocus($0, focused: "a") == nil } == [.plans])
    }
}
