/// The sheet's tabs. Library and Sync share the tab bar's Library, Sync opening from Library's +;
/// Plans opens from You.
public enum PanelTab: String, Sendable, CaseIterable { case tracks, trips, library, sync, plans }

/// What the controls over the map show, beside the modes (apps/docs/SPEC.md FR-2.2).
public enum MapChrome {
    /// A rail button with a menu of picks under a show-or-hide switch, Layers or Places: filled
    /// while picks show, a badge counting them, greyed while the switch hides them, and the
    /// switch disabled with nothing picked. Android's `RailLook`.
    public struct RailLook: Equatable, Sendable {
        public let count: Int
        public let filled: Bool
        public let badge: Bool
        public let greyed: Bool
        public let switchEnabled: Bool

        public static func of(picked: Int, shown: Bool) -> RailLook {
            RailLook(count: picked, filled: shown && picked > 0, badge: picked > 0, greyed: !shown, switchEnabled: picked > 0)
        }
    }

    /// The empty notice tells a real account with nothing on the map how to add something, until
    /// this phone closes it for the account. The demo account has history and adds nothing.
    public static func emptyNoticeShown(empty: Bool, demo: Bool, closed: Bool) -> Bool {
        empty && !demo && !closed
    }

    /// Whether the map draws the routes through the Tracks tab's filters: not on Library, its Sync
    /// or Plans, where it shows every track (testdata/client-rules/map-tracks-filters.json).
    public static func tracksFiltersApply(_ tab: PanelTab) -> Bool { tab == .tracks || tab == .trips }

    /// Whether a tap on the map focuses or checks tracks, and clears the focus off them: not on
    /// Library, where it would change the Tracks tab's unseen, nor on Sync or Plans, whose taps
    /// pick recordings and plans (testdata/client-rules/map-tap-focuses-track.json).
    public static func tapFocusesTrack(_ tab: PanelTab) -> Bool { tab == .tracks || tab == .trips }

    /// Whether the map draws the focused and checked tracks bold, and the focused one's pace bands:
    /// not on Plans, where the tracks keep their usual look under the plans.
    public static func tracksBold(_ tab: PanelTab) -> Bool { tab != .plans }

    /// The track whose photos the map shows, of the Focused one: none on Plans, where no track is
    /// Focused.
    public static func photosFocus(_ tab: PanelTab, focused: String?) -> String? { tracksBold(tab) ? focused : nil }

    /// Whether the empty and capped notices show: they step aside on Library, Sync and Plans, whose
    /// lists aren't the area's; failures stay up.
    public static func areaNoticesShown(_ tab: PanelTab) -> Bool { tab == .tracks || tab == .trips }

    /// The Layers button: Roads and each path picked; places have their own button.
    public static func layers(_ state: MapState) -> RailLook {
        let picked = (state.roads ? 1 : 0) + state.toggles.filter { $0.key != Spots.group && $0.value }.count
        return .of(picked: picked, shown: state.showLayers)
    }

    /// The mode toggle: the Tracks tab's, hidden while editing.
    public static func modeBarShown(editOpen: Bool, onTracksTab: Bool) -> Bool {
        onTracksTab && !editOpen
    }

    /// The sheet: Normal mode's, hidden while the Edit window or the Private location editor is
    /// open, so the map above the Edit sheet stays clear.
    public static func sheetShown(normal: Bool, editing: Bool) -> Bool { normal && !editing }

    /// A flight a list or Dates asked for, taken unless the camera follows a recording
    /// (FollowRules.follows), whose next fix would pan straight back. The caller consumes the ask
    /// either way, so Stop doesn't fly to it later.
    public static func flies(asked: Bool, following: Bool) -> Bool { asked && !following }

    /// The list follows a settled camera unless the app moved it (a focused row, a Trip) or it
    /// follows a recording, moving with every fix.
    public static func listFollows(appFlight: Bool, following: Bool) -> Bool { !appFlight && !following }

    /// The rail, hidden while an editor has the map.
    public static func railShown(editing: Bool) -> Bool { !editing }

    /// The tab bar and the record button, gone while the Edit window, the Private location editor
    /// or the image export has the screen: a tab or a recording would start under it.
    public static func bottomBarShown(editOpen: Bool, privacyEditing: Bool, exportOpen: Bool) -> Bool {
        !editOpen && !privacyEditing && !exportOpen
    }

    /// Whether a tap on tapped's button while current is on opens Fog's level menu: a tap on Fog
    /// while it's on.
    public static func fogMenuOnTap(tapped: MapMode, current: MapMode) -> Bool { tapped == .fog && current == .fog }

    /// The Places button: each category picked.
    public static func places(_ state: MapState, picked: Int) -> RailLook {
        .of(picked: picked, shown: state.showPlaces)
    }

    /// Where the base map's credit sits (root docs/IMPLEMENTATION.md §5.6): above the collapsed
    /// sheet while the sheet shows, whatever its detent (apps/docs/SPEC.md FR-2.4), else at
    /// the bottom; the mark at the start and the credit's button after it. Offsets are from the
    /// safe area's bottom and start.
    public struct CreditPlace: Equatable, Sendable {
        public let logoX: Double
        public let buttonX: Double
        public let lift: Double
    }

    public static func credit(sheetShown: Bool, collapsedSheet: Double, logoWidth: Double, gap: Double, space: Double) -> CreditPlace {
        CreditPlace(logoX: gap, buttonX: gap + logoWidth + space, lift: (sheetShown ? collapsedSheet : 0) + gap)
    }

    /// What came back when the map's documents didn't, for the small print under "The map couldn't
    /// load.": the app words each kind in the user's language, as Android shows its origin and
    /// MapLibre's error.
    public enum LoadFailure: Equatable, Sendable {
        case status(Int, message: String?)
        case noAnswer
        case unreadable
    }

    public static func loadFailure(_ error: APIError) -> LoadFailure {
        switch error {
        case .http(let status, _, let message): .status(status, message: message.flatMap { $0.isEmpty ? nil : $0 })
        case .outdated: .status(426, message: nil)
        case .unreachable: .noAnswer
        case .unreadable: .unreadable
        }
    }
}
