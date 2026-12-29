import XCTest

@testable import CrosstuneApp

@MainActor
final class AppleMusicTests: XCTestCase {
  private func player(_ access: AppleMusic.Access = .allowed, track: Track? = .tune, at seconds: Double = 12.3456) -> PretendPlayer {
    PretendPlayer(access: access, track: track, at: seconds, clock: HandClock())
  }

  func testTellsOfTheSong() {
    let player = player()
    player.track?.duration = 200.0004
    var tune = Session(title: "Tune", artist: "Singer", album: "Record", lengthMs: 200_000, positionMs: 12_346, isPlaying: true)
    XCTAssertEqual(AppleMusic(player: player).session, tune)
    player.isPlaying = false
    tune.isPlaying = false
    XCTAssertEqual(AppleMusic(player: player).session, tune)
    player.track = nil
    XCTAssertNil(AppleMusic(player: player).session)
  }

  func testAStationHasNoLength() {
    for unknown in [0, .nan, -1, 1e9, .infinity, 1e300] {
      let player = player(at: unknown)
      player.track?.duration = unknown
      let session = AppleMusic(player: player).session
      XCTAssertNotNil(session)
      XCTAssertNil(session?.lengthMs, "\(unknown)")
      XCTAssertEqual(session?.positionMs, unknown == 0 ? 0 : nil, "\(unknown)")
    }
  }

  func testTheShortestSoundHasALength() {
    let player = player()
    player.track?.duration = 0.001
    XCTAssertEqual(AppleMusic(player: player).session?.lengthMs, 1)
  }

  func testSeesNothingItWasNotAllowedTo() {
    for access in [AppleMusic.Access.notAsked, .refused] {
      let player = player(access)
      let music = AppleMusic(player: player)
      XCTAssertNil(music.session)
      music.press(.toggle)
      XCTAssertEqual(player.pressed, [])
    }
  }

  func testPressesTheButtons() {
    let player = player()
    let music = AppleMusic(player: player)
    for action in [Action.toggle, .toggle, .next, .previous] { music.press(action) }
    player.isAtFirst = true
    music.press(.previous)
    music.press(.seek(toMs: 61_500))
    XCTAssertEqual(player.pressed, ["pause", "play", "next", "previous", "restart", "seek 61.5"])
  }
}
