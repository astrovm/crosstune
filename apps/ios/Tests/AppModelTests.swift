import XCTest

@testable import CrosstuneApp

/// The app as it's used, with the real core.
@MainActor
final class AppModelTests: XCTestCase {
  private let deezer = #"{"service":"DEEZER"}"#
  /// What YouTube says of a video that isn't music.
  private let lesson = [
    (
      "youtubei/v1/next",
      #"{"currentVideoEndpoint":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"MUSIC_VIDEO_TYPE_UGC"}}}}}"#
    ),
    ("youtubei/v1/player", #"{"microformat":{"playerMicroformatRenderer":{"category":"Education"}}}"#),
  ]

  func testASongIsSearchedOpenedAndCopied() async throws {
    let world = World(settings: deezer)
    world.app.find(" song band ")
    XCTAssertEqual(world.app.finding, .looking(isLink: false))
    await until("songs") { if case .songs = world.app.finding { true } else { false } }
    guard case .songs(let typed, let songs) = world.app.finding else { return XCTFail("no songs") }
    XCTAssertEqual(typed, "song band")
    XCTAssertEqual(songs.map(\.title), ["Song", "A Song for the Sea", "Song of the Woods"])
    world.app.show(songs[0])
    let card = try await world.openedCard()
    XCTAssertEqual(card.item.song.title, "Song")
    card.open(in: .deezer)
    XCTAssertEqual(world.hands.opened, [PretendWeb.link])
    world.app.copyLink(of: card)
    XCTAssertEqual(world.hands.copied, [PretendWeb.link])
    XCTAssertEqual(world.app.said, .linkCopiedToClipboard)
    await world.clock.pass(2_999)
    XCTAssertEqual(world.app.said, .linkCopiedToClipboard)
    await world.clock.pass(1)
    XCTAssertNil(world.app.said)
    // Back to the songs.
    world.app.pages = []
    XCTAssertEqual(world.app.finding, .songs(typed: "song band", songs))
  }

  func testASecondCopyIsSaidAsLongAsTheFirst() async throws {
    let world = World(settings: deezer)
    await world.find(PretendWeb.link)
    let card = try await world.openedCard()
    world.app.copyLink(of: card)
    await world.clock.pass(2_000)
    world.app.copyLink(of: card)
    await world.clock.pass(2_000)
    XCTAssertEqual(world.app.said, .linkCopiedToClipboard)
  }

  func testWhatsPastedIsShownInTheFieldAndFound() async {
    let world = World()
    world.app.paste(PretendWeb.link)
    XCTAssertEqual(world.app.typed, PretendWeb.link)
    await until("a card") { world.card != nil }
  }

  func testAScreenIsOnlyItself() async throws {
    let world = World()
    await world.find(PretendWeb.link)
    let card = try XCTUnwrap(world.card)
    world.app.showWords(of: card)
    world.app.show(card.item.song)
    XCTAssertEqual(world.app.pages.count, 3)
    XCTAssertEqual(Set(world.app.pages + world.app.pages).count, 3)
  }

  func testALinkShowsWhatItIsTo() async throws {
    let world = World()
    world.app.find(PretendWeb.link)
    XCTAssertEqual(world.app.finding, .looking(isLink: true))
    await until("a card") { world.card != nil }
    XCTAssertEqual(world.app.finding, .nothing)
    let card = try XCTUnwrap(world.card)
    XCTAssertEqual([card.item.song.title, card.item.song.artist], ["Song", "Band"])
    XCTAssertNil(card.service)
    XCTAssertEqual(world.hands.opened, [])
    // With no service chosen yet, choosing one keeps it.
    world.app.choose { $0.service = .deezer }
    XCTAssertEqual(world.kept.service, .deezer)
    _ = try await world.openedCard()
    XCTAssertEqual(card.opening?.url, PretendWeb.link)
  }

  func testAnAlbumsSongsOpenOnTheirOwn() async throws {
    let world = World()
    await world.find(PretendWeb.album)
    let album = try XCTUnwrap(world.card)
    XCTAssertEqual(album.item.song.tracks.map(\.title), ["Song", "Other"])
    world.app.show(album.item.song.tracks[1])
    XCTAssertEqual(world.card?.item.song.title, "Other")
    world.app.pages.removeLast()
    XCTAssertTrue(world.card === album)
  }

  func testAnAlbumDoesNotOpenOverASongPickedFromIt() async throws {
    let world = World(settings: deezer)
    await world.find(PretendWeb.album)
    let album = try await world.openedCard()
    // As it would once it's found.
    album.move(to: .deezer)
    album.open(in: .deezer)
    XCTAssertTrue(album.opens)
    world.app.show(album.item.song.tracks[1])
    XCTAssertFalse(album.opens)
    await until("it's found") { album.opening != nil }
    XCTAssertEqual(world.hands.opened, [])
    // It still opens when it's asked for.
    world.app.pages.removeLast()
    album.open(in: .deezer)
    XCTAssertEqual(world.hands.opened, [PretendWeb.album])
    // Nor does one that's over another.
    world.app.show(album.item.song)
    let over = try XCTUnwrap(world.card)
    over.open(in: .deezer)
    XCTAssertTrue(over.opens)
    world.app.show(album.item.song.tracks[1])
    XCTAssertFalse(over.opens)
  }

  func testALinkFromOutsidePlaysWhereItsChosen() async throws {
    let address = try XCTUnwrap(OpenLink.address(for: PretendWeb.link))
    let world = World(settings: deezer)
    world.app.isInSettings = true
    world.app.typed = "song"
    world.app.open(address)
    XCTAssertFalse(world.app.isInSettings)
    XCTAssertEqual(world.app.typed, "")
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, [PretendWeb.link])
    XCTAssertEqual(world.card?.opens, false)
    let shows = World(settings: #"{"service":"DEEZER","link_opens":"Here"}"#)
    shows.app.open(address)
    _ = try await shows.openedCard()
    XCTAssertEqual(shows.hands.opened, [])
  }

  func testOfSeveralLinksTheFirstThatIsMusicOpens() async throws {
    // As the share extension hands them over, with what a sentence leaves on them.
    let links = "https://example.com/news, (\(PretendWeb.link)). \(PretendWeb.album)"
    let world = World(settings: deezer)
    world.app.open(try XCTUnwrap(OpenLink.address(for: links)))
    XCTAssertEqual(world.app.finding, .looking(isLink: true))
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, [PretendWeb.link])
    XCTAssertEqual(world.card?.item.song.title, "Song")
    // And as they're pasted, when they were copied instead.
    world.app.paste(links)
    XCTAssertNil(world.card)
    await until("a card") { world.card != nil }
    XCTAssertEqual(world.card?.item.song.title, "Song")
  }

