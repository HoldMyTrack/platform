/// How a row's parts share its width: each its own (a label beside a control), or the same share
/// each (tiles across).
public enum RowShares: String {
    case natural, equal
}

/// Whether a row laid out side by side stacks instead because its parts don't fit, one line
/// each, at the phone's text size and language: a longer translation squeezes a label to a
/// letter a line well below LargeText's size. Android's RowStacks; the cases are
/// testdata/client-rules/row-stacks.json.
public enum RowStacks {
    /// widths: each part's one-line width; gap: between two parts; available: the row's.
    public static func stacks(widths: [Double], gap: Double, available: Double, shares: RowShares) -> Bool {
        guard widths.count > 1 else { return false }
        let gaps = gap * Double(widths.count - 1)
        let needed: Double
        switch shares {
        case .natural: needed = widths.reduce(0, +)
        case .equal: needed = (widths.max() ?? 0) * Double(widths.count)
        }
        return needed + gaps > available
    }
}
