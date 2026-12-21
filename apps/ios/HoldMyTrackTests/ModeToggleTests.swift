import Testing
import UIKit

@testable import HoldMyTrack

/// The mode toggle in the room the top row leaves it beside the search button and the rail.
@MainActor
struct ModeToggleTests {
    /// On an iPhone 17 every level's name fits; with less room, or longer words, the toggle
    /// scrolls and its labels stay on one line.
    @Test(arguments: [("Fog", 250.0, true), ("Fog · City", 250, true), ("Fog · County", 250, true), ("Fog · County", 180, false)])
    func theLabelsStayOnOneLine(fog: String, room: Double, fits: Bool) throws {
        let toggle = ModeToggle()
        toggle.setFogTitle(fog, locked: false, menu: fog != "Fog", spoken: fog)
        toggle.translatesAutoresizingMaskIntoConstraints = false
        let host = UIView(frame: CGRect(x: 0, y: 0, width: 402, height: 400))
        host.addSubview(toggle)
        NSLayoutConstraint.activate([
            toggle.topAnchor.constraint(equalTo: host.topAnchor),
            toggle.leadingAnchor.constraint(equalTo: host.leadingAnchor),
            toggle.widthAnchor.constraint(lessThanOrEqualToConstant: room),
        ])
        host.layoutIfNeeded()
        #expect(toggle.frame.height == 56, "one line high")
        #expect(toggle.frame.width <= room)
        let last = try #require(button("modeFog", in: toggle))
        let end = last.convert(last.bounds, to: toggle).maxX
        #expect((end <= toggle.bounds.width) == fits, "\(fog) ends at \(end) of \(toggle.bounds.width)")
        for id in ["modeNormal", "modeFog"] {
            let title = try #require(button(id, in: toggle)?.titleLabel)
            #expect(title.frame.width >= title.intrinsicContentSize.width - 0.5, "\(title.text ?? "") cut to \(title.frame.width)")
        }
    }

    private func button(_ id: String, in view: UIView) -> UIButton? {
        if let button = view as? UIButton, button.accessibilityIdentifier == id { return button }
        return view.subviews.lazy.compactMap { self.button(id, in: $0) }.first
    }
}
