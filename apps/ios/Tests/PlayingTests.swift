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
    XCTAssertTrue(tune.isASong)
    var nothing = session(" ")
    nothing.artist = ""
    XCTAssertNil(Playing(nothing, after: tune, nowMs: 0))
    // One without an artist can't be looked for, but it plays, so it has its name and its buttons.
    var nameless = session(" Track 01 ")
    nameless.artist = ""
    let track = try playing(nameless)
    XCTAssertFalse(track.isASong)
    XCTAssertEqual([track.song.title, track.song.artist, track.song.album], ["Track 01", "", "Record"])
    XCTAssertEqual(track.song.lengthMs, 200_000)
  }

  func testPlaysASongAsLongAsItsPlayerSaysNow() throws {
    let song = { (lengthMs: UInt64?) in
      var song = songNamed(title: "Tune", artist: "Singer")
      song.lengthMs = lengthMs
      return song
    }
    var corrected = session()
    corrected.lengthMs = 202_000
    let first = try playing(session())
    let now = try playing(corrected, after: first)
    XCTAssertTrue(first.plays(song(198_000)))
    // The song shown is still the first said, and not what it's told by.
    XCTAssertEqual(now.song.lengthMs, 200_000)
    XCTAssertEqual(now.songNow.lengthMs, 202_000)
    XCTAssertEqual(now.songNow.title, "Tune")
    XCTAssertTrue(now.plays(song(204_000)))
    XCTAssertFalse(now.plays(song(198_000)))
    XCTAssertTrue(now.plays(song(nil)))
    XCTAssertFalse(now.plays(songNamed(title: "Other", artist: "Singer")))
    // Once it says none, the one it said counts.
    corrected.lengthMs = nil
    let silent = try playing(corrected, after: first)
    XCTAssertFalse(silent.plays(song(300_000)))
    XCTAssertEqual(silent.songNow, silent.song)
    let corrects = try playing(corrected, after: now)
    XCTAssertEqual(corrects.song.lengthMs, 200_000)
    XCTAssertEqual(corrects.songNow.lengthMs, 202_000)
    XCTAssertFalse(try playing(corrected, after: corrects).plays(song(198_000)))
    // But not another song's.
    corrected.title = "Other"
    XCTAssertNil(try playing(corrected, after: now).songNow.lengthMs)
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

  func testAPausedSongStaysWhereItIs() throws {
    let paused = try playing(session(isPlaying: false))
    XCTAssertEqual(try playing(session(isPlaying: false), after: paused, at: 1_000), paused)
    let moved = try playing(session(at: 60_000, isPlaying: false), after: paused, at: 1_000)
    XCTAssertEqual(moved.place, Place(positionMs: 60_000, atMs: 1_000, speed: 1, playing: false))
  }

  func testASongWhoseLengthIsCorrectedIsStillTheSame() throws {
    let before = try playing(session())
    func after(_ change: (inout Session) -> Void) throws -> Playing {
      var session = session(at: 51_000)
      change(&session)
      return try playing(session, after: before, at: 1_000)
    }
    let corrected = try after { $0.lengthMs = 200_400 }
    XCTAssertEqual(corrected.song, before.song)
    XCTAssertEqual(corrected.place, before.place)
    XCTAssertEqual(corrected.session.lengthMs, 200_400)
    XCTAssertEqual(try after { $0.lengthMs = nil }.song, before.song)
    // Another edition of it, or another song.
    XCTAssertEqual(try after { $0.lengthMs = 260_000 }.song.lengthMs, 260_000)
    XCTAssertEqual(try after { $0.album = "Hits" }.song.album, "Hits")
    XCTAssertEqual(try after { $0.title = "Other" }.song.title, "Other")
    // Words found without a length may not be the right ones.
    var unknown = session()
    unknown.lengthMs = nil
    XCTAssertEqual(try playing(session(), after: try playing(unknown)).song.lengthMs, 200_000)
  }

  func testShowsAButtonPressed() throws {
    let tune = try playing(session())
    let paused = tune.toggled(nowMs: 2_000)
    XCTAssertFalse(paused.session.isPlaying)
    XCTAssertEqual(paused.positionMs(nowMs: 9_000), 52_000)
    let on = paused.toggled(nowMs: 9_000)
    XCTAssertEqual(on.positionMs(nowMs: 10_000), 53_000)
    XCTAssertEqual(on.place, Place(positionMs: 52_000, atMs: 9_000, speed: 1, playing: true))
    XCTAssertEqual(tune.moved(toMs: 7_000, nowMs: 500).place, Place(positionMs: 7_000, atMs: 500, speed: 1, playing: true))
    XCTAssertEqual(paused.moved(toMs: 7_000, nowMs: 500).place, Place(positionMs: 7_000, atMs: 500, speed: 1, playing: false))
    XCTAssertNil(try playing(session(at: nil)).toggled(nowMs: 0).place)
  }
}
