import XCTest

@testable import CrosstuneShare

final class SharedLinkTests: XCTestCase {
  func testFindsTheLinkInWhatAppsShare() {
    let cases: [(String, String?)] = [
      ("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2", "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2"),
      ("Listen to this: https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=x-_1.", "https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=x-_1"),
      ("曲「Song」（https://music.apple.com/jp/song/1）を聴く", "https://music.apple.com/jp/song/1"),
      ("see (https://example.com/a), then https://example.com/b", "https://example.com/a"),
      ("two lines\nHTTP://EXAMPLE.COM/a\nmore", "HTTP://EXAMPLE.COM/a"),
      ("<a href=\"https://example.com/a\">", "https://example.com/a"),
      ("https://例え.jp/曲。", "https://例え.jp/曲"),
      ("no link here", nil), ("", nil), ("spotify:track:4uLU6hMCjMI75M1A2tKUQC", nil), ("https:// nothing", nil), ("https://...", nil),
    ]
    for (text, link) in cases { XCTAssertEqual(SharedLink.inText(text), link, text) }
  }

  func testKeepsAWebAddressWhole() {
    for address in ["https://en.wikipedia.org/wiki/Song_(band)", "HTTP://a.b", "http://a.b/?q=\"x\"."] {
      XCTAssertEqual(SharedLink.whole(address), address)
    }
    for other in ["file:///tmp/a.mp3", "spotify:track:1", "app://open?u=https://a.b", "https://", "httpx://a", ""] {
      XCTAssertNil(SharedLink.whole(other), other)
    }
  }

  func testHandsTheLinkOverWhole() throws {
    let link = "https://example.com/a b?q=1+1&r=é#x=%20"
    let opening = try XCTUnwrap(SharedLink.opening(link))
    XCTAssertEqual(opening.absoluteString, "crosstune://open?url=https%3A%2F%2Fexample.com%2Fa%20b%3Fq%3D1%2B1%26r%3D%C3%A9%23x%3D%2520")
    XCTAssertEqual(URLComponents(url: opening, resolvingAgainstBaseURL: false)?.queryItems?.first?.value, link)
  }
}