  func testSeveralLinksWithNoMusicAreNoSongsName() async throws {
    let world = World(settings: deezer)
    world.app.open(try XCTUnwrap(OpenLink.address(for: "https://example.com/news https://example.org")))
    await until("it's told") { world.app.finding == .problem(.errorInvalidUrl, nil) }
    XCTAssertEqual(world.hands.opened, [])
  }

  func testATextWithNoMusicsLinkIsNoSongsName() async throws {
    let world = World(settings: deezer)
    let text = "Song by Band, more at https://example.com/news"
    world.app.open(try XCTUnwrap(OpenLink.address(for: text)))
    XCTAssertEqual(world.app.finding, .problem(.errorInvalidUrl, nil))
    // It's there to clear, which leaves what plays.
    XCTAssertEqual(world.app.typed, text)
    world.app.typed = ""
    XCTAssertEqual(world.app.finding, .nothing)
    // Nor is it when it was copied and is pasted here, so nobody is sent what's around the address.
    world.app.paste(text)
    await until("it's told") { world.app.finding == .problem(.errorInvalidUrl, nil) }
    XCTAssertEqual(world.phone.asked, 0)
  }

  func testWhatIsTypedWhileALinkIsLookedForStays() async throws {
    let world = World(settings: deezer)
    world.app.open(try XCTUnwrap(OpenLink.address(for: "https://www.deezer.com/track/9")))
    world.app.typed = "new words"
    await until("it's told") { world.app.finding == .problem(.errorNotFound, nil) }
    XCTAssertEqual(world.app.typed, "new words")
    world.app.find("https://www.deezer.com/track/9")
    world.app.typed = "newer words"
    await until("it's told again") { world.app.finding == .problem(.errorNotFound, nil) }
    XCTAssertEqual(world.app.typed, "newer words")
  }

  func testALinkFromOutsideThatIsntFoundIsThereToClear() async throws {
    let world = World(settings: deezer)
    let link = "https://www.deezer.com/track/9"
    world.app.open(try XCTUnwrap(OpenLink.address(for: link)))
    XCTAssertEqual(world.app.typed, "")
    await until("it's told") { world.app.finding == .problem(.errorNotFound, nil) }
    XCTAssertEqual(world.app.typed, link)
  }

  func testASongSharedByItsNameIsFound() async throws {
    let world = World(settings: deezer)
    world.app.open(try XCTUnwrap(OpenLink.address(for: "Song by Band\nhttps://www.google.com/search?q=Song+by+Band")))
    await until("a card") { world.card != nil }
    XCTAssertEqual(world.card?.item.song.title, "Song")
    XCTAssertEqual(world.card?.item.song.artist, "Band")
  }

