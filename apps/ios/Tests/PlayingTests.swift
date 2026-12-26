import XCTest

@testable import CrosstuneApp

final class PlayingTests: XCTestCase {
  private func session(_ title: String = "Tune", at positionMs: UInt64? = 50_000, isPlaying: Bool = true) -> Session {
    Session(title: title, artist: "Singer", album: "Record", lengthMs: 200_000, positionMs: positionMs, isPlaying: isPlaying)
  }

  private func playing(_ session: Session, after before: Playing? = nil, at nowMs: Int64 = 0) throws -> Playing {
    try XCTUnwrap(Playing(session, after: before, nowMs: nowMs))
  }

  func testTellsOfTheSong() throws {
    let tune = try playing(session())
    XCTAssertEqual([tune.song.title, tune.song.artist, tune.song.album], ["Tune", "Singer", "Record"])
    XCTAssertEqual(tune.song.lengthMs, 200_000)
    var single = session()
    single.album = ""
    XCTAssertNil(try playing(single).song.album)
    var nothing = session("")
    nothing.artist = ""
    XCTAssertNil(Playing(nothing, after: tune, nowMs: 0))
  }

  func testMovesOnByTheClock() throws {
    let tune = try playing(session(), at: 1_000)
    XCTAssertEqual(tune.positionMs(nowMs: 3_000), 52_000)
    XCTAssertEqual(tune.positionMs(nowMs: 0), 50_000)
    XCTAssertEqual(tune.positionMs(nowMs: 999_000), 200_000)
    XCTAssertEqual(try playing(session(isPlaying: false)).positionMs(nowMs: 3_000), 50_000)
    XCTAssertNil(try playing(session(at: nil)).positionMs(nowMs: 3_000))
    var station = session()
    station.lengthMs = nil
    XCTAssertEqual(try playing(station).positionMs(nowMs: 999_000), 1_049_000)
    XCTAssertFalse(try playing(station).canSeek)
    XCTAssertTrue(tune.canSeek)
  }

  func testAPlayersRoundingMovesNothing() throws {
    let before = try playing(session())
    for off: Int64 in [-399, 399] {
      XCTAssertEqual(try playing(session(at: UInt64(51_000 + off)), after: before, at: 1_000).place, before.place, "\(off)")
    }
    for off: Int64 in [-400, 400] {
      let moved = try playing(session(at: UInt64(51_000 + off)), after: before, at: 1_000)
      XCTAssertEqual(moved.place, Place(positionMs: 51_000 + off, atMs: 1_000, speed: 1, playing: true), "\(off)")
    }
  }

  func testAnotherSongOrAPauseTakesThePlayersPlace() throws {
    let before = try playing(session())
    let place = Place(positionMs: 51_001, atMs: 1_000, speed: 1, playing: true)
    XCTAssertEqual(try playing(session("Other", at: 51_001), after: before, at: 1_000).place, place)
    let paused = try playing(session(at: 51_001, isPlaying: false), after: before, at: 1_000)
    XCTAssertEqual(paused.place, Place(positionMs: 51_001, atMs: 1_000, speed: 1, playing: false))
    XCTAssertEqual(try playing(session(at: 51_002), after: paused, at: 1_000).place?.positionMs, 51_002)
    XCTAssertNil(try playing(session(at: nil), after: before, at: 1_000).place)
  }

  func testShowsAButtonPressed() throws {
    let tune = try playing(session())
    let paused = tune.toggled(nowMs: 2_000)
    XCTAssertFalse(paused.session.isPlaying)
    XCTAssertEqual(paused.positionMs(nowMs: 9_000), 52_000)
    let on = paused.toggled(nowMs: 9_000)
    XCTAssertEqual(on.positionMs(nowMs: 10_000), 53_000)
    XCTAssertEqual(tune.moved(toMs: 7_000, nowMs: 500).positionMs(nowMs: 1_000), 7_500)
    XCTAssertEqual(paused.moved(toMs: 7_000, nowMs: 500).positionMs(nowMs: 1_000), 7_000)
    XCTAssertNil(try playing(session(at: nil)).toggled(nowMs: 0).place)
  }
}
