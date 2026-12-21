import Foundation
import Testing

@testable import HoldMyTrackCore

/// The map's place search (apps/docs/SPEC.md FR-2.14), what the app decides of it beyond the
/// shared rules (ClientRulesTests).
struct PlaceSearchTests {
    private let berea = Place(name: "Berea", detail: "Ohio, United States", lat: 41.366, lon: -81.854, bbox: [-81.9, 41.3, -81.8, 41.4])

    @Test func theViewGoesAsWestSouthEastNorth() {
        #expect(PlaceSearch.viewParam(west: 12.48, south: 41.88, east: 12.5, north: 41.9) == "12.4800,41.8800,12.5000,41.9000")
    }

    @Test func anAnswerShowsOnlyWhileTheFieldSaysWhatItAskedForSpaceAside() {
        let answer = PlaceSearchAnswer(q: "Berea", state: .done(places: [berea], outlines: false))
        #expect(PlaceSearch.current(answer, text: " Berea ") == answer)
        #expect(PlaceSearch.current(answer, text: "Bere") == nil)
        #expect(PlaceSearch.current(nil, text: "Berea") == nil)
    }

    @Test func voiceOverHearsTheSearchNoneOrHowManyAndAFailureIsItsOwnLine() {
        #expect(PlaceSearch.announcement(.init(q: "x", state: .loading)) == .searching)
        #expect(PlaceSearch.announcement(.init(q: "x", state: .done(places: [], outlines: true))) == PlaceSearch.Announcement.none)
        #expect(PlaceSearch.announcement(.init(q: "x", state: .done(places: [berea, berea], outlines: false))) == .found(2))
        #expect(PlaceSearch.announcement(.init(q: "x", state: .failed("down"))) == nil)
    }

    @Test func thePinIsThePlacesPointOrNothing() {
        #expect(PlaceSearch.pinFeatures(berea)["features"]?.array?.first?["geometry"]?["coordinates"] == .array([.number(-81.854), .number(41.366)]))
        #expect(PlaceSearch.pinFeatures(nil)["features"] == .array([]))
    }

    @Test func thePinsColorsAreTheServersLayersDocuments() throws {
        let url = Contract().root.appending(path: "services/server/internal/mapstyle/layers/light.json")
        let json = try #require(JSONValue.parse(try Data(contentsOf: url)))
        let document = try #require(LayersDocument(json))
        let colors = try #require(PlaceSearch.pinColors(document))
        #expect(colors.fill.hasPrefix("#") && colors.ring.hasPrefix("#"))
    }
}
