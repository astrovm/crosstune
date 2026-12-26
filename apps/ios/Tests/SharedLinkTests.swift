import XCTest

final class SharedLinkTests: XCTestCase {
  func testFindsEachLinkOfAText() {
    // What a quote or a sentence leaves on one is for the core to cut.
    let cases: [(String, [String])] = [
      ("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2", ["https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2"]),
      ("Listen to this: https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=x-_1.", ["https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=x-_1."]),
      ("曲「Song」（https://music.apple.com/jp/song/1）を聴く", ["https://music.apple.com/jp/song/1）を聴く"]),
      ("see (https://example.com/a), then https://example.com/b", ["https://example.com/a),", "https://example.com/b"]),
      ("two lines\nHTTP://EXAMPLE.COM/a\nmore\u{A0}http://b", ["HTTP://EXAMPLE.COM/a", "http://b"]),
      ("<a href=\"https://例え.jp/曲\">", ["https://例え.jp/曲\">"]),
      ("https://a/\r\nhttps://b/\thttps://c/", ["https://a/", "https://b/", "https://c/"]),
      ("no link here", []), ("", []), ("spotify:track:4uLU6hMCjMI75M1A2tKUQC", []), ("https:// nothing", []),
    ]
    for (text, links) in cases { XCTAssertEqual(SharedLink.inText(text), links, text) }
  }

  func testKeepsAWebAddressWhole() {
    for address in ["https://en.wikipedia.org/wiki/Song_(band)", "HTTP://a.b", "http://a.b/?q=\"x\"."] {
      XCTAssertEqual(SharedLink.whole(address), [address])
    }
    for other in ["file:///tmp/a.mp3", "spotify:track:1", "app://open?u=https://a.b", "https://", "httpx://a", ""] {
      XCTAssertEqual(SharedLink.whole(other), [], other)
    }
  }

  func testHandsOverEachLinkOnce() {
    XCTAssertNil(SharedLink.together([]))
    XCTAssertEqual(SharedLink.together(["https://a", "https://b", "https://a"]), "https://a https://b")
  }

  func testHandsOverNoMoreThanFits() {
    let link = { (length: Int) in "https://" + String(repeating: "é", count: (length - 8) / 2) }
    let fits = link(SharedLink.most - 2)
    XCTAssertEqual(SharedLink.together([link(SharedLink.most), fits, "https://a"]), fits)
    XCTAssertEqual(SharedLink.together([link(SharedLink.most), "https://a"]), "https://a")
    let many = SharedLink.together((1...10_000).map { "https://example.com/\($0)" })
    XCTAssertEqual(many?.hasPrefix("https://example.com/1 https://example.com/2 "), true)
    XCTAssertLessThanOrEqual(many?.utf8.count ?? .max, SharedLink.most)
  }
}
