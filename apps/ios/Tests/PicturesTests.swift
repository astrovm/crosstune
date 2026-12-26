import XCTest
import os

@testable import CrosstuneApp

@MainActor
final class PicturesTests: XCTestCase {
  private let address = "https://covers.example/1.png"
  private let asked = OSAllocatedUnfairLock(initialState: 0)

  private func drawn(_ width: Int, _ height: Int) -> Data {
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    let size = CGSize(width: width, height: height)
    return UIGraphicsImageRenderer(size: size, format: format).pngData { page in
      UIColor.red.setFill()
      page.fill(CGRect(origin: .zero, size: size))
    }
  }

  /// Pictures that all are the same.
  private func pictures(_ data: Data) -> Pictures {
    let asked = asked
    return Pictures { _ in
      asked.withLock { $0 += 1 }
      return data
    }
  }

  func testAPictureIsReadAtTheSizeItsShown() async throws {
    let cases = [
      (drawn: (1_200, 1_200), read: [96, 96]), (drawn: (1_600, 800), read: [192, 96]), (drawn: (800, 1_600), read: [96, 192]),
      // Far longer than any cover.
      (drawn: (4_000, 1_000), read: [192, 48]),
      // Smaller than it's shown.
      (drawn: (6, 6), read: [6, 6]),
    ]
    for (size, read) in cases {
      let picture = await pictures(drawn(size.0, size.1)).picture(at: address, side: 96)
      let pixels = try XCTUnwrap(picture?.cgImage)
      XCTAssertEqual([pixels.width, pixels.height], read, "\(size)")
    }
  }

  func testEachIsAskedForOnceASize() async {
    let pictures = pictures(drawn(100, 100))
    let first = await pictures.picture(at: address, side: 48)
    let again = await pictures.picture(at: address, side: 48)
    XCTAssertNotNil(first)
    XCTAssertTrue(first === again)
    XCTAssertEqual(asked.withLock { $0 }, 1)
    let larger = await pictures.picture(at: address, side: 90)
    XCTAssertEqual(larger?.cgImage?.width, 90)
    XCTAssertEqual(asked.withLock { $0 }, 2)
  }

  func testWhatIsNoPictureIsNone() async {
    let text = await pictures(Data("a page".utf8)).picture(at: address, side: 48)
    let nothing = await pictures(drawn(6, 6)).picture(at: "", side: 48)
    let unreachable = await Pictures { _ in throw URLError(.notConnectedToInternet) }.picture(at: address, side: 48)
    XCTAssertEqual([text, nothing, unreachable], [nil, nil, nil])
    XCTAssertEqual(asked.withLock { $0 }, 1)
  }
}
