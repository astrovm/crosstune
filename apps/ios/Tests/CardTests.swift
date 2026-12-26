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
    // What's copied is the link there is, not a search.
    XCTAssertEqual(card.link, PretendWeb.playlist)
  }

  func testAMissingOneOpensAsChosen() async throws {
    for (chosen, opened) in [("Ask", nil), ("Original", PretendWeb.playlist), ("Search", "https://listen.tidal.com/search")] {
      let world = World(settings: #"{"service":"TIDAL","not_found":"\#(chosen)"}"#)
      let card = try await missing(world)
      card.open(in: .tidal)
      XCTAssertFalse(card.opens)
      XCTAssertEqual(world.hands.opened.count, opened == nil ? 0 : 1, chosen)
      if let opened { XCTAssertTrue(world.hands.opened[0].hasPrefix(opened), chosen) }
    }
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

  func testOneLeftDoesNotOpenLater() async throws {
    let world = World(settings: #"{"service":"TIDAL"}"#)
    let card = try await missing(world)
    card.open(in: .deezer)
    world.app.pages = []
    try await Task.sleep(for: .milliseconds(200))
    XCTAssertEqual(world.hands.opened, [])
  }

  func testASongKnownByItsNameHasNowhereToGoBackTo() async throws {
    let world = World()
    world.app.show(songNamed(title: "Song", artist: "Band"))
    let card = try XCTUnwrap(world.card)
    XCTAssertNil(card.link)
    XCTAssertNil(card.source)
    card.openOriginal()
    card.openSearch()
    world.app.copyLink(of: card)
    XCTAssertEqual(world.hands.opened + world.hands.copied, [])
    XCTAssertNil(world.app.said)
  }
}
