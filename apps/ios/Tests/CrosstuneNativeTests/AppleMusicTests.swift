import XCTest

@testable import CrosstuneNative

@MainActor
private final class FakePlayer: MusicPlayer {
  var isAllowed: Bool?
  var answer = true
  var asked = 0
  var track: Track? = Track(title: "Song", artist: "Singer", album: "Record", duration: 200.0004)
  var position: TimeInterval = 12.3456
  var isPlaying = true
  var isAtFirst = false
  var did: [String] = []

  init(isAllowed: Bool? = true) { self.isAllowed = isAllowed }

  func ask() async -> Bool {
    asked += 1
    // The person takes their time, and what's asked for meanwhile gets its turn.
    try? await Task.sleep(for: .milliseconds(30))
    isAllowed = answer
    return answer
  }
  func play() { did.append("play") }
  func pause() { did.append("pause") }
  func next() { did.append("next") }
  func previous() { did.append("previous") }
  func restart() { did.append("restart") }
  func seek(to seconds: TimeInterval) { did.append("seek \(seconds)") }
}

/// What `work` throws, nil when it doesn't.
@MainActor
func failure(of work: () async throws -> Void) async -> Failure? {
  do {
    try await work()
    return nil
  } catch {
    return error as? Failure
  }
}

@MainActor
final class AppleMusicTests: XCTestCase {
  func testTellsOfTheSong() async throws {
    let sessions = try await AppleMusic(player: FakePlayer()).sessions()
    XCTAssertEqual(
      sessions,
      [
        Session(
          id: "apple-music", app: "Apple Music", browser: false, title: "Song", artist: "Singer", album: "Record", url: nil,
          durationMs: 200_000, positionMs: 12_346, playing: true, ad: false,
          can: Session.Can(play: true, next: true, previous: true, seek: true))
      ])
  }

  func testTellsOfAPausedSong() async throws {
    let player = FakePlayer()
    player.isPlaying = false
    let playing = try await AppleMusic(player: player).sessions().map(\.playing)
    XCTAssertEqual(playing, [false])
  }

  func testHasNoSessionWithNoSong() async throws {
    let player = FakePlayer()
    player.track = nil
    let sessions = try await AppleMusic(player: player).sessions()
    XCTAssertEqual(sessions, [])
  }

  func testAStationHasNoLengthNorSeeking() async throws {
    for unknown in [0, .nan, -1, .infinity] {
      let player = FakePlayer()
      player.track?.duration = unknown
      player.position = unknown
      let told = try await AppleMusic(player: player).sessions()
      XCTAssertEqual(told.map(\.durationMs), [nil], "\(unknown)")
      XCTAssertEqual(told.map(\.positionMs), [unknown == 0 ? 0 : nil], "\(unknown)")
      XCTAssertEqual(told.map(\.can), [Session.Can(play: true, next: true, previous: true, seek: false)], "\(unknown)")
    }
  }

  func testAsksOnceForAllThatWait() async throws {
    let player = FakePlayer(isAllowed: nil)
    let music = AppleMusic(player: player)
    async let first = music.sessions()
    async let second = music.sessions()
    let counts = try await [first.count, second.count]
    XCTAssertEqual(counts, [1, 1])
    XCTAssertEqual(player.asked, 1)
    _ = try await music.sessions()
    XCTAssertEqual(player.asked, 1)
  }

  func testSaysWhenThePersonSaidNo() async {
    let player = FakePlayer(isAllowed: nil)
    player.answer = false
    let music = AppleMusic(player: player)
    for _ in 1...2 {
      let refused = await failure { _ = try await music.sessions() }
      XCTAssertEqual(refused, .musicDenied)
    }
    let control = await failure { try await music.control("apple-music", .toggle) }
    XCTAssertEqual(control, .musicDenied)
    XCTAssertEqual(player.asked, 1)
    XCTAssertEqual(player.did, [])
  }

  func testPressesTheButtons() async throws {
    let player = FakePlayer()
    let music = AppleMusic(player: player)
    try await music.control("apple-music", .toggle)
    player.isPlaying = false
    try await music.control("apple-music", .toggle)
    try await music.control("apple-music", .next)
    try await music.control("apple-music", .previous)
    player.isAtFirst = true
    try await music.control("apple-music", .previous)
    try await music.control("apple-music", .seek, positionMs: 61_500)
    try await music.control("apple-music", .seek, positionMs: -5)
    XCTAssertEqual(player.did, ["pause", "play", "next", "previous", "restart", "seek 61.5", "seek 0.0"])
  }

  func testDoesNothingItWasNotAskedRight() async {
    let player = FakePlayer()
    let music = AppleMusic(player: player)
    let otherPlayer = await failure { try await music.control("spotify", .toggle) }
    let nowhere = await failure { try await music.control("apple-music", .seek) }
    let notANumber = await failure { try await music.control("apple-music", .seek, positionMs: .nan) }
    XCTAssertEqual([otherPlayer, nowhere, notANumber], [.failed, .failed, .failed])
    XCTAssertEqual(player.did, [])
  }
}
