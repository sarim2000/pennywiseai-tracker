import SwiftUI
import UIKit

enum BankLogoCatalog {
    private static let folder = "BankLogos"
    private static let images: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.countLimit = 24
        return cache
    }()

    private static let aliases: [String: String] = {
        guard let url = Bundle.main.url(forResource: "aliases", withExtension: "json", subdirectory: folder),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: String].self, from: data)) ?? [:]
    }()

    static func assetName(for bankName: String) -> String? {
        let normalized = bankName.folding(
            options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
            locale: Locale(identifier: "en_US_POSIX")
        )
        let key = normalized.components(separatedBy: CharacterSet.alphanumerics.inverted)
            .filter { !$0.isEmpty }.joined(separator: " ")
        return aliases[key].map { "ic_brand_\($0)" }
    }

    static func image(for bankName: String) -> UIImage? {
        guard let asset = assetName(for: bankName) else { return nil }
        let key = asset as NSString
        if let image = images.object(forKey: key) { return image }
        guard let url = Bundle.main.url(forResource: asset, withExtension: "png", subdirectory: folder),
              let image = UIImage(contentsOfFile: url.path) else { return nil }
        images.setObject(image, forKey: key)
        return image
    }
}

/// The adjacent label supplies the bank name for accessibility.
struct BankLogo: View {
    let bankName: String
    let fallback: String
    var size: CGFloat = 24

    var body: some View {
        Group {
            if let logo = BankLogoCatalog.image(for: bankName) {
                Image(uiImage: logo)
                    .renderingMode(.original)
                    .resizable()
                    .scaledToFit()
                    .padding(2)
                    .frame(width: size, height: size)
                    .background(.white, in: RoundedRectangle(cornerRadius: 4))
                    .clipShape(RoundedRectangle(cornerRadius: 4))
            } else {
                Image(systemName: fallback)
            }
        }
        .accessibilityHidden(true)
    }
}
