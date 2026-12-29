import Combine
import XCTest

@testable import CrosstuneApp

@MainActor
final class PlayerTests: XCTestCase {
  func testFollowsWhatPlaysEachSecond() async throws {
    let world = World(track: nil)
    let player = world.app.player
    let following = Task { await player.follow() }
    await settle()
    XCTAssertNil(player.playing)
    XCTAssertNil(player.positionMs)
    world.player.track = .tune
    await world.clock.pass(999)
    XCTAssertNil(player.playing)
    await world.clock.pass(1)
    XCTAssertEqual(player.playing?.song.title, "Tune")
    let words = try XCTUnwrap(player.words)
    XCTAssertEqual(words.following, SongWords.Following(place: Place(positionMs: 51_000, atMs: 1_000, speed: 1, playing: true), canSeek: true))
    await world.clock.pass(5_500)
    XCTAssertEqual(player.positionMs, 56_500)
    // The same words follow the same song.
    XCTAssertTrue(player.words === words)
    world.player.track = Track(title: "Other", artist: "Singer", album: "", duration: 0)
    await world.clock.pass(1_000)
    XCTAssertEqual(player.words?.song.title, "Other")
    world.player.track = nil
    await world.clock.pass(1_000)
    XCTAssertNil(player.playing)
    XCTAssertNil(player.words)
    following.cancel()
    await following.value
    world.player.track = .tune
    await world.clock.pass(5_000)
    XCTAssertNil(player.playing)
  }

  func testNobodyWaitsForTheWordsOfTheSongBefore() async throws {
    let world = World(track: .tune)
    world.phone.slowDown("lrclib", byMs: 1_000)
    world.app.player.look()
    let words = try XCTUnwrap(world.app.player.words)
    await until("they're asked for") { world.phone.wasAsked("lrclib") }
    world.player.track = nil
    world.app.player.look()
    // As long as others asked for later take to be found.
    let others = SongWords(song: words.song, tools: world.tools, following: nil) { _, _ in }
    for _ in 1...200 where others.lines.isEmpty {
      await world.clock.pass(100)
      try? await Task.sleep(for: .milliseconds(5))
    }
    XCTAssertFalse(others.lines.isEmpty)
    XCTAssertNil(words.lyrics)
  }

  /// The player can say a little more of its length later on, and another copy is then the one that follows it.
  func testTheWordsAreAsLongAsThePlayerSaysByNow() async throws {
    let copy = { (length: Int, says: String) in
      #"{"trackName":"Tune","artistName":"Singer","duration":\#(length),"syncedLyrics":"[00:10.00] \#(says)\n[00:20.00] More"}"#
    }
    let copies = "[\(copy(197, "Shorter")),\(copy(204, "Longer"))]"
    let world = World(track: nil, answers: [("lrclib.net/api/search?track_name=Tune", copies)] + PretendWeb.answers)
    let tune = { (duration: TimeInterval) in Track(title: "Tune", artist: "Singer", album: "Record", duration: duration) }
    world.player.track = tune(200)
    world.app.player.look()
    let words = try XCTUnwrap(world.app.player.words)
    await until("the shorter") { words.lines.first?.text == "Shorter" && words.isFollowing }
    world.player.track = tune(202.5)
    world.app.player.look()
    XCTAssertTrue(world.app.player.words === words)
    XCTAssertEqual(words.song.lengthMs, 202_500)
    await until("the longer") { words.lines.first?.text == "Longer" && words.isFollowing }
    // No longer saying, it's the same song.
    world.player.track = tune(0)
    world.app.player.look()
    XCTAssertEqual(words.lines.first?.text, "Longer")
  }

