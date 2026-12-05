import Testing
import UIKit
@testable import PennyWise

@MainActor
struct ChromeStyleTests {
    @Test func argbKeepsEachChannel() {
        // Blue Owl's light primary, 0xFF1565C0, as Kotlin's Color.toArgb() sends it.
        let color = UIColor(argb: Int32(bitPattern: 0xFF15_65C0))
        var red: CGFloat = 0, green: CGFloat = 0, blue: CGFloat = 0, alpha: CGFloat = 0
        #expect(color.getRed(&red, green: &green, blue: &blue, alpha: &alpha))
        #expect(red == 0x15 / 255.0)
        #expect(green == 0x65 / 255.0)
        #expect(blue == 0xC0 / 255.0)
        #expect(alpha == 1)
    }

    @Test func argbReadsAlphaFromTheTopByte() {
        let color = UIColor(argb: Int32(bitPattern: 0x80FF_FFFF))
        var alpha: CGFloat = 0
        color.getRed(nil, green: nil, blue: nil, alpha: &alpha)
        #expect(alpha == 0x80 / 255.0)
    }

    @Test(arguments: [(false, UISemanticContentAttribute.forceLeftToRight), (true, .forceRightToLeft)])
    func layoutDirectionIsForced(isRtl: Bool, expected: UISemanticContentAttribute) {
        #expect(UISemanticContentAttribute(isRtl: isRtl) == expected)
    }

    @Test func askTurnsProminentWhenOpen() {
        let open = ChromeButtonStyle.ask(selected: true, tint: .systemBlue)
        #expect(open.baseBackgroundColor == .systemBlue)
        #expect(open.image != nil)
        let closed = ChromeButtonStyle.ask(selected: false, tint: .systemBlue)
        #expect(closed.baseBackgroundColor == nil)
        #expect(closed.image != nil)
    }
}
