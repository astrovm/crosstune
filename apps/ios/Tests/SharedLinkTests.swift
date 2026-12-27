import XCTest

final class SharedLinkTests: XCTestCase {
  /// Whatever it says: how a link can be written is for the core to tell.
  func testHandsOverATextWhole() {
    for text in [
      "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=a1b2", "open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
      "spotify:track:4uLU6hMCjMI75M1A2tKUQC", "Song by Band\nhttps://www.google.com/search?q=Song+by+Band", "no link here",
    ] {
      XCTAssertEqual(SharedLink.inText(text), [text], text)
    }
  }

  func testHandsOverOnlyTheLinksOfALongText() {
    // What a sentence leaves on one is for the core to cut.
    let links = ["https://example.com/a),", "HTTP://b", "https://例え.jp/曲"]
    let story = { (length: Int) in "see (\(links[0]) then\n\(links[1])\t\(links[2])\"> " + String(repeating: "x", count: length) }
    let most = SharedLink.most - story(0).utf8.count
    XCTAssertEqual(SharedLink.inText(story(most - 1)), [story(most - 1)])
    XCTAssertEqual(SharedLink.inText(story(most)), links)
  }

  /// Were it handed over with all that follows it, it would be too long, and the next link would open.
  func testALinkEndsWhereTheCoreEndsIt() {
    let story = String(repeating: "x", count: SharedLink.most)
    for around in [("<", ">"), ("\"", "\""), ("「", "」"), ("『", "』"), ("（", "）"), ("【", "】")] {
      for (before, after) in [around, (around.1, around.0)] {
        let shared = "\(before)https://a/1\(after)\(story)\nhttps://a/2"
        XCTAssertEqual(SharedLink.together(SharedLink.inText(shared)), "https://a/1\nhttps://a/2", after)
      }
    }
    for after in ["'—", "' ", "'"] {
      XCTAssertEqual(SharedLink.together(SharedLink.inText("'https://a/1\(after)\n'https://a/2/-'\(story)")), "https://a/1\nhttps://a/2/-", after)
    }
    // An apostrophe inside a word is the link's own.
    for word in ["don't-stop", "l'été", "rock'n'roll", "9'5"] {
      XCTAssertEqual(SharedLink.inText("'https://a/\(word)' \(story)"), ["https://a/\(word)"])
    }
  }

  /// Words beside an address the core knows by its "https://" are no song's name to it. Beside any other they could be.
  func testCopiesNothingThatCouldBeLookedForAsASongsName() {
    for text in ["https://a", "News\r\nsee (HTTP://b)", "Song by Band\nhttps://www.google.com/search?q=Song+by+Band"] {
      XCTAssertEqual(SharedLink.toCopy(of: text), text)
    }
    for (text, copied) in [
      ("spotify:track:4uLU6hMCjMI75M1A2tKUQC", "spotify:track:4uLU6hMCjMI75M1A2tKUQC"), ("Spotify:track:1", "Spotify:track:1"),
      ("Song\n deezer.com/track/1 ", "deezer.com/track/1"), ("band.bandcamp.com/track/song", "band.bandcamp.com/track/song"),
      ("t.me/", "t.me/"), ("Meet me at 8 at my place\nexample.com/news\nBring wine\ndeezer.com:443/track/2", "example.com/news\ndeezer.com:443/track/2"),
      ("deezer.com./track/1", "deezer.com./track/1"), ("see deezer.com/track/1", "deezer.com/track/1"),
      ("「spotify:track:1」 or (deezer.com/track/2).", "spotify:track:1\ndeezer.com/track/2)."),
    ] {
      XCTAssertEqual(SharedLink.toCopy(of: text), copied, text)
    }
    for text in [
      "", "Meet me at 8", "Song by Band\nand/or another", "Dinner tomorrow\n18:30\nAt my place", "note:this", "w/o", "1.5/2", "e.g/x", "/a.bc",
      "deezer.com", "spotify", "a.b2/c", ".", "deezer.com:/track/1", "deezer.com:a/track/1", "/", ":80/a",
    ] { XCTAssertNil(SharedLink.toCopy(of: text), text) }
  }

  func testReadsNoMoreThanABook() {
    let link = "https://example.com/a"
    let book = { (length: Int) in link + String(String(repeating: "\nand/or", count: length / 7).prefix(length - link.utf8.count)) }
    XCTAssertEqual(SharedLink.inText(book(SharedLink.mostRead)), [link])
    XCTAssertEqual(SharedLink.inText(book(SharedLink.mostRead + 1)), [])
  }

  func testHandsOverTheLinksOnLinesOfTheirOwnInALongText() {
    let links = ["spotify:track:4uLU6hMCjMI75M1A2tKUQC", "deezer.com:443/track/3135556", "https://example.com/a"]
    let words = String(repeating: "a word: and/or another\nword\n\n", count: SharedLink.most / 20)
    XCTAssertEqual(SharedLink.inText(words), [])
    XCTAssertEqual(SharedLink.inText("\(words) \(links[0])\t\r\n\(links[1])\nsee \(links[2])\n\(words)"), links)
  }

  /// The first that's music is the one the core opens, however it's written.
  func testHandsOverALongTextsLinksInTheirOrder() {
    let uri = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    let story = String(repeating: "word ", count: SharedLink.most / 5)
    XCTAssertEqual(SharedLink.inText("Listen \(uri) or https://www.deezer.com/track/3135556\n\(story)"), [uri, "https://www.deezer.com/track/3135556"])
    let links = ["deezer.com/track/1", "https://a/1", uri, "https://a/2", "tidal.com/track/3"]
    XCTAssertEqual(SharedLink.inText("\(story)\(links[0]) \(links[1])\"\(links[2])<\(links[3]) and/or (\(links[4]) \(story)"), links)
  }

  func testHandsOverTheSongNamedBeforeALongTextsLastLink() {
    let search = "https://www.google.com/search?q=Song+by+Band"
    let story = String(repeating: "word\n", count: SharedLink.most / 5)
    XCTAssertEqual(SharedLink.inText("\(story)see https://a and\n Song by Band \n\n\(search)\n"), ["https://a", "Song by Band\n\(search)"])
    let name = String(repeating: "é", count: SharedLink.mostOfAName / 2 - 1)
    for (before, handed) in [
      ("\(name)a", ["\(name)a\n\(search)"]),
      // Longer than any song's name, or a link of its own.
      ("\(name)é", [search]), ("https://a", ["https://a", search]),
    ] {
      XCTAssertEqual(SharedLink.inText("\(story)\(before)\n\(search)"), handed, before)
    }
    // Only at the end, on a line of its own.
    XCTAssertEqual(SharedLink.inText("Song by Band\n\(search)\n\(story)"), [search])
    XCTAssertEqual(SharedLink.inText("\(story)Song by Band\nat \(search)"), [search])
    XCTAssertEqual(SharedLink.inText(search + String(repeating: "a", count: SharedLink.most)).count, 1)
  }

  func testHandsOverEachPartOnce() {
    XCTAssertNil(SharedLink.together([]))
    XCTAssertNil(SharedLink.together(["", " \n"]))
    XCTAssertEqual(SharedLink.together(["https://a", " see https://b\n", "", "https://a "]), "https://a\nsee https://b")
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
