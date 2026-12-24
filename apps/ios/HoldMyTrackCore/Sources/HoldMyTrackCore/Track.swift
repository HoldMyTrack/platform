import Foundation

/// A track as the Tracks panel lists it (root docs/SPEC.md FR-5.1).
public struct Track: Equatable, Sendable {
    public let id: String
    /// Its start on the clock where it was recorded, "1965-07-04T00:00:00", shown as it is (root
    /// docs/IMPLEMENTATION.md §4.30).
    public let startedLocal: String
    /// The zone its points' and photos' times are shown in (TrackZone).
    public let timezone: String
    public let trackType: String
    public let name: String?
    public let distanceMeters: Double?
    public let movingSeconds: Int?
    public let description: String?
    /// `[west, south, east, north]`; a Private track's is its location's circle's, nil while it is listed under none.
    public let bbox: [Double]?
    public let pending: Bool
    public let isPrivate: Bool
    public let trips: [TripRef]
    /// Why its track can't be edited, or nil when it can: the server's code (EditAvailability).
    public let routeEdit: String?
    /// Why photos can't be added to it, or nil when they can.
    public let photosBlock: String?

    public init(
        id: String, startedLocal: String, timezone: String = "", trackType: String, name: String? = nil,
        distanceMeters: Double? = nil, movingSeconds: Int? = nil, description: String? = nil, bbox: [Double]? = nil,
        pending: Bool = false, isPrivate: Bool = false, trips: [TripRef] = [], routeEdit: String? = nil, photosBlock: String? = nil
    ) {
        self.id = id
        self.startedLocal = startedLocal
        self.timezone = timezone
        self.trackType = trackType
        self.name = name
        self.distanceMeters = distanceMeters
        self.movingSeconds = movingSeconds
        self.description = description
        self.bbox = bbox
        self.pending = pending
        self.isPrivate = isPrivate
        self.trips = trips
        self.routeEdit = routeEdit
        self.photosBlock = photosBlock
    }

    init(_ json: TrackRowJSON) {
        self.init(
            id: json.id, startedLocal: json.startedLocal, timezone: json.timezone, trackType: json.trackType, name: json.name,
            distanceMeters: json.distanceMeters, movingSeconds: json.movingSeconds, description: json.description,
            bbox: json.bbox?.count == 4 ? json.bbox : nil, pending: json.pending, isPrivate: json.private,
            trips: json.trips.map { TripRef(id: $0.id, name: $0.name) }, routeEdit: json.routeEdit, photosBlock: json.photos
        )
    }

    /// An area list's row: what the Edit window needs besides, it reads in full (APIClient.track).
    init(_ json: AreaTrackRowJSON) {
        self.init(
            id: json.id, startedLocal: json.startedLocal, timezone: json.timezone, trackType: json.trackType, name: json.name,
            distanceMeters: json.distanceMeters, movingSeconds: json.movingSeconds,
            bbox: json.bbox?.count == 4 ? json.bbox : nil, pending: json.pending, isPrivate: json.private,
            trips: json.trips.map { TripRef(id: $0.id, name: $0.name) }
        )
    }

    /// What the panel's rules read of it.
    public var summary: TrackSummary {
        TrackSummary(id: id, trackType: trackType, distanceMeters: distanceMeters, isPrivate: isPrivate, isPending: pending)
    }

    /// Its local day where it was recorded, "2026-11-21": the day the Tracks tab opens it on.
    public var day: String { String(startedLocal.prefix(10)) }

    /// The name, when it has one that isn't blank.
    public var title: String? {
        guard let name = name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return name
    }
}

/// A Trip a track is in, as its row's badge names it.
public struct TripRef: Equatable, Sendable {
    public let id: String
    public let name: String

    public init(id: String, name: String) {
        self.id = id
        self.name = name
    }
}

/// A count, a distance and a moving time: a Trip's, or one type's share of it.
public struct TripTotals: Equatable, Sendable {
    /// Empty for the whole Trip.
    public let trackType: String
    public let count: Int
    public let distanceMeters: Double
    public let movingSeconds: Int
}

/// A Trip (root docs/SPEC.md FR-13): a named set of tracks, whatever their dates.
public struct Trip: Equatable, Sendable {
    public let id: String
    public let name: String
    public let description: String
    /// Who sent it, for a copy accepted from someone else (FR-13.7).
    public let from: String?
    public let trackIDs: [String]
    public let stats: TripTotals
    public let byType: [TripTotals]

    init(_ json: TripJSON) {
        id = json.id
        name = json.name
        description = json.description ?? ""
        from = json.from
        trackIDs = json.trackIDs
        stats = TripTotals(trackType: "", count: json.stats.count, distanceMeters: json.stats.distanceMeters, movingSeconds: json.stats.movingSeconds)
        byType = json.stats.byType.map {
            TripTotals(trackType: $0.trackType, count: $0.count, distanceMeters: $0.distanceMeters, movingSeconds: $0.movingSeconds)
        }
    }

    /// The type labels the Trip's numbers carry, for TrackTypeCatalog.
    static func labels(_ json: TripJSON) -> [String: TrackTypeInfo] {
        Dictionary(json.stats.byType.compactMap { t in t.label.flatMap { $0.isEmpty ? nil : (t.trackType, TrackTypeInfo(kind: nil, label: $0)) } },
                   uniquingKeysWith: { a, _ in a })
    }
}

/// A copy of a Trip someone sent, waiting to be accepted or declined (FR-13.7).
public struct TripSend: Equatable, Sendable {
    public let id: String
    public let tripName: String
    public let from: String
    public let trackCount: Int
}

/// An accepted copy still arriving.
public struct TripCopying: Equatable, Sendable {
    public let tripName: String
    public let from: String
}

public struct TripInbox: Equatable, Sendable {
    public let sends: [TripSend]
    public let copying: [TripCopying]
}

/// What the server says about one track type; either part may be missing.
public struct TrackTypeInfo: Equatable, Sendable {
    public let kind: TrackKind?
    public let label: String?

    public init(kind: TrackKind?, label: String?) {
        self.kind = kind
        self.label = label
    }

    init(_ json: TrackTypeJSON) {
        self.init(kind: TrackKind(wire: json.kind), label: json.label.isEmpty ? nil : json.label)
    }
}

/// What kind of moving a track type is, as the server says (root docs/SPEC.md FR-5.1): its icon.
public enum TrackKind: String, Equatable, Sendable, CaseIterable {
    /// Walking, hiking, running.
    case foot
    /// Cycling, skating.
    case wheels
    /// Driving, motorcycling.
    case motor
    case solowheel
    case eScooter = "e_scooter"
    /// Everything else, and a kind from a newer server.
    case other

    public init(wire: String) {
        self = TrackKind(rawValue: wire) ?? .other
    }
}

/// The toolbar's Info (root docs/SPEC.md FR-5.8): its lines in order, and the note under them, "" for none.
public struct TrackInfo: Equatable, Sendable {
    public struct Line: Equatable, Sendable {
        public let label: String
        public let value: String
    }

    public let lines: [Line]
    public let note: String
}
