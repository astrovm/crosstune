// What a player says it plays, as Session in apps/src/native.ts.

public struct Session: Equatable, Sendable {
  public struct Can: Encodable, Equatable, Sendable {
    public var play: Bool
    public var next: Bool
    public var previous: Bool
    public var seek: Bool
  }

  public var id: String
  public var app: String
  public var browser: Bool
  public var title: String
  public var artist: String
  public var album: String
  public var url: String?
  public var durationMs: Int?
  public var positionMs: Int?
  public var playing: Bool
  public var ad: Bool
  public var can: Can
}

extension Session: Encodable {
  private enum Key: CodingKey {
    case id, app, browser, title, artist, album, url, durationMs, positionMs, playing, ad, can
  }

  /// By hand, as Swift's own leaves a nil out, and the page is told of a null.
  public func encode(to encoder: Encoder) throws {
    var values = encoder.container(keyedBy: Key.self)
    try values.encode(id, forKey: .id)
    try values.encode(app, forKey: .app)
    try values.encode(browser, forKey: .browser)
    try values.encode(title, forKey: .title)
    try values.encode(artist, forKey: .artist)
    try values.encode(album, forKey: .album)
    try values.encode(url, forKey: .url)
    try values.encode(durationMs, forKey: .durationMs)
    try values.encode(positionMs, forKey: .positionMs)
    try values.encode(playing, forKey: .playing)
    try values.encode(ad, forKey: .ad)
    try values.encode(can, forKey: .can)
  }
}

/// A player's buttons, as Action in apps/src/native.ts.
public enum Action: String, Sendable {
  case toggle, next, previous, seek
}

/// Why something couldn't be done, as Failure in apps/src/native.ts names it.
public enum Failure: String, Error, Sendable {
  case microphoneDenied = "microphone_denied"
  case microphoneUnavailable = "microphone_unavailable"
  case musicDenied = "music_denied"
  case failed
}
