import UIKit

/// The native chrome's container, laid over the whole Compose view. It takes a
/// touch only where a visible control is, so everything else reaches Compose.
@MainActor
final class ChromeOverlayView: UIView {
    /// Children whose own area doesn't count, only what they draw in it: the
    /// tab bar's frame runs to the screen edges and through the home-indicator
    /// strip, but only its floating platter and items should take a touch.
    var passthroughBackgrounds: [UIView] = []

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        subviews.contains { child in
            guard !child.isHidden, child.alpha > 0.01, child.isUserInteractionEnabled else { return false }
            guard let hit = child.hitTest(convert(point, to: child), with: event) else { return false }
            return hit !== child || !passthroughBackgrounds.contains(child)
        }
    }
}
