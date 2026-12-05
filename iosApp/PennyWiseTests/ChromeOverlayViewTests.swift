import Testing
import UIKit
@testable import PennyWise

@MainActor
struct ChromeOverlayViewTests {
    private func overlay() -> (ChromeOverlayView, UIButton) {
        let overlay = ChromeOverlayView(frame: CGRect(x: 0, y: 0, width: 400, height: 800))
        let button = UIButton(frame: CGRect(x: 300, y: 700, width: 56, height: 56))
        overlay.addSubview(button)
        return (overlay, button)
    }

    @Test func takesTouchesOnAVisibleControl() {
        let (overlay, _) = overlay()
        #expect(overlay.point(inside: CGPoint(x: 320, y: 720), with: nil))
        #expect(overlay.hitTest(CGPoint(x: 320, y: 720), with: nil) is UIButton)
    }

    @Test func passesTouchesElsewhereThrough() {
        let (overlay, _) = overlay()
        #expect(!overlay.point(inside: CGPoint(x: 100, y: 300), with: nil))
        #expect(overlay.hitTest(CGPoint(x: 100, y: 300), with: nil) == nil)
    }

    @Test func passesTouchesThroughHiddenControls() {
        let (overlay, button) = overlay()
        button.isHidden = true
        #expect(!overlay.point(inside: CGPoint(x: 320, y: 720), with: nil))
        button.isHidden = false
        button.alpha = 0
        #expect(!overlay.point(inside: CGPoint(x: 320, y: 720), with: nil))
    }

    @Test func passthroughBackgroundTakesTouchesOnlyOnItsContent() {
        let (overlay, _) = overlay()
        // Like the tab bar: a frame to the screen edge, with the platter inside it.
        let bar = UIView(frame: CGRect(x: 0, y: 700, width: 290, height: 100))
        let platter = UIView(frame: CGRect(x: 16, y: 0, width: 260, height: 64))
        bar.addSubview(platter)
        overlay.addSubview(bar)

        #expect(overlay.point(inside: CGPoint(x: 100, y: 780), with: nil))
        overlay.passthroughBackgrounds = [bar]
        #expect(!overlay.point(inside: CGPoint(x: 100, y: 780), with: nil), "the strip below the platter")
        #expect(!overlay.point(inside: CGPoint(x: 5, y: 720), with: nil), "the margin beside the platter")
        #expect(overlay.point(inside: CGPoint(x: 100, y: 720), with: nil), "the platter")
    }
}
