import XCTest

final class SharedLinkTests: XCTestCase {
  func testHandsOverOnlyTheFirstLinkToMusic() {
    let uri = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    let search = "Song by Band\nhttps://www.google.com/search?q=Song+by+Band"
    for (text, link) in [
      ("https://www.deezer.com/track/1", "https://www.deezer.com/track/1"), ("Hear 「\(uri)」 or deezer.com/track/1", uri),
      ("News\r\nhttps://example.com/a?b=\(String(repeating: "c", count: 10_000))\r\n\(uri)\r\ndeezer.com/track/1", uri),
      ("\(String(repeating: "and/or ", count: 10_000))\nopen.spotify.com?uri=4uLU6hMCjMI75M1A2tKUQC\nhttps://www.deezer.com/track/1", "open.spotify.com?uri=4uLU6hMCjMI75M1A2tKUQC"),
      ("https://example.com/a\n\(search)\n", search),
    ] {
      XCTAssertEqual(SharedLink.inText(text), link, link)
    }
  }

  /// Handed over, or copied for the app, they could be looked for as a song's name.
  func testHandsOverNothingWithoutMusic() {
    for text in ["", "Meet me at 8", "https://example.com/private", "example.com./private", "and/or", "18:30", "deezer.com"] {
      XCTAssertNil(SharedLink.inText(text), text)
    }
  }

  func testReadsNoMoreThanABook() {
    let link = "https://www.deezer.com/track/1"
    let book = { (length: Int) in link + String(repeating: "\n", count: length - link.utf8.count) }
    XCTAssertEqual(SharedLink.inText(book(SharedLink.mostRead)), link)
    XCTAssertNil(SharedLink.inText(book(SharedLink.mostRead + 1)))
  }
}
