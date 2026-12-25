import UIKit

/// The colors of what floats over the map that differ in kind, not only in shade, between the
/// themes: the web's fm-map-* and fm-toggle-* tokens, which make-design.py can't write since they
/// name other tokens.
@MainActor
enum MapLook {
    /// The one that is on among the map's buttons: ink, and in the dark theme, where ink is the
    /// brightest color on the screen, the accent's tint.
    static let toggleOn = themed(light: UIColor(resource: .ink), dark: UIColor(resource: .accent).withAlphaComponent(0.14))
    static let onToggleOn = themed(light: UIColor(resource: .surface), dark: UIColor(resource: .accentStrong))
    /// The edge of a panel over the map: on the dark map only, where its shadow doesn't show.
    static let ring = themed(light: .clear, dark: UIColor(resource: .borderPanel))
    /// The outline of a menu or a popup over the map.
    static let popupBorder = themed(light: UIColor(resource: .borderPanel), dark: UIColor(resource: .inkFaint))

    private static func themed(light: UIColor, dark: UIColor) -> UIColor {
        UIColor { traits in (traits.userInterfaceStyle == .dark ? dark : light).resolvedColor(with: traits) }
    }
}

extension UIView {
    /// Outlines the view's layer in color, resolved again when the theme changes, since a layer
    /// keeps the color it was given.
    func outline(_ color: UIColor) {
        layer.borderWidth = 1
        layer.borderColor = color.resolvedColor(with: traitCollection).cgColor
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (view: UIView, _) in
            view.layer.borderColor = color.resolvedColor(with: view.traitCollection).cgColor
        }
    }

    /// The ring as a view behind the content: a layer's own border is drawn over its subviews, such
    /// as a badge on the corner. outset puts the sides and the bottom of a sheet's off the screen.
    func addRing(radius: CGFloat, corners: CACornerMask? = nil, outset: CGFloat = 0) {
        let ring = UIView(frame: CGRect(x: bounds.minX - outset, y: bounds.minY, width: bounds.width + 2 * outset, height: bounds.height + outset))
        ring.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        ring.isUserInteractionEnabled = false
        ring.layer.cornerRadius = radius
        if let corners { ring.layer.maskedCorners = corners }
        ring.outline(MapLook.ring)
        insertSubview(ring, at: 0)
    }
}
