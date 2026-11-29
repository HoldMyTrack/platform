import Foundation
import HealthKit
import Testing

import HoldMyTrackCore

/// Apple Health's rows on the Sync tab (apps/ios/docs/ROADMAP.md 7c.2).
struct HealthSyncTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func route(_ count: Int, from start: Date, lat: Double = 52.0) -> [RecordedPoint] {
        (0..<count).map { RecordedPoint(lat: lat + Double($0) * 0.0001, lon: 4.9, ele: nil, time: start.addingTimeInterval(Double($0) * 5)) }
    }

    private func row(days: Double, routes: [[RecordedPoint]]? = nil, type: HKWorkoutActivityType = .walking) -> RecordedTrack? {
        let start = now.addingTimeInterval(-days * 86_400)
        return HealthSync.row(id: "w\(days)", type: type, start: start, end: start.addingTimeInterval(1800), duration: 1800,
                              routes: routes ?? [route(100, from: start)], now: now)
    }

    @Test func aWorkoutInTheWindowWithARouteIsARow() throws {
        let track = try #require(row(days: 2))
        #expect(track.source == "healthkit")
        #expect(!track.isRecording)
        #expect(track.type == "walking")
        #expect(track.pointCount == 100)
        #expect(track.points.count < 100, "kept for drawing only")
        #expect(abs(track.meters - 99 * 11.1) < 20, "the whole route's distance: \(track.meters)")
    }

    @Test func olderThanNinetyDaysIsLeftOut() {
        #expect(row(days: 89) != nil)
        #expect(row(days: 91) == nil)
    }

    @Test func aRouteOfFewerThanTwoPointsOrNoneIsLeftOut() {
        #expect(row(days: 1, routes: []) == nil)
        #expect(row(days: 1, routes: [route(1, from: now.addingTimeInterval(-86_400))]) == nil)
    }

    @Test func routesSplitByAPauseAreJoinedInTimeOrder() throws {
        let start = now.addingTimeInterval(-86_400)
        let first = route(10, from: start)
        let second = route(10, from: start.addingTimeInterval(600), lat: 52.01)
        let track = try #require(row(days: 1, routes: [second, first]))
        #expect(track.pointCount == 20)
        #expect(track.points.first?.time == start)
    }

    @Test func typesLandUnderHealthConnectsAndFITsNames() {
        #expect(HealthSync.typeName(.cycling) == "cycling")
        #expect(HealthSync.typeName(.handCycling) == "cycling")
        #expect(HealthSync.typeName(.downhillSkiing) == "skiing")
        #expect(HealthSync.typeName(.paddleSports) == "paddling")
        #expect(HealthSync.typeName(.americanFootball) == "football_american")
        #expect(HealthSync.typeName(.traditionalStrengthTraining) == "strength_training")
        #expect(HealthSync.typeName(HKWorkoutActivityType(rawValue: 9_999)!) == "unknown")
    }

    @Test func theAccountsTracksAreLeftOutAndOnesBeingAddedAreOnTheirWay() throws {
        let a = try #require(row(days: 1)), b = try #require(row(days: 2)), c = try #require(row(days: 3))
        let waiting = HealthSync.waiting([c, a, b], known: [b.id, c.id], processing: [c.id])
        #expect(waiting.map(\.id) == [a.id, c.id])
        #expect(!waiting[0].sent)
        #expect(waiting[1].sent)
    }

    @Test func openingSyncReadsWhenSwitchedOnNeverReadOrAMinuteOld() {
        #expect(HealthSync.readDue(firstReadPending: true, lastRead: now, now: now))
        #expect(HealthSync.readDue(firstReadPending: false, lastRead: nil, now: now))
        #expect(!HealthSync.readDue(firstReadPending: false, lastRead: now.addingTimeInterval(-59), now: now))
        #expect(HealthSync.readDue(firstReadPending: false, lastRead: now.addingTimeInterval(-60), now: now))
    }

    @Test func aHiddenWorkoutGoneFromTheReadIsForgottenAndRecordingsKept() throws {
        let kept = try #require(row(days: 1))
        let recording = RecordedTrack(id: "rec", startedAt: now, endedAt: now, movingSeconds: 0, meters: 0, type: "walk", points: [])
        #expect(HealthSync.hiddenAfterRead(["gone", kept.id, "rec"], recordings: [recording], read: [kept]) == [kept.id, "rec"])
    }

    @Test func workoutsAreListedBesideRecordingsAndNeverEdited() throws {
        let workout = try #require(row(days: 1))
        let recording = RecordedTrack(id: "rec", startedAt: now, endedAt: now, movingSeconds: 0, meters: 0, type: "walk", points: [])
        let list = SyncList.of([recording], workouts: [workout], hidden: [], showHidden: false, types: [])
        #expect(list.shown.map(\.id) == ["rec", workout.id])
        #expect(list.canEdit(recording))
        #expect(!list.canEdit(workout))
        #expect(list.canSwipe(workout))
    }

    @Test func theLastReadIsKeptPerAccountUntilSwitchedOff() throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = RecordingStore(root: root)
        let read = HealthRead(checkedAt: now, workouts: [try #require(row(days: 1))])
        store.setHealthRead(read, account: "a@example.com")
        #expect(store.healthRead(account: "a@example.com") == read)
        #expect(store.healthRead(account: "b@example.com") == nil)
        store.forgetHealthRead(account: "a@example.com")
        #expect(store.healthRead(account: "a@example.com") == nil)
    }

    @Test func aRecordingWrittenBeforeSourceExistedReadsAsARecording() throws {
        let json = #"{"id":"r","startedAt":"2026-01-01T00:00:00Z","endedAt":"2026-01-01T00:10:00Z","movingSeconds":600,"meters":1,"type":"walk","points":[]}"#
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let track = try decoder.decode(RecordedTrack.self, from: Data(json.utf8))
        #expect(track.isRecording)
        #expect(track.pointCount == 0)
    }
}
