import SwiftUI
import XCTest

@testable import CrosstuneApp

final class LookTests: XCTestCase {
  /// How much light a color gives, as the web's accessibility guidelines count it.
  private func light(_ code: UInt32) -> Double {
    let parts = [16, 8, 0].map { shift in
      let part = Double(code >> UInt32(shift) & 0xFF) / 255
      return part <= 0.040_45 ? part / 12.92 : pow((part + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * parts[0] + 0.7152 * parts[1] + 0.0722 * parts[2]
  }

  private func contrast(_ one: UInt32, _ other: UInt32) -> Double {
    let lights = [light(one), light(other)].sorted()
    return (lights[1] + 0.05) / (lights[0] + 0.05)
  }

  func testAllThatsReadIsToldFromWhatsUnderIt() {
    var pairs: [(Shade, on: Shade, String)] = []
    for ground in [Shade.ground, .high] { pairs += [(.text, ground, "text"), (.dim, ground, "dim")] }
    // A passing word.
    pairs.append((.ground, .text, "said"))
    for tone in Settings.Tone.allCases {
      pairs += [(tone.shade, .ground, "\(tone)"), (tone.shade, .high, "\(tone) on high"), (tone.onShade, tone.shade, "on \(tone)")]
    }
    for (one, on, what) in pairs {
      XCTAssertGreaterThanOrEqual(contrast(one.day, on.day), 4.5, "\(what) by day")
      XCTAssertGreaterThanOrEqual(contrast(one.night, on.night), 4.5, "\(what) by night")
    }
  }

  @MainActor
  func testAColorIsTheOneOfTheTime() {
    for (style, code) in [(UIUserInterfaceStyle.light, 0x5132DB), (.dark, 0xBBAAFF)] {
      let color = UIColor(Settings.Tone.violet.shade.color).resolvedColor(with: UITraitCollection(userInterfaceStyle: style))
      var (red, green, blue, alpha): (CGFloat, CGFloat, CGFloat, CGFloat) = (0, 0, 0, 0)
      XCTAssertTrue(color.getRed(&red, green: &green, blue: &blue, alpha: &alpha))
      XCTAssertEqual([red, green, blue, alpha].map { Int(($0 * 255).rounded()) }, [code >> 16, code >> 8 & 0xFF, code & 0xFF, 255])
    }
  }
}