  func testATrackWithNoArtistHasItsButtonsAndNothingLookedFor() async {
    let world = World(track: Track(title: "Track 01", artist: "", album: "", duration: 200))
    let player = world.app.player
    player.look()
    XCTAssertEqual(player.playing?.song.title, "Track 01")
    XCTAssertNil(player.words)
    player.press(.toggle)
    XCTAssertEqual(player.playing?.session.isPlaying, false)
    player.seek(toMs: 90_000, in: songNamed(title: "Track 01", artist: ""))
    XCTAssertEqual(world.player.pressed, ["pause", "seek 90.0"])
    await settle()
    XCTAssertEqual(world.phone.asked, 0)
    XCTAssertNil(player.cover)
    world.player.track = .tune
    player.look()
    XCTAssertNotNil(player.words)
  }

  func testHasACoverOnceThereIsOne() async {
    let world = World(track: .tune, answers: [("api.deezer.com/search", Self.covered)])
    world.app.player.look()
    XCTAssertNil(world.app.player.cover)
    await until("a cover") { world.app.player.cover != nil }
    world.app.showPlaying()
    XCTAssertEqual(world.card?.item.song.artwork, world.app.player.cover)
    world.player.track?.title = "Other"
    world.app.player.look()
    XCTAssertNil(world.app.player.cover)
  }

  #if canImport(UIKit)
    /// What's on the screen is made again each time something is told, and a menu that's open with it.
    func testTellsOnlyOfWhatChanged() async {
      let world = World(track: .tune)
      world.player.isPlaying = false
      let player = world.app.player
      player.look()
      // It's told of too, whenever it comes.
      await until("a cover") { player.cover != nil }
      var told = 0
      let listening = player.objectWillChange.sink { told += 1 }
      await world.clock.pass(1_000)
      player.look()
      XCTAssertEqual(told, 0)
      world.player.track = nil
      player.look()
      XCTAssertGreaterThan(told, 0)
      listening.cancel()
    }
  #endif

  func testACoverThatComesLateIsNotTheNextSongs() async {
    let world = World(track: .tune)
    world.phone.slowDown("q=Tune", byMs: 2_000)
    world.app.player.look()
    await until("it's asked for") { world.phone.asked > 0 }
    world.player.track?.title = "Heard"
    world.app.player.look()
    await until("a cover") { world.app.player.cover != nil }
    let cover = world.app.player.cover
    await world.clock.pass(2_000)
    try? await Task.sleep(for: .milliseconds(200))
    XCTAssertEqual(world.app.player.cover, cover)
  }

  private static let covered = """
    {"data":[{"id":1,"title":"Tune","duration":200,"link":"https://www.deezer.com/track/1","artist":{"name":"Singer"},
    "album":{"title":"Record","cover_xl":"https://cdn-images.dzcdn.net/images/cover/1/1000x1000.jpg",
    "cover_big":"https://cdn-images.dzcdn.net/images/cover/1/500x500.jpg"}}]}
    """

  func testAsksOnlyWhenItsTurnedOn() async {
    let world = World(access: .notAsked, track: .tune)
    let player = world.app.player
    player.look()
    XCTAssertEqual(player.access, .notAsked)
    XCTAssertNil(player.playing)
    world.player.answer = .refused
    await player.turnOn()
    XCTAssertEqual(player.access, .refused)
    XCTAssertNil(player.playing)
    world.player.answer = .allowed
    await player.turnOn()
    XCTAssertEqual(player.access, .allowed)
    XCTAssertNotNil(player.playing)
  }

  func testAButtonShowsBeforeThePlayerSaysSo() async throws {
    let world = World(track: .tune)
    let player = world.app.player
    player.press(.toggle)
    XCTAssertEqual(world.player.pressed, [])
    player.look()
    player.press(.toggle)
    XCTAssertEqual(player.playing?.session.isPlaying, false)
    XCTAssertEqual(player.words?.following?.place.playing, false)
    player.press(.next)
    player.press(.previous)
    XCTAssertEqual(player.playing?.session.isPlaying, false)
    player.press(.seek(toMs: 90_000))
    XCTAssertEqual(player.positionMs, 90_000)
    XCTAssertEqual(player.words?.following?.place.positionMs, 90_000)
    XCTAssertEqual(world.player.pressed, ["pause", "next", "previous", "seek 90.0"])
  }

