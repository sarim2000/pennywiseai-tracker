import UIKit

extension UIColor {
    /// A colour Kotlin sends as `Color.toArgb()`: alpha in the top byte, then red, green, blue.
    convenience init(argb: Int32) {
        let value = UInt32(bitPattern: argb)
        self.init(
            red: CGFloat((value >> 16) & 0xFF) / 255,
            green: CGFloat((value >> 8) & 0xFF) / 255,
            blue: CGFloat(value & 0xFF) / 255,
            alpha: CGFloat((value >> 24) & 0xFF) / 255
        )
    }
}

extension UISemanticContentAttribute {
    /// The direction Compose lays out in, forced on the native chrome so both sides agree.
    init(isRtl: Bool) {
        self = isRtl ? .forceRightToLeft : .forceLeftToRight
    }
}

/// The glass buttons beside the tab bar (§2.3 of the native allowlist).
@MainActor
enum ChromeButtonStyle {
    /// A fixed glyph size: the buttons don't grow with Dynamic Type (the tab bar
    /// doesn't either), so at accessibility sizes the large content viewer shows them.
    static let glyphSize = UIImage.SymbolConfiguration(pointSize: 20, weight: .semibold)

    /// Ask carries the owl; selected (Ask open) it turns prominent in `primary`,
    /// as Android's Ask squircle fills. Glass picks the ink itself and ignores
    /// baseForegroundColor: label colour on plain glass (like the unselected
    /// tabs), white on prominent glass (docs/spikes/s1-ios-shell.md).
    static func ask(selected: Bool, tint: UIColor) -> UIButton.Configuration {
        var configuration: UIButton.Configuration = selected ? .prominentGlass() : .glass()
        configuration.image = UIImage(resource: .askOwl)
        configuration.cornerStyle = .capsule
        configuration.baseBackgroundColor = selected ? tint : nil
        return configuration
    }

    /// The tab's docked primary action, always prominent in `primary`.
    static func dockedAction(symbol: String, tint: UIColor) -> UIButton.Configuration {
        var configuration: UIButton.Configuration = .prominentGlass()
        configuration.image = UIImage(systemName: symbol)
        configuration.preferredSymbolConfigurationForImage = glyphSize
        configuration.cornerStyle = .capsule
        configuration.baseBackgroundColor = tint
        return configuration
    }
}
