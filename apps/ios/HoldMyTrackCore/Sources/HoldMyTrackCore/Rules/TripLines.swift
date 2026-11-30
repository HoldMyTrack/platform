/// Which Trips tab rows draw a line under them, as Android's: a line under each track row and
/// above each folder, none under a folder, its description, numbers or a note.
public enum TripLines {
    public enum Kind: Sendable { case folder, row, other }

    public static func under(_ kind: Kind, next: Kind?) -> Bool { kind == .row || next == .folder }
}
