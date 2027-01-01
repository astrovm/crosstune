import XCTest

@testable import CrosstuneApp

@MainActor
final class CardTests: XCTestCase {
  /// A card for what TIDAL doesn't have.
  private func missing(_ world: World) async throws -> Card {
    await world.find(PretendWeb.playlist)
    let card = try await world.openedCard()
    XCTAssertTrue(card.isMissing)
    return card
  }

  func testAServiceWithoutItOffersTheRest() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    let card = try await missing(world)
    let search = try XCTUnwrap(card.opening?.url)
    XCTAssertEqual(card.source, .deezer)
    card.openOriginal()
    card.openSearch()
    XCTAssertEqual(world.hands.opened, [PretendWeb.playlist, search])
  }

  /// Amazon Music says of no song whether it has it, so there's only its search to open, and to give someone who's there.
  func testWhatsCopiedIsTheAddressInTheServiceChosen() async throws {
    let world = World(settings: #"{"service":"AMAZON_MUSIC"}"#)
    await world.find(PretendWeb.link)
    let card = try await world.openedCard()
    card.open(in: .amazonMusic)
    world.app.copyLink(of: card)
    XCTAssertEqual(world.hands.opened, ["https://music.amazon.com/search/Song%20Band"])
    XCTAssertEqual(world.hands.copied, world.hands.opened)
    // While it's looked for, the only one known is another's, so there's none to copy yet.
    card.move(to: .tidal)
    XCTAssertNil(card.link)
    world.app.copyLink(of: card)
    XCTAssertEqual(world.hands.copied, world.hands.opened)
    // It's its own until a service is chosen.
    card.move(to: nil)
    XCTAssertEqual(card.link, PretendWeb.link)
  }

  func testAMissingOneOpensAsChosen() async throws {
    let search = "https://listen.tidal.com/search"
    for (chosen, opened, copied) in [
      ("Ask", nil, PretendWeb.playlist), ("Original", PretendWeb.playlist, PretendWeb.playlist), ("Search", search, search),
    ] {
      let world = World(settings: #"{"service":"TIDAL","not_found":"\#(chosen)"}"#)
      let card = try await missing(world)
      card.open(in: .tidal)
      XCTAssertFalse(card.opens)
      XCTAssertEqual(world.hands.opened.count, opened == nil ? 0 : 1, chosen)
      if let opened { XCTAssertEqual(world.hands.opened.first?.hasPrefix(opened), true, chosen) }
      // Copied, it's the link there is, unless it's searched for anyway.
      XCTAssertEqual(card.link?.hasPrefix(copied), true, chosen)
    }
  }

  func testAMissingOneFromNowhereIsSearchedFor() async throws {
    let world = World(settings: #"{"service":"TIDAL","not_found":"Original"}"#)
    // As a player or a listen names one, with an address that's no service's.
    var known = songNamed(title: "Playlist", artist: "Someone")
    known.item = .playlist
    known.url = "https://example.com/playlist"
    world.app.show(known)
    let card = try await world.openedCard()
    XCTAssertTrue(card.isMissing)
    // So there's no button for it either.
    XCTAssertNil(card.source)
    card.openOriginal()
    XCTAssertEqual(world.hands.opened, [])
    card.open(in: .tidal)
    XCTAssertEqual(world.hands.opened, [try XCTUnwrap(card.opening?.url)])
    XCTAssertEqual(world.hands.opened.first?.hasPrefix("https://listen.tidal.com/search"), true)
  }

  func testAnotherServiceOpensOnceItsFound() async throws {
    let world = World(settings: #"{"service":"TIDAL","not_found":"Search"}"#)
    let card = try await missing(world)
    card.open(in: .deezer)
    XCTAssertEqual(card.service, .deezer)
    XCTAssertNil(card.opening)
    XCTAssertTrue(card.opens)
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, [PretendWeb.playlist])
    XCTAssertFalse(card.opens)
    XCTAssertEqual(world.kept.service, .tidal)
    XCTAssertEqual(card.link, PretendWeb.playlist)
  }

  func testOneThatMayBeThereIsLookedForAgain() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    await world.find(PretendWeb.album)
    let card = try await world.openedCard()
    // Nobody could say.
    XCTAssertEqual(card.opening?.isUnsure, true)
    XCTAssertFalse(card.isMissing)
    card.open(in: .tidal)
    XCTAssertTrue(card.opens)
    XCTAssertEqual(world.hands.opened, [])
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, [card.opening?.url])
  }

  /// The look there is goes on, rather than starting over.
  func testOpenPressedWhileItsLookedForWaitsForThatLook() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    // Nobody can say, so each card looks for it anew.
    await world.find(PretendWeb.album)
    let item = try await world.openedCard().item
    world.phone.slowDown("://", byMs: 1_000)
    func asked(pressed: Bool) async throws -> Int {
      let (before, opened) = (world.phone.asked, world.hands.opened.count)
      let card = Card(item: item, opens: true, tools: world.tools)
      XCTAssertFalse(card.isHeard)
      await until("it's asked for") { world.phone.asked > before }
      if pressed { card.open(in: .tidal) }
      XCTAssertTrue(card.opens)
      while world.hands.opened.count == opened {
        await world.clock.pass(100)
        try await Task.sleep(for: .milliseconds(5))
      }
      return world.phone.asked - before
    }
    let unpressed = try await asked(pressed: false)
    let pressed = try await asked(pressed: true)
    XCTAssertEqual(pressed, unpressed)
  }

  func testAnAnswerThatComesLateLeavesTheServiceChosenSince() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    await world.find(PretendWeb.album)
    let item = try await world.openedCard().item
    world.phone.slowDown("://", byMs: 1_000)
    let asked = world.phone.asked
    let card = Card(item: item, opens: false, tools: world.tools)
    let other = Card(item: item, opens: false, tools: world.tools)
    await until("it's asked for") { world.phone.asked > asked }
    card.move(to: .deezer)
    // As long as the other takes, which stays there.
    for _ in 1...400 where other.opening == nil {
      await world.clock.pass(100)
      try await Task.sleep(for: .milliseconds(5))
    }
    XCTAssertEqual(other.opening?.isUnsure, true)
    await settle()
    XCTAssertEqual(card.opening?.url, PretendWeb.album)
  }

  func testOneLeftDoesNotOpenLater() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    let card = try await missing(world)
    card.open(in: .deezer)
    world.app.pages = []
    try await Task.sleep(for: .milliseconds(200))
    XCTAssertEqual(world.hands.opened, [])
  }

  func testASongKnownByItsNameHasNowhereToGoBackTo() async throws {
    // An address that isn't on the web is as good as none.
    for address in [nil, "", "file:///etc/hosts", "javascript:alert(1)"] {
      let world = World()
      var song = songNamed(title: "Song", artist: "Band")
      song.url = address
      world.app.show(song)
      let card = try XCTUnwrap(world.card)
      XCTAssertNil(card.link, address ?? "none")
      XCTAssertNil(card.source)
      card.openOriginal()
      card.openSearch()
      world.app.copyLink(of: card)
      XCTAssertEqual(world.hands.opened + world.hands.copied, [])
      XCTAssertNil(world.app.said)
    }
  }
}
