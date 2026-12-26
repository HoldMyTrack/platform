import Foundation
import Testing

import HoldMyTrackCore

/// HealthKit's switch and readiness (apps/ios/docs/ROADMAP.md 7c.1).
struct HealthAccessTests {
    @Test func theBannerShowsOnceAfterTheTourAndNotOnceSwitchedOn() {
        #expect(HealthAccess.introduced(seen: false, available: true, on: false, tourUp: false))
        #expect(!HealthAccess.introduced(seen: true, available: true, on: false, tourUp: false))
        #expect(!HealthAccess.introduced(seen: false, available: false, on: false, tourUp: false))
        #expect(!HealthAccess.introduced(seen: false, available: true, on: true, tourUp: false))
        #expect(!HealthAccess.introduced(seen: false, available: true, on: false, tourUp: true))
    }

    @Test func noHealthOnTheDeviceIsUnavailableWhateverTheSwitch() {
        #expect(HealthAccess.readiness(available: false, on: true, asked: true) == .unavailable)
        #expect(HealthAccess.readiness(available: false, on: false, asked: false) == .unavailable)
    }

    @Test func offReadsNothingEvenOnceAsked() {
        #expect(HealthAccess.readiness(available: true, on: false, asked: true) == .off)
        #expect(!HealthAccess.readable(.off))
    }

    @Test func onAsksFirstThenReads() {
        #expect(HealthAccess.readiness(available: true, on: true, asked: false) == .notAsked)
        #expect(!HealthAccess.readable(.notAsked))
        #expect(HealthAccess.readiness(available: true, on: true, asked: true) == .asked)
        #expect(HealthAccess.readable(.asked))
    }

    @Test func theDemoAndAnUnconfirmedAccountCantSync() {
        #expect(HealthAccess.block(isDemo: true, emailVerified: true) == .demo)
        #expect(HealthAccess.block(isDemo: false, emailVerified: false) == .unverified)
        #expect(HealthAccess.block(isDemo: false, emailVerified: true) == nil)
    }

    @Test func switchingOnAsksForTheFirstReadAndOffForgetsIt() {
        let on = HealthSource().switched(true)
        #expect(on == HealthSource(on: true, firstReadPending: true))
        #expect(on.switched(false) == HealthSource(on: false, firstReadPending: false))
    }

    @Test func theSwitchIsOffAtFirstAndKeptPerAccount() throws {
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = RecordingStore(root: root)
        #expect(store.healthSource(account: "a@example.com") == HealthSource())
        store.setHealthSource(HealthSource(on: true, firstReadPending: true), account: "a@example.com")
        #expect(store.healthSource(account: "a@example.com").on)
        #expect(!store.healthSource(account: "b@example.com").on)
        store.forget(account: "a@example.com")
        #expect(store.healthSource(account: "a@example.com") == HealthSource())
    }
}
