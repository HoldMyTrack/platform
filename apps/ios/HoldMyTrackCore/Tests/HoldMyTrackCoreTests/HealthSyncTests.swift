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

    @Test func aPauseAddsNoDistanceForTheGapBetweenItsStretches() throws {
        let start = now.addingTimeInterval(-86_400)
        let first = route(10, from: start)
        // Resumed 2 km on: the jump between the two stretches isn't ridden.
        let second = route(10, from: start.addingTimeInterval(600), lat: 52.02)
        let joined = try #require(row(days: 1, routes: [first, second]))
        let apart = 2 * 9 * 11.1
        #expect(abs(joined.meters - apart) < 5, "\(joined.meters)")
        #expect(joined.stretches.count == 2, "each route drawn on its own")
    }

    @Test func aPauseEventStartsAStretchInOneRoute() throws {
        let start = now.addingTimeInterval(-86_400)
        // One route of 20 fixes 5 s apart, paused from fix 9 to fix 10.
        let points = HealthSync.stretched(routes: [route(20, from: start)],
                                          pauses: [(start.addingTimeInterval(46), start.addingTimeInterval(49))])
        #expect(Stretches.starts(points) == [0, 10])
        #expect(abs(Stretches.meters(points) - 18 * 11.1) < 5)
    }

    @Test func pausesRunFromEachPauseToTheResumeAfterIt() {
        let t = { (s: Double) in self.now.addingTimeInterval(s) }
        let pauses = HealthSync.pauses([(.pause, t(10)), (.resume, t(20)), (.motionPaused, t(30)), (.marker, t(35)), (.motionResumed, t(40)), (.pause, t(50))], end: t(60))
        #expect(pauses.map { [$0.start, $0.end] } == [[t(10), t(20)], [t(30), t(40)], [t(50), t(60)]])
    }

    @Test func syncsLineSaysWhereAppleHealthStands() {
        let at = now
        #expect(HealthSync.line(.off, state: .idle, checkedAt: at) == .off)
        #expect(HealthSync.line(.unavailable, state: .reading, checkedAt: nil) == .unavailable)
        #expect(HealthSync.line(.notAsked, state: .idle, checkedAt: nil) == .setup)
        #expect(HealthSync.line(.asked, state: .reading, checkedAt: at) == .reading)
        #expect(HealthSync.line(.asked, state: .failed("locked"), checkedAt: at) == .failed("locked"))
        #expect(HealthSync.line(.asked, state: .idle, checkedAt: at) == .read(at))
        #expect(HealthSync.line(.asked, state: .idle, checkedAt: nil) == .notRead)
        #expect(HealthSync.line(.off, block: .demo, state: .idle, checkedAt: nil) == .blocked(.demo))
        #expect(HealthSync.line(.asked, block: .unverified, state: .idle, checkedAt: at) == .blocked(.unverified))
    }

    @Test func whereToLookOnlyWhenAReadFoundNoWorkoutWithARoute() {
        let empty = HealthRead(checkedAt: now, workouts: [], found: 0)
        let allSynced = HealthRead(checkedAt: now, workouts: [], found: 12)
        #expect(HealthSync.saysWhereToLook(readable: true, read: empty))
        #expect(!HealthSync.saysWhereToLook(readable: true, read: allSynced), "all on the account: access is fine")
        #expect(!HealthSync.saysWhereToLook(readable: true, read: nil), "not read yet")
        #expect(!HealthSync.saysWhereToLook(readable: false, read: empty))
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
        let read = HealthRead(checkedAt: now, workouts: [try #require(row(days: 1))], found: 3)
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
