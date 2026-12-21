import Testing

@testable import HoldMyTrack

@MainActor
struct PlaceSearchPanelTests {
    /// VoiceOver's scrub closes the search as the veil's tap does, its text kept.
    @Test func theScrubClosesItAndKeepsTheText() {
        let panel = PlaceSearchView()
        panel.field.text = "Berea"
        var closed = 0
        panel.onDismiss = { closed += 1 }
        #expect(panel.accessibilityPerformEscape())
        #expect(closed == 1)
        #expect(panel.field.text == "Berea")
    }
}
