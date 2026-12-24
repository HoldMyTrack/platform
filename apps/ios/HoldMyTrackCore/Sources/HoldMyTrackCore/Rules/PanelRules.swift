/// The selection's rules PanelState applies.
public enum PanelRules {
    /// The tracks drawn bold, on the map and in its exported image: the checked group and the
    /// selected one.
    public static func boldIDs(checked: Set<String>, focused: String?) -> Set<String> {
        focused.map { checked.union([$0]) } ?? checked
    }

    /// Whether Info shows the pace bands' legend: the map draws focused in this many pace
    /// bands, none for a drawn track, and the toolbar's target is that track alone, checked or only
    /// focused.
    public static func infoShowsBands(checked: Set<String>, focused: String?, bands: Int) -> Bool {
        guard bands > 0, let focused else { return false }
        return targetIDs(checked: checked, focused: focused) == [focused]
    }

    public enum SummaryKind: String, Equatable, Sendable { case checked, focused }

    /// How the foot line names the toolbar's target (root docs/SPEC.md FR-5.8's words): the
    /// Checked group, or the Focused track when nothing is checked, so a track that's only focused
    /// never reads as checked.
    public static func targetSummaryKind(checked: Int, targets: Int) -> SummaryKind {
        checked == 0 && targets > 0 ? .focused : .checked
    }

    /// What the toolbar acts on: the checked group whenever anything is checked, else the
    /// selected row alone, else nothing. Checked wins so an action never reaches past what was
    /// ticked.
    public static func targetIDs(checked: Set<String>, focused: String?) -> Set<String> {
        if !checked.isEmpty { return checked }
        return focused.map { [$0] } ?? []
    }

    public struct Tile: Equatable, Sendable {
        /// Drawn at full strength; off, it fades.
        public let enabled: Bool
        /// Takes a tap or a long press.
        public let interactive: Bool
    }

    /// A row's type tile, which is its checkbox where the list checks (checks): a Pending row can't
    /// be checked until its reprocess lands, though a checked one can be unchecked, and fades; an
    /// open Trip's rows don't check, and keep the tile's look.
    public static func tile(checks: Bool, pending: Bool, checked: Bool) -> Tile {
        guard checks else { return Tile(enabled: true, interactive: false) }
        let can = !pending || checked
        return Tile(enabled: can, interactive: can)
    }

    /// Show/Hide over target: any of it hidden shows all of it, otherwise hides all of it, so one
    /// tap always leaves the group in one state.
    public static func toggledVisibility(hidden: Set<String>, target: Set<String>) -> Set<String> {
        target.isDisjoint(with: hidden) ? hidden.union(target) : hidden.subtracting(target)
    }
}
