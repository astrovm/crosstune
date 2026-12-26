import UIKit

/// The covers shown, kept for a while so each is asked for once.
@MainActor
enum Pictures {
  private static let kept = NSCache<NSString, UIImage>()

  static func picture(at address: String) async -> UIImage? {
    if let picture = kept.object(forKey: address as NSString) { return picture }
    guard let url = URL(string: address), let (data, _) = try? await URLSession.shared.data(from: url),
      let picture = await UIImage(data: data)?.byPreparingForDisplay()
    else { return nil }
    kept.setObject(picture, forKey: address as NSString)
    return picture
  }
}
