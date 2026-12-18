import Foundation

/// The files of one pick, or the tracks of one sync, which share one notification (root
/// docs/IMPLEMENTATION.md §4.36). Each request goes with a Part; between begin and end the server is
/// told that more is coming, and at the end that nothing more is, when the last request doesn't
/// say so by itself.
@MainActor
public final class SendBatch {
    public enum Kind: String, Sendable { case upload, sync }

    /// What a request says of its batch: the batch's id, and how many are still to come after it.
    public struct Part: Equatable, Sendable {
        public let batch: String
        public let remaining: Int
    }

    nonisolated private static let beat = Duration.seconds(60)
    nonisolated private static let maxFiles = 100
    nonisolated private static let maxTracks = 5_000

    /// The server knows a batch's end, told or from its last request, so it may have announced it.
    public nonisolated static let ended = Notification.Name("SendBatch.ended")

    public let id = UUID().uuidString.lowercased()
    private let kind: Kind
    /// `POST /v2/uploads/batch`. Failing, it is let go: the server stops waiting by itself after
    /// 3 minutes.
    private let tell: @Sendable (_ batch: String, _ done: Bool) async -> Void
    /// The session's token: a batch whose session ended or changed tells nothing more.
    private let session: @Sendable () -> String?
    private var owner: String?
    private var beating: Task<Void, Never>?
    private var asked = false
    private var status: Int?
    private var remaining = 0

    public init(_ kind: Kind, session: @escaping @Sendable () -> String? = { nil }, tell: @escaping @Sendable (String, Bool) async -> Void) {
        self.kind = kind
        self.session = session
        self.tell = tell
    }

    public convenience init(_ kind: Kind, api: APIClient) {
        self.init(kind, session: { api.sessionToken }, tell: { batch, done in
            guard (try? await api.tellBatch(batch, done: done)) != nil, done else { return }
            await MainActor.run { NotificationCenter.default.post(name: Self.ended, object: nil) }
        })
    }

    /// The next request's part; its answered follows, or none came.
    public func part(remaining: Int) -> Part {
        if !asked { owner = session() }
        asked = true
        status = nil
        self.remaining = min(max(remaining, 0), kind == .sync ? Self.maxTracks : Self.maxFiles)
        return Part(batch: id, remaining: self.remaining)
    }

    /// The last part's request was answered with status, nil for no answer.
    public func answered(_ status: Int?) { self.status = status }

    /// The last part's request failed: what the server said, if it did.
    public func failed(_ error: Error) {
        if case .http(let status, _, _) = error as? APIError { answered(status) } else { answered(nil) }
    }

    public func begin() {
        guard beating == nil else { return }
        beating = Task { [weak self, id, tell] in
            while true {
                try? await Task.sleep(for: Self.beat)
                guard !Task.isCancelled, let self else { return }
                if self.asked { await tell(id, false) }
            }
        }
    }

    /// No request of it follows. The end is told from a task of its own, so it is even when what
    /// sent the batch was cancelled.
    public func end() {
        beating?.cancel()
        beating = nil
        // Signed out meanwhile: there is no account left to tell for.
        guard asked, session() == owner else { return }
        guard Self.done(kind, status: status, remaining: remaining) else {
            NotificationCenter.default.post(name: Self.ended, object: self)
            return
        }
        Task { [id, tell] in await tell(id, true) }
    }

    /// What sent it signed out: nothing is told for it.
    public func drop() {
        beating?.cancel()
        beating = nil
        asked = false
    }

    /// Whether the batch's end has to be told, from its last request: the status it was answered
    /// with, nil for no answer, and the remaining it declared (testdata/client-rules/batch-done.json).
    nonisolated public static func done(_ kind: Kind, status: Int?, remaining: Int) -> Bool {
        let recorded = kind == .upload ? status == 200 || status == 202 || status == 422 : status == 200
        return !recorded || remaining > 0
    }
}