  func testALinePlaysFromWhereItsSung() async throws {
    let world = World(track: .tune)
    world.app.player.look()
    let words = try XCTUnwrap(world.app.player.words)
    await until("its words") { !words.lines.isEmpty }
    words.play(from: words.lines[9])
    XCTAssertEqual(world.player.pressed, ["seek 76.0"])
    XCTAssertEqual(words.lit?.line, 9)
  }

  func testASongWhoseLengthWasCorrectedIsHeldAsLongAsItIs() throws {
    let tune = { (duration: TimeInterval) in Track(title: "Tune", artist: "Singer", album: "Record", duration: duration) }
    let world = World(track: tune(200))
    let player = world.app.player
    player.look()
    world.player.track = tune(202)
    player.look()
    let held = try XCTUnwrap(player.playing?.songNow)
    // Another recording of it plays by the time it's let go.
    world.player.track = tune(198)
    player.seek(toMs: 90_000, in: held)
    XCTAssertEqual(world.player.pressed, [])
    world.player.track = tune(204)
    player.seek(toMs: 90_000, in: held)
    XCTAssertEqual(world.player.pressed, ["seek 90.0"])
  }

  func testASongThatsOverIsNotMoved() async throws {
    let world = World(track: .tune)
    let player = world.app.player
    player.look()
    let song = try XCTUnwrap(player.playing?.song)
    let words = try XCTUnwrap(player.words)
    await until("its words") { !words.lines.isEmpty }
    // The player went on to the next one, and nobody has looked yet.
    world.player.track = Track(title: "Other", artist: "Singer", album: "Record", duration: 200)
    words.play(from: words.lines[9])
    player.seek(toMs: 90_000, in: song)
    XCTAssertEqual(world.player.pressed, [])
    XCTAssertEqual(player.playing?.song.title, "Other")
    world.player.track = nil
    player.seek(toMs: 90_000, in: song)
    XCTAssertEqual(world.player.pressed, [])
    world.player.track = .tune
    player.seek(toMs: 90_000, in: song)
    XCTAssertEqual(world.player.pressed, ["seek 90.0"])
    XCTAssertEqual(player.positionMs, 90_000)
    // It's the same song when the player says something else of it.
    world.player.track = Track(title: "Tune", artist: "Singer", album: "Best of", duration: 200.4)
    player.seek(toMs: 60_000, in: song)
    XCTAssertEqual(world.player.pressed, ["seek 90.0", "seek 60.0"])
    // Held while the player stopped saying how long it is, the slider has nowhere to go.
    world.player.track = Track(title: "Tune", artist: "Singer", album: "Best of", duration: 0)
    player.seek(toMs: 30_000, in: song)
    XCTAssertEqual(player.playing?.song.title, "Tune")
    XCTAssertEqual(world.player.pressed, ["seek 90.0", "seek 60.0"])
  }

  /// The next song starts with the slider still held in the one before.
  func testAPlaceHeldInOneSongIsNoneOfAnother() throws {
    let held = HeldPlace()
    let (tune, other) = (songNamed(title: "Tune", artist: "Singer"), songNamed(title: "Other", artist: "Singer"))
    XCTAssertNil(held.at(in: tune))
    XCTAssertNil(held.letGo())
    held.move(to: 0.25, in: tune)
    XCTAssertEqual(held.at(in: tune), 0.25)
    XCTAssertNil(held.at(in: other))
    held.move(to: 0.5, in: other)
    XCTAssertEqual(held.at(in: tune), 0.5)
    XCTAssertNil(held.at(in: other))
    let place = try XCTUnwrap(held.letGo())
    XCTAssertEqual(place.song, tune)
    XCTAssertEqual(place.at, 0.5)
    XCTAssertNil(held.at(in: tune))
    held.move(to: 0.75, in: other)
    XCTAssertEqual(held.at(in: other), 0.75)
  }
}
