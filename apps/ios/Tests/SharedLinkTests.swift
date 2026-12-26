import XCTest

final class SharedLinkTests: XCTestCase {
  func testHandsOverATextWithALinkWhole() {
    for text in [
      "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2",
      "Song by Band\nhttps://www.google.com/search?q=Song+by+Band",
      "曲「Song」（https://music.apple.com/jp/song/1）を聴く",
      "two lines\nHTTP://EXAMPLE.COM/a\nmore\u{A0}http://b",
    ] {
      XCTAssertEqual(SharedLink.inText(text), [text], text)
    }
    for text in ["no link here", "", "https:// nothing", "file:///tmp/a.mp3", "spotify: a song", "a song on spotify:track:1"] {
      XCTAssertEqual(SharedLink.inText(text), [], text)
    }
  }

  /// Beside another link, only a web one is looked for.
  func testHandsOverSpotifysOwnAddressAsAWebOne() {
    let web = ["https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"]
    for own in ["spotify:track:4uLU6hMCjMI75M1A2tKUQC", " Spotify:track:4uLU6hMCjMI75M1A2tKUQC\n"] {
      XCTAssertEqual(SharedLink.inText(own), web, own)
    }
    XCTAssertEqual(SharedLink.whole("spotify:track:4uLU6hMCjMI75M1A2tKUQC"), web)
  }

  func testHandsOverOnlyTheLinksOfALongText() {
    // What a quote or a sentence leaves on one is for the core to cut.
    let links = ["https://example.com/a),", "HTTP://b", "https://例え.jp/曲\">"]
    let story = { (length: Int) in "see (\(links[0]) then\n\(links[1])\t\(links[2]) " + String(repeating: "x", count: length) }
    let most = SharedLink.most - story(0).utf8.count
    XCTAssertEqual(SharedLink.inText(story(most - 1)), [story(most - 1)])
    XCTAssertEqual(SharedLink.inText(story(most)), links)
  }

  func testKeepsAnAddressWhole() {
    for address in ["https://en.wikipedia.org/wiki/Song_(band)", "HTTP://a.b", "http://a.b/?q=\"x\"."] {
      XCTAssertEqual(SharedLink.whole(address), [address])
    }
    for other in ["file:///tmp/a.mp3", "app://open?u=https://a.b", "https://", "httpx://a", "spotify:", "spotify:track", "spotify:track:1:2", ""] {
      XCTAssertEqual(SharedLink.whole(other), [], other)
    }
  }

  func testHandsOverEachPartOnce() {
    XCTAssertNil(SharedLink.together([]))
    XCTAssertEqual(SharedLink.together(["https://a", "see https://b", "https://a"]), "https://a\nsee https://b")
  }

  func testHandsOverNoMoreThanFits() {
    let link = { (length: Int) in "https://" + String(repeating: "é", count: (length - 8) / 2) }
    let fits = link(SharedLink.most - 2)
    XCTAssertEqual(SharedLink.together([link(SharedLink.most), fits, "https://a"]), fits)
    XCTAssertEqual(SharedLink.together([link(SharedLink.most), "https://a"]), "https://a")
    let many = SharedLink.together((1...10_000).map { "https://example.com/\($0)" })
    XCTAssertEqual(many?.hasPrefix("https://example.com/1\nhttps://example.com/2\n"), true)
    XCTAssertLessThanOrEqual(many?.utf8.count ?? .max, SharedLink.most)
  }
}
