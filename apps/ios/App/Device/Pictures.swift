import ImageIO
import SwiftUI

/// The covers shown, kept for a while so each is asked for once.
@MainActor
final class Pictures {
  private let kept = NSCache<NSString, UIImage>()
  private let load: @Sendable (URL) async throws -> Data

  /// `load` gives the bytes at an address.
  init(load: @escaping @Sendable (URL) async throws -> Data) { self.load = load }

  /// The picture at an address, with the pixels it takes to fill a square with `side` of them on each side.
  func picture(at address: String, side: Int) async -> UIImage? {
    let name = "\(side) \(address)" as NSString
    if let picture = kept.object(forKey: name) { return picture }
    guard let url = URL(string: address), let data = try? await load(url), let picture = await Self.read(data, side: side)
    else { return nil }
    kept.setObject(picture, forKey: name)
    return picture
  }

  /// Reads a picture at the size it's shown. Whole, one of a few bytes can take more memory than the phone has.
  private nonisolated static func read(_ data: Data, side: Int) async -> UIImage? {
    guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
      let says = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
      let width = says[kCGImagePropertyPixelWidth] as? Double, let height = says[kCGImagePropertyPixelHeight] as? Double
    else { return nil }
    // It fills the square by its shorter side. No cover is over twice as long as that, so more is let blur.
    let longer = Double(side) * min(max(width, height) / min(width, height), 2)
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceShouldCacheImmediately: true, kCGImageSourceThumbnailMaxPixelSize: longer.rounded(.up),
    ]
    return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) }
  }
}

private struct PicturesKey: EnvironmentKey {
  static let defaultValue: Pictures? = nil
}

extension EnvironmentValues {
  /// Where covers come from.
  var pictures: Pictures? {
    get { self[PicturesKey.self] }
    set { self[PicturesKey.self] = newValue }
  }
}
