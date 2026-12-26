import XCTest

@testable import CrosstuneNative

final class SessionTests: XCTestCase {
  private let session = Session(
    id: "apple-music", app: "Apple Music", browser: false, title: "Song", artist: "Singer", album: "Record", url: nil,
    durationMs: nil, positionMs: 1500, playing: true, ad: false,
    can: Session.Can(play: true, next: true, previous: true, seek: false))

  private func json(_ session: Session) throws -> NSDictionary? {
    try JSONSerialization.jsonObject(with: JSONEncoder().encode(session)) as? NSDictionary
  }

  /// The names and the nulls apps/src/native.ts reads.
  func testIsWrittenAsThePageReadsIt() throws {
    XCTAssertEqual(
      try json(session),
      [
        "id": "apple-music", "app": "Apple Music", "browser": false, "title": "Song", "artist": "Singer", "album": "Record",
        "url": NSNull(), "durationMs": NSNull(), "positionMs": 1500, "playing": true, "ad": false,
        "can": ["play": true, "next": true, "previous": true, "seek": false],
      ])
    var known = session
    known.url = "https://example.com"
    known.durationMs = 2000
    known.positionMs = nil
    let written = try json(known)
    XCTAssertEqual(written?["url"] as? String, "https://example.com")
    XCTAssertEqual(written?["durationMs"] as? Int, 2000)
    XCTAssertEqual(written?["positionMs"] as? NSNull, NSNull())
  }

  func testFailuresAndActionsHaveThePagesNames() {
    XCTAssertEqual(
      [Failure.microphoneDenied, .microphoneUnavailable, .musicDenied, .failed].map(\.rawValue),
      ["microphone_denied", "microphone_unavailable", "music_denied", "failed"])
    XCTAssertEqual(["toggle", "next", "previous", "seek", "stop"].map { Action(rawValue: $0) }, [.toggle, .next, .previous, .seek, nil])
  }
}
