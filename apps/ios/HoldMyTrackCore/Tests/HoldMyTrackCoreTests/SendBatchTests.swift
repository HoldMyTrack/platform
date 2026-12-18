import Foundation
import Testing

@testable import HoldMyTrackCore

/// What a batch tells the server of itself besides its requests.
@MainActor
struct SendBatchTests {
    private actor Told {
        var done: [Bool] = []
        func add(_ value: Bool) { done.append(value) }
    }

    private let told = Told()
    private var batch: SendBatch { SendBatch(.sync) { [told] _, done in await told.add(done) } }

    /// The end is told from a task of its own.
    private func ended() async -> [Bool] {
        try? await Task.sleep(for: .milliseconds(50))
        return await told.done
    }

    @Test func aBatchWhoseLastRequestWasTheLastTellsNothing() async {
        let batch = batch
        batch.begin()
        #expect(batch.part(remaining: 1) == SendBatch.Part(batch: batch.id, remaining: 1))
        batch.answered(200)
        _ = batch.part(remaining: 0)
        batch.answered(200)
        batch.end()
        #expect(await ended() == [])
    }

    @Test func aBatchTheServerKnowsEndedIsHeardAtOnce() async {
        let batch = batch
        await confirmation { heard in
            let observer = NotificationCenter.default.addObserver(forName: SendBatch.ended, object: batch, queue: nil) { _ in heard() }
            batch.begin()
            _ = batch.part(remaining: 0)
            batch.answered(200)
            batch.end()
            NotificationCenter.default.removeObserver(observer)
        }
    }

    @Test func aBatchWhoseSessionEndedOrChangedTellsNothing() async {
        final class Token: @unchecked Sendable { var value: String? = "a" }
        for next in [nil, "b"] as [String?] {
            let token = Token()
            let batch = SendBatch(.upload, session: { token.value }, tell: { [told] _, done in await told.add(done) })
            batch.begin()
            _ = batch.part(remaining: 3)
            batch.answered(202)
            token.value = next
            batch.end()
        }
        #expect(await ended() == [])
    }

    /// A background session may send a pick's files in any order: of several, none says it's the last.
    @Test func aPickOfSeveralLeavesItsEndToBeTold() {
        #expect(UploadPlan.remaining(after: 0, of: 1) == 0)
        #expect((0..<3).map { UploadPlan.remaining(after: $0, of: 3) } == [2, 1, 1])
        #expect(SendBatch.done(.upload, status: 202, remaining: UploadPlan.remaining(after: 2, of: 3)))
    }

    @Test func aBatchCutShortSaysNothingMoreComes() async {
        let batch = batch
        batch.begin()
        _ = batch.part(remaining: 2)
        batch.failed(APIError.unreachable)
        batch.end()
        #expect(await ended() == [true])
    }

    @Test func aBatchThatAskedNothingOrSignedOutTellsNothing() async {
        let idle = batch
        idle.begin()
        idle.end()
        let dropped = batch
        dropped.begin()
        _ = dropped.part(remaining: 2)
        dropped.drop()
        dropped.end()
        #expect(await ended() == [])
    }
}
