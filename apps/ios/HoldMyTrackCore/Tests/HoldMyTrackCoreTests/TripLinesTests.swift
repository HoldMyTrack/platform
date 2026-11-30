import Testing
@testable import HoldMyTrackCore

/// The Trips tab's lines: under track rows and above folders.
struct TripLinesTests {
    @Test func aTrackRowHasALineUnderIt() {
        #expect(TripLines.under(.row, next: .row))
        #expect(TripLines.under(.row, next: .other))
        #expect(TripLines.under(.row, next: nil))
    }

    @Test func aFolderHasALineAboveIt() {
        #expect(TripLines.under(.folder, next: .folder))
        #expect(TripLines.under(.other, next: .folder))
    }

    @Test func anOpenFoldersDescriptionAndNumbersHaveNone() {
        #expect(!TripLines.under(.folder, next: .other))
        #expect(!TripLines.under(.other, next: .other))
        #expect(!TripLines.under(.other, next: .row))
        #expect(!TripLines.under(.other, next: nil))
    }
}