  func testALinkFromOutsideWaitsForAServiceToBeChosen() async throws {
    let world = World()
    world.app.open(try XCTUnwrap(OpenLink.address(for: PretendWeb.link)))
    await until("a card") { world.card != nil }
    world.app.choose { $0.service = .deezer }
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, [PretendWeb.link])
  }

  func testAVideoThatIsNoMusicOpensAsItIs() async throws {
    let world = World(settings: deezer, answers: lesson)
    world.app.open(try XCTUnwrap(OpenLink.address(for: "https://youtu.be/dQw4w9WgXcQ")))
    await until("it opens") { !world.hands.opened.isEmpty }
    XCTAssertEqual(world.hands.opened, ["https://www.youtube.com/watch?v=dQw4w9WgXcQ"])
    XCTAssertEqual(world.app.finding, .nothing)
    XCTAssertEqual(world.app.pages, [])
    // As the first of several that's to a song or a video.
    world.app.open(try XCTUnwrap(OpenLink.address(for: "https://example.com/news https://youtu.be/dQw4w9WgXcQ. \(PretendWeb.link)")))
    await until("it opens again") { world.hands.opened.count == 2 }
    XCTAssertEqual(Set(world.hands.opened).count, 1)
    // One that's typed is asked about, so it's answered here.
    await world.find("https://youtu.be/dQw4w9WgXcQ")
    XCTAssertEqual(world.hands.opened.count, 2)
  }

  func testAVideoLeftWhileItsLookedForStaysClosed() async throws {
    let world = World(settings: deezer, answers: lesson)
    world.phone.slowDown("://", byMs: 1_000)
    world.app.open(try XCTUnwrap(OpenLink.address(for: "https://youtu.be/dQw4w9WgXcQ")))
    await until("it's asked about") { world.phone.asked > 0 }
    world.app.showNothing()
    for _ in 0..<40 {
      await world.clock.pass(500)
      try await Task.sleep(for: .milliseconds(5))
    }
    XCTAssertEqual(world.hands.opened, [])
    XCTAssertEqual(world.app.finding, .nothing)
  }

  func testALinkTriedAgainDoesWhatItWouldHaveDone() async throws {
    /// Asks with nothing in reach, and again as the app offers once there is.
    func triedAgain(_ world: World, _ ask: () throws -> Void) async throws {
      world.phone.cutOff("://")
      try ask()
      await until("it can't be reached") { if case .problem = world.app.finding { true } else { false } }
      guard case .problem(.errorNetwork, let way?) = world.app.finding else { return XCTFail("\(world.app.finding)") }
      XCTAssertEqual(world.hands.opened, [])
      world.phone.cutOff()
      world.app.leave(by: way)
    }
    let shared = World(settings: deezer)
    try await triedAgain(shared) { shared.app.open(try XCTUnwrap(OpenLink.address(for: PretendWeb.link))) }
    _ = try await shared.openedCard()
    XCTAssertEqual(shared.hands.opened, [PretendWeb.link])
    // A video that isn't music goes to its own app.
    let video = World(settings: deezer, answers: lesson)
    try await triedAgain(video) { video.app.open(try XCTUnwrap(OpenLink.address(for: "https://youtu.be/dQw4w9WgXcQ"))) }
    await until("it's over") { if case .looking = video.app.finding { false } else { true } }
    XCTAssertEqual(video.hands.opened, ["https://www.youtube.com/watch?v=dQw4w9WgXcQ"])
    // One that's typed is only shown, as the first time.
    let typed = World(settings: deezer)
    try await triedAgain(typed) { typed.app.paste(PretendWeb.link) }
    _ = try await typed.openedCard()
    XCTAssertEqual(typed.hands.opened, [])
  }

  func testOtherAddressesAskForNothing() throws {
    let world = World()
    world.app.open(try XCTUnwrap(URL(string: "crosstune://settings?link=x")))
    XCTAssertEqual(world.app.finding, .nothing)
  }

  func testWhatGoesWrongIsSaidAndTriedAgain() async throws {
    let world = World()
    await world.find("https://example.com/page")
    XCTAssertEqual(world.app.finding, .problem(.errorInvalidUrl, nil))
    await world.find("https://www.deezer.com/track/9")
    XCTAssertEqual(world.app.finding, .problem(.errorNotFound, nil))
    world.phone.cutOff("deezer.com")
    await world.find(PretendWeb.link)
    XCTAssertEqual(world.app.finding, .problem(.errorNetwork, .find(PretendWeb.link, fromOutside: false)))
    world.phone.cutOff()
    world.app.leave(by: .find(PretendWeb.link, fromOutside: false))
    await until("a card") { world.card != nil }
    // Nothing typed asks for nothing.
    world.app.find(" ")
    XCTAssertNotNil(world.card)
    XCTAssertEqual(world.app.finding, .nothing)
  }

  func testEmptyingTheFieldGoesBackToTheWords() async {
    let world = World()
    XCTAssertEqual(world.app.typed, "")
    world.app.typed = "song band"
    XCTAssertEqual(world.app.finding, .nothing)
    await world.find(world.app.typed)
    world.app.typed = ""
    XCTAssertEqual(world.app.finding, .nothing)
    // Nor is anything left of a listen that named no song.
    world.microphone.hears = [.lost]
    world.app.listen()
    let lost = AppModel.Finding.problem(.errorRecognitionUnavailable, .listen)
    await until("it's over") { world.app.finding == lost }
    // An empty field that's only touched changes nothing.
    world.app.typed = ""
    XCTAssertEqual(world.app.finding, lost)
    world.app.dismiss()
    XCTAssertEqual(world.app.finding, .nothing)
    await world.find("https://example.com/page")
    world.app.typed = "https://example.com/page"
    world.app.dismiss()
    XCTAssertEqual(world.app.typed, "")
    XCTAssertEqual(world.app.finding, .nothing)
    // What's found otherwise isn't what was typed.
    world.app.typed = "song"
    world.app.listen()
    XCTAssertEqual(world.app.typed, "")
    XCTAssertEqual(world.app.finding, .listening)
  }

  func testEachFailureIsSaid() {
    let said: [(Failure, CrosstuneApp.Phrase, Bool)] = [
      (.invalidUrl, .errorInvalidUrl, false), (.notFound, .errorNotFound, false), (.rateLimited, .errorRateLimited, true),
      (.serviceUnavailable, .errorServiceUnavailable, true), (.network, .errorNetwork, true),
      (.metadataUnavailable, .errorMetadataUnavailable, true),
    ]
    for (failure, says, canChange) in said {
      XCTAssertEqual(failure.said, says)
      XCTAssertEqual(failure.canChange, canChange, "\(failure)")
    }
  }

  func testWhatsLeftIsNotShownLater() async throws {
    let world = World()
    world.app.find(PretendWeb.link)
    world.app.showNothing()
    XCTAssertEqual(world.app.finding, .nothing)
    world.app.open(try XCTUnwrap(OpenLink.address(for: PretendWeb.link)))
    world.app.showNothing()
    try await Task.sleep(for: .milliseconds(200))
    XCTAssertEqual(world.app.pages, [])
    XCTAssertEqual(world.app.finding, .nothing)
  }

  func testACardThatsClosedNoLongerOpens() async throws {
    let world = World(settings: #"{"service":"TIDAL","not_found":"Search"}"#)
    world.phone.slowDown("://", byMs: 1_000)
    world.app.open(try XCTUnwrap(OpenLink.address(for: PretendWeb.link)))
    // It's found some time after there's a card for it.
    while world.card == nil {
      await world.clock.pass(100)
      try await Task.sleep(for: .milliseconds(5))
    }
    let card = try XCTUnwrap(world.card)
    XCTAssertTrue(card.opens)
    // As long as another takes to be found.
    let stays = Card(item: card.item, opens: false, tools: world.tools)
    world.app.pages = []
    while stays.opening == nil {
      await world.clock.pass(1_000)
      try await Task.sleep(for: .milliseconds(10))
    }
    try await Task.sleep(for: .milliseconds(100))
    XCTAssertNil(card.opening)
    XCTAssertEqual(world.hands.opened, [])
  }

  func testACardWhoseWordsAreReadNoLongerOpens() async throws {
    let world = World()
    world.app.open(try XCTUnwrap(OpenLink.address(for: PretendWeb.link)))
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    XCTAssertTrue(card.opens)
    world.app.showWords(of: card)
    XCTAssertFalse(card.opens)
    world.app.choose { $0.service = .deezer }
    await until("it's found") { card.opening != nil }
    XCTAssertEqual(world.hands.opened, [])
  }

  // MARK: Words

  func testACardsWordsAreRead() async throws {
    let world = World()
    await world.find(PretendWeb.link)
    let card = try XCTUnwrap(world.card)
    world.app.showWords(of: card)
    let words = try XCTUnwrap(world.words)
    await until("there are none") { words.lyrics == Lyrics.none }
    XCTAssertNil(words.following)
    // What plays has its words already.
    world.player.track = .tune
    world.app.player.look()
    world.app.typed = "song"
    world.app.showPlaying()
    XCTAssertEqual(world.app.typed, "")
    // It takes the place of what's shown when nothing is typed too.
    world.app.isInSettings = true
    world.app.showPlaying()
    XCTAssertFalse(world.app.isInSettings)
    let playing = try XCTUnwrap(world.card)
    XCTAssertEqual(playing.item.song.title, "Tune")
    XCTAssertEqual(world.app.pages.count, 1)
    world.app.showWords(of: playing)
    XCTAssertEqual(world.app.pages, [])
  }

  func testATrackWithNoArtistHasNoCard() async {
    let world = World(track: Track(title: "Track 01", artist: "", album: "", duration: 200))
    world.app.player.look()
    world.app.showPlaying()
    XCTAssertEqual(world.app.pages, [])
    world.player.track = .tune
    world.app.player.look()
    world.app.showPlaying()
    XCTAssertEqual(world.card?.item.song.title, "Tune")
  }

  func testACardsWordsFollowThePlayerOnceItPlaysTheirSong() async throws {
    let world = World(track: .tune)
    world.app.player.look()
    let song = try XCTUnwrap(world.app.player.playing?.song)
    let another = Track(title: "Song", artist: "Band", album: "Album", duration: 200)
    world.player.track = another
    world.app.player.look()
    // Over the album it's on.
    world.app.show(songNamed(title: "Record", artist: "Singer"))
    world.app.show(song)
    world.app.showWords(of: try XCTUnwrap(world.card))
    let words = try XCTUnwrap(world.words)
    await until("they're there") { words.isTimed }
    XCTAssertNil(words.following)
    world.player.track = .tune
    world.app.player.look()
    XCTAssertNotNil(words.following)
    XCTAssertEqual(words.following, world.app.player.following)
    // They stay where they are, and play the song from any of their lines.
    words.play(from: words.lines[9])
    XCTAssertEqual(world.player.pressed, ["seek 76.0"])
    XCTAssertEqual(words.following?.place.positionMs, 76_000)
    XCTAssertTrue(world.words === words)
    // The next song isn't theirs.
    world.player.track = another
    world.app.player.look()
    XCTAssertNil(words.following)
    XCTAssertTrue(world.words === words)
  }

  func testASongHeardIsFollowedUnlessThePlayerPlaysIt() async throws {
    let same = Track(title: "Heard", artist: "Singer", album: "Record", duration: 200)
    let world = World(track: same)
    world.player.isPlaying = false
    world.app.player.look()
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    let playing = try XCTUnwrap(world.app.player.playing)
    XCTAssertEqual([playing.song.title, playing.song.artist], [card.item.song.title, card.item.song.artist])
    // The player is paused, so it's heard from something else.
    world.app.showWords(of: card)
    let heard = SongWords.Following(place: try XCTUnwrap(card.heard), canSeek: false)
    XCTAssertEqual(world.words?.following, heard)
    world.app.player.look()
    XCTAssertEqual(world.words?.following, heard)
    // The player goes on with it.
    world.player.isPlaying = true
    world.app.player.look()
    XCTAssertEqual(world.words?.following, world.app.player.following)
    world.player.isPlaying = false
    world.app.player.look()
    XCTAssertEqual(world.words?.following, heard)
    // One that wasn't heard has nothing else to follow.
    world.app.showPlaying()
    world.app.showWords(of: try XCTUnwrap(world.card))
    XCTAssertEqual(world.app.pages, [])
    // It plays another song by the same singer, and another's of the same name.
    world.player.isPlaying = true
    for other in [Track.tune, Track(title: "Heard", artist: "Band", album: "Record", duration: 200)] {
      world.player.track = other
      world.app.player.look()
      world.app.showWords(of: card)
      XCTAssertEqual(world.words?.song.artist, "Singer")
      XCTAssertEqual(world.words?.song.title, "Heard")
      world.app.showNothing()
    }
    // And now the same.
    world.player.track = same
    world.app.player.look()
    world.app.showWords(of: card)
    XCTAssertEqual(world.app.pages, [])
  }

  func testASongHeardWithNoPlaceIsNotTheOneThePlayerHasPaused() async throws {
    let unplaced = ("amp.shazam.com", #"{"matches":[{"id":"1"}],"track":{"title":"Heard","subtitle":"Singer"}}"#)
    let world = World(track: Track(title: "Heard", artist: "Singer", album: "Record", duration: 200), answers: [unplaced] + PretendWeb.answers)
    world.player.isPlaying = false
    world.app.player.look()
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    XCTAssertTrue(card.isHeard)
    XCTAssertNil(card.heard)
    // Nobody knows where what was heard is, so its words are only there to read until the player goes on with it.
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.song.title, "Heard")
    XCTAssertNil(world.words?.following)
    world.player.isPlaying = true
    world.app.player.look()
    XCTAssertNotNil(world.words?.following)
    XCTAssertEqual(world.words?.following, world.app.player.following)
  }

  func testACardWithNoLengthIsAsLongAsThePlayerSays() async throws {
    let copy = { (length: Int, says: String) in
      #"{"trackName":"Tune","artistName":"Singer","duration":\#(length),"syncedLyrics":"[00:10.00] \#(says)\n[00:20.00] More"}"#
    }
    let copies = "[\(copy(300, "The long one")),\(copy(200, "The short one"))]"
    let world = World(answers: [("lrclib.net/api/search?track_name=Tune", copies)] + PretendWeb.answers)
    let tune = { (duration: TimeInterval) in Track(title: "Tune", artist: "Singer", album: "Record", duration: duration) }
    world.app.show(songNamed(title: "Tune", artist: "Singer"))
    world.app.showWords(of: try XCTUnwrap(world.card))
    let words = try XCTUnwrap(world.words)
    for (seconds, says) in [(200, "The short one"), (300, "The long one")] {
      let before = words.lines
      world.player.track = tune(TimeInterval(seconds))
      world.app.player.look()
      XCTAssertEqual(words.song.lengthMs, UInt64(seconds) * 1000)
      // Those of another recording are only read, until its own are found.
      XCTAssertEqual(words.lines, before)
      XCTAssertEqual(words.lyrics == nil, before.isEmpty)
      XCTAssertFalse(words.isFollowing)
      await until("those of \(seconds) seconds") { words.lines.first?.text == says && words.isFollowing }
    }
    // The player says it a little otherwise, and then nothing of it: the words are still its.
    for track in [tune(302), Track(title: "Tune", artist: "Singer", album: "Record", duration: 0), .init(title: "Else", artist: "Singer", album: "", duration: 90)] {
      world.player.track = track
      world.app.player.look()
      XCTAssertEqual(words.song.lengthMs, 302_000)
      XCTAssertEqual(words.lines.first?.text, "The long one")
      await settle()
      XCTAssertEqual(words.lines.first?.text, "The long one")
    }
    // One that came with its own lasts as long as the recording that's heard, too.
    var known = songNamed(title: "Tune", artist: "Singer")
    known.lengthMs = 200_000
    world.player.track = nil
    world.app.player.look()
    world.app.show(known)
    let card = try XCTUnwrap(world.card)
    world.app.showWords(of: card)
    world.player.track = tune(202)
    world.app.player.look()
    XCTAssertNotNil(world.words?.following)
    XCTAssertEqual(world.words?.song.lengthMs, 202_000)
    XCTAssertEqual(card.item.song.lengthMs, 200_000)
  }

  func testALineOfOneRecordingMovesNoOther() async throws {
    let copies = #"[{"trackName":"Tune","artistName":"Singer","duration":200,"syncedLyrics":"[00:10.00] One\n[00:20.00] More"}]"#
    let world = World(answers: [("lrclib.net/api/search?track_name=Tune", copies)] + PretendWeb.answers)
    let tune = { (duration: TimeInterval) in Track(title: "Tune", artist: "Singer", album: "Record", duration: duration) }
    world.player.track = tune(200)
    world.app.show(songNamed(title: "Tune", artist: "Singer"))
    world.app.showWords(of: try XCTUnwrap(world.card))
    let words = try XCTUnwrap(world.words)
    world.app.player.look()
    await until("the words") { words.lines.count == 2 && words.isFollowing }
    // The player went to the other since it was last looked at.
    world.player.track = tune(300)
    words.play(from: words.lines[0])
    XCTAssertEqual(world.player.pressed, [])
    world.player.track = tune(200)
    world.app.player.look()
    words.play(from: words.lines[0])
    XCTAssertEqual(world.player.pressed, ["seek 10.0"])
  }

  func testTheWordsOfAnotherRecordingAreItsOwn() async throws {
    let world = World()
    await world.find(PretendWeb.link)
    let card = try XCTUnwrap(world.card)
    XCTAssertEqual(card.item.song.lengthMs, 200_000)
    world.player.track = Track(title: "Song", artist: "Band", album: "Live", duration: 300)
    world.app.player.look()
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.song.title, "Song")
    // Nor does a singer's line up with what's played without one.
    world.app.showNothing()
    world.player.track = Track(title: "Song", artist: "Band", album: "Album (Instrumentals)", duration: 200)
    world.app.player.look()
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.song.album, "Album")
    world.player.track = Track(title: "Song", artist: "Band", album: "Album", duration: 202)
    world.app.player.look()
    world.app.showWords(of: card)
    XCTAssertEqual(world.app.pages, [])
  }

  func testTheWordsAreTheCardsUntilThePlayerSaysHowLongItsSongIs() async throws {
    let world = World()
    await world.find(PretendWeb.link)
    let card = try XCTUnwrap(world.card)
    world.player.track = Track(title: "Song", artist: "Band", album: "Album", duration: 0)
    world.app.player.look()
    world.app.showWords(of: card)
    XCTAssertNotNil(world.words?.following)
    world.player.track = Track(title: "Song", artist: "Band", album: "Album", duration: 300)
    world.app.player.look()
    XCTAssertEqual(world.words?.song.lengthMs, 200_000)
    XCTAssertNil(world.words?.following)
    // A card that says no length has nothing to tell it apart by.
    world.player.track = Track(title: "Tune", artist: "Singer", album: "Record", duration: 0)
    world.app.player.look()
    world.app.show(songNamed(title: "Tune", artist: "Singer"))
    world.app.showWords(of: try XCTUnwrap(world.card))
    XCTAssertEqual(world.app.pages, [])
  }

  /// Nothing says when a song that plays on something else ends, and its words keep the phone awake for as long as it goes on.
  func testASongHeardIsOverByItsEnd() async throws {
    let world = World(track: Track(title: "Other", artist: "Singer", album: "Record", duration: 200))
    world.player.isPlaying = false
    world.app.player.look()
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    let heard = try XCTUnwrap(card.heard)
    let endMs = card.item.song.lengthMs.map(Int64.init) ?? heard.positionMs + AppModel.longestHeardMs
    world.app.showWords(of: card)
    let left = endMs - heard.positionMs - (world.clock.nowMs - heard.atMs)
    await world.clock.pass(left - 1)
    world.app.player.look()
    XCTAssertEqual(world.words?.following, SongWords.Following(place: heard, canSeek: false))
    await world.clock.pass(1)
    world.app.player.look()
    let over = Place(positionMs: endMs, atMs: heard.atMs, speed: heard.speed, playing: false)
    XCTAssertEqual(world.words?.following, SongWords.Following(place: over, canSeek: false))
    await world.clock.pass(60_000)
    world.app.player.look()
    XCTAssertEqual(world.words?.following?.place, over)
  }

  /// Apple Music says how long a song is, when it has the one that's heard.
  func testASongHeardIsOverOnceItsAsLongAsItLasts() async throws {
    let named = #"{"title":"Heard","subtitle":"Singer","hub":{"actions":[{"type":"applemusicplay","id":"1109658204"}]}}"#
    let answers = [
      ("amp.shazam.com", #"{"matches":[{"id":"1","offset":10}],"track":\#(named)}"#),
      ("itunes.apple.com/lookup", #"{"results":[{"trackTimeMillis":200000}]}"#),
    ]
    let world = World(answers: answers + PretendWeb.answers)
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    let heard = try XCTUnwrap(card.heard)
    XCTAssertEqual(card.item.song.lengthMs, 200_000)
    XCTAssertEqual(heard.positionMs, 10_000)
    world.app.showWords(of: card)
    await world.clock.pass(190_000 - (world.clock.nowMs - heard.atMs) - 1)
    world.app.player.look()
    XCTAssertEqual(world.words?.following?.place, heard)
    await world.clock.pass(1)
    world.app.player.look()
    let over = Place(positionMs: 200_000, atMs: heard.atMs, speed: heard.speed, playing: false)
    XCTAssertEqual(world.words?.following?.place, over)
  }

  /// A mix or a concert goes on for longer than most songs.
  func testASongHeardLateGoesOnFromThere() async throws {
    let answer = ("amp.shazam.com", #"{"matches":[{"id":"1","offset":630}],"track":{"title":"Heard","subtitle":"Singer"}}"#)
    let world = World(answers: [answer] + PretendWeb.answers)
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    let heard = try XCTUnwrap(card.heard)
    XCTAssertEqual(heard.positionMs, 630_000)
    XCTAssertNil(card.item.song.lengthMs)
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.following?.place, heard)
    await world.clock.pass(AppModel.longestHeardMs - (world.clock.nowMs - heard.atMs))
    world.app.player.look()
    // Ten minutes later.
    let over = Place(positionMs: 1_230_000, atMs: heard.atMs, speed: heard.speed, playing: false)
    XCTAssertEqual(world.words?.following?.place, over)
  }

  func testASongHeardFasterThanAnyClockIsOver() async throws {
    let answer = ("amp.shazam.com", #"{"matches":[{"id":"1","offset":10,"timeskew":1e20}],"track":{"title":"Heard","subtitle":"Singer"}}"#)
    let world = World(answers: [answer] + PretendWeb.answers)
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    XCTAssertGreaterThan(try XCTUnwrap(card.heard).speed, 1e19)
    await world.clock.pass(1)
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.song.title, "Heard")
    XCTAssertEqual(world.words?.following?.place.playing, false)
  }

  func testASongHeardLaterThanAnySongLastsHasWords() async throws {
    let answer = ("amp.shazam.com", #"{"matches":[{"id":"1","offset":9223372036854700}],"track":{"title":"Heard","subtitle":"Singer"}}"#)
    let world = World(answers: [answer] + PretendWeb.answers)
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("a card") { world.card != nil }
    let card = try XCTUnwrap(world.card)
    XCTAssertGreaterThan(try XCTUnwrap(card.heard).positionMs, Int64.max - AppModel.longestHeardMs)
    world.app.showWords(of: card)
    XCTAssertEqual(world.words?.song.title, "Heard")
    XCTAssertEqual(world.words?.following?.place, card.heard)
  }

  func testNothingPlaysToShow() {
    let world = World()
    world.app.showPlaying()
    XCTAssertEqual(world.app.pages, [])
  }

  // MARK: Listening

  func testASongIsNamedByItsSoundAlongTheWay() async throws {
    let world = World()
    world.app.listen()
    XCTAssertEqual(world.app.finding, .listening)
    await until("it's open") { world.microphone.hear != nil }
    await world.clock.pass(20_000)
    // Its cover is looked for with the microphone closed.
    world.phone.slowDown("search/track?q=Heard", byMs: 5_000)
    world.microphone.hear?(PretendMicrophone.tone)
    await until("it's closed") { world.microphone.did == ["open", "close"] }
    XCTAssertNil(world.card)
    await world.clock.pass(5_000)
    await until("a card") { world.card != nil }
    XCTAssertEqual(world.app.finding, .nothing)
    let card = try XCTUnwrap(world.card)
    XCTAssertEqual(card.item.song.title, "Heard")
    // Ten seconds into the song when the microphone opened, ten seconds of sound ago.
    XCTAssertEqual(card.heard, Place(positionMs: 10_000, atMs: 10_000, speed: 1, playing: true))
    await until("it's closed") { world.microphone.did == ["open", "close"] }
    world.app.showWords(of: card)
    let words = try XCTUnwrap(world.words)
    await until("a line is lit") { words.lit?.line == 1 }
    // It plays on something else, which can't be moved from here.
    words.play(from: words.lines[0])
    XCTAssertFalse(words.canPlay(from: words.lines[0]))
    XCTAssertEqual(world.player.pressed, [])
  }

  func testASongIsNamedByAllTheSoundThereIs() async throws {
    let world = World()
    // Two seconds are too few to ask about before the end.
    guard case .samples(let tone) = PretendMicrophone.tone else { return XCTFail("no sound") }
    world.microphone.hears = [.samples(Array(tone.prefix(100))), .samples(Array(tone[100..<32_000])), .leftScreen]
    world.app.listen()
    await until("it's over") { world.app.finding != .listening }
    XCTAssertEqual(world.card?.item.song.title, "Heard")
  }

  func testASongsPlaceIsKnownByWhenItsSoundBegan() async throws {
    let world = World()
    guard case .samples(let tone) = PretendMicrophone.tone else { return XCTFail("no sound") }
    world.app.listen()
    await until("it's open") { world.microphone.hear != nil }
    await world.clock.pass(20_000)
    var hasBegun = false
    world.clock.whenRead = { hasBegun = true }
    world.microphone.hear?(.samples(Array(tone.prefix(16_000))))
    await until("the first second is heard") { hasBegun }
    // Nothing is heard while headphones go in.
    await world.clock.pass(5_000)
    world.microphone.hear?(.samples(Array(tone.dropFirst(16_000))))
    await until("a card") { world.card != nil }
    XCTAssertEqual(world.card?.heard?.atMs, 19_000)
  }

  func testListeningStopsWhenAskedAgain() async throws {
    let world = World()
    world.app.listen()
    await until("it's open") { world.microphone.hear != nil }
    world.app.listen()
    XCTAssertEqual(world.app.finding, .nothing)
    await until("it's closed") { world.microphone.did == ["open", "close"] }
    try await Task.sleep(for: .milliseconds(100))
    XCTAssertEqual(world.app.finding, .nothing)
    XCTAssertEqual(world.app.pages, [])
  }

  func testWhatWasHeardGoesNowhereOnceItsStopped() async throws {
    let world = World()
    // Two seconds are too few to ask about before the end.
    guard case .samples(let tone) = PretendMicrophone.tone else { return XCTFail("no sound") }
    world.microphone.hears = [.samples(Array(tone.prefix(32_000)))]
    world.app.listen()
    await until("it's open") { world.microphone.hear != nil }
    try await Task.sleep(for: .milliseconds(200))
    world.app.listen()
    await until("it's closed") { world.microphone.did == ["open", "close"] }
    // Asking takes a while to get ready, so only its end tells that nothing was asked.
    await world.app.listening?.value
    XCTAssertEqual(world.phone.asked, 0)
  }

  func testAFingerprintBeingMadeIsNotSentOnceItsStopped() async throws {
    let world = World()
    // Three seconds are enough to ask about along the way.
    guard case .samples(let tone) = PretendMicrophone.tone else { return XCTFail("no sound") }
    world.microphone.hears = [.samples(Array(tone.prefix(48_000)))]
    var before: Int?
    // It looks at the time as the first sound comes, right before it makes a fingerprint of it, which takes over 50 ms.
    world.clock.whenRead = {
      Task {
        try? await Task.sleep(for: .milliseconds(10))
        world.app.listen()
        before = world.phone.asked
      }
    }
    world.app.listen()
    await until("it's stopped") { before != nil }
    await world.app.listening?.value
    XCTAssertEqual(world.phone.asked, before)
    XCTAssertEqual(world.app.finding, .nothing)
  }

  func testWhatShazamIsStillAskedIsLetGoOfOnceItsStopped() async throws {
    let world = World()
    world.phone.slowDown("amp.shazam.com", byMs: 5_000)
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("it's asked") { world.phone.asked == 1 }
    world.app.listen()
    // The answer never comes, as the clock stands still.
    var isOver = false
    Task {
      await world.app.listening?.value
      isOver = true
    }
    await until("it's over") { isOver }
    XCTAssertEqual(world.phone.asked, 1)
  }

  func testWhyNoSongIsNamedIsSaid() async throws {
    let world = World()
    func listen() async -> AppModel.Finding {
      world.app.leave(by: .listen)
      await until("it's over") { world.app.finding != .listening }
      return world.app.finding
    }
    world.microphone.isAllowed = false
    let refused = await listen()
    XCTAssertEqual(refused, .problem(.errorMicrophone, .openSettings))
    world.app.leave(by: .openSettings)
    XCTAssertEqual(world.hands.openedSettings, 1)
    world.microphone.isAllowed = true
    world.microphone.hears = [.lost]
    let lost = await listen()
    XCTAssertEqual(lost, .problem(.errorRecognitionUnavailable, .listen))
    world.microphone.hears = [.leftScreen]
    let silent = await listen()
    XCTAssertEqual(silent, .problem(.errorNoMatch, .listen))
    world.microphone.hears = [PretendMicrophone.tone, .leftScreen]
    world.phone.cutOff("shazam")
    let offline = await listen()
    XCTAssertEqual(offline, .problem(.errorNetwork, .listen))
  }

  func testNamingCanBeOut() async {
    let world = World(answers: [])
    world.microphone.hears = [PretendMicrophone.tone]
    world.app.listen()
    await until("it's over") { world.app.finding != .listening }
    XCTAssertEqual(world.app.finding, .problem(.errorRecognitionUnavailable, .listen))
  }

  // MARK: Choosing

  func testChoosingChangesWhatsShown() async throws {
    let world = World(settings: deezer, track: .tune)
    world.app.player.look()
    let playing = try XCTUnwrap(world.app.player.words)
    await until("its words") { !playing.lines.isEmpty }
    await world.find(PretendWeb.link)
    let card = try await world.openedCard()
    world.app.showWords(of: card)
    let words = try XCTUnwrap(world.words)
    world.app.choose { $0.showsTranslation = true }
    // The service is still the same, so the card is too.
    XCTAssertNotNil(card.opening)
    await until("it's translated") { if case .lines = playing.layer { true } else { false } }
    XCTAssertEqual(words.layer, .none)
    XCTAssertEqual(card.opening?.url, PretendWeb.link)
    world.app.choose { $0.service = nil }
    XCTAssertNil(card.service)
    XCTAssertNil(card.opening)
    XCTAssertTrue(world.kept.showsTranslation)
  }

  func testAPageOfTheAppsOwnOpensInTheBrowser() {
    let world = World()
    world.app.openPage("https://example.com/page")
    XCTAssertEqual(world.hands.opened, ["https://example.com/page"])
  }

  func testTheAppsClockCountsMilliseconds() async {
    let clock = SystemClock()
    let began = ContinuousClock.now
    await clock.sleep(ms: 100)
    XCTAssertGreaterThanOrEqual(clock.nowMs, 100)
    let passed = began.duration(to: .now) / .milliseconds(1)
    XCTAssertGreaterThanOrEqual(Double(clock.nowMs), passed.rounded(.down))
  }
}
