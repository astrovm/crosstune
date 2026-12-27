import Foundation

/// What a player says it plays.
struct Session: Equatable {
  var title: String
  var artist: String
  var album: String
  /// None for a live station, which has nowhere to seek to either.
  var lengthMs: UInt64?
  var positionMs: UInt64?
  var isPlaying: Bool
}

/// A player's buttons.
enum Action: Equatable {
  case toggle, next, previous
  case seek(toMs: UInt64)
}

/// The song a player plays, and where in it, followed from one look at the player to the next.
struct Playing: Equatable {
  /// A player's place that is off by less than this from where it was going is the same: they round it, each their own way.
  private static let samePlaceMs: Int64 = 400

  private(set) var session: Session
  let song: Song
  /// Whether it's a song whose words and links can be looked for. One without an artist, or a station, only has its name shown.
  let isASong: Bool
  /// How long the player last said the song is. It can stop saying so.
  private let lengthMs: UInt64?
  /// None when the player doesn't say.
  private(set) var place: Place?

  /// Nothing for what has no name.
  init?(_ session: Session, after before: Playing?, nowMs: Int64) {
    let known = songPlayed(title: session.title, artist: session.artist)
    isASong = known != nil
    guard var song = known ?? Self.named(session) else { return nil }
    if song.album == nil, !session.album.isEmpty { song.album = session.album }
    song.lengthMs = session.lengthMs
    // It can say a little more or less of its length later on, and the words shown are still its.
    if let shown = before?.song, shown.lengthMs != nil, shown.album == song.album, isSameRecording(one: shown, other: song) { song = shown }
    lengthMs = session.lengthMs ?? (before?.song == song ? before?.lengthMs : nil)
    self.session = session
    self.song = song
    place = session.positionMs.map { Place(positionMs: Int64($0), atMs: nowMs, speed: 1, playing: session.isPlaying) }
    if let before, before.song == song, before.session.isPlaying == session.isPlaying,
      let going = before.positionMs(nowMs: nowMs), let said = place?.positionMs, abs(going - said) < Self.samePlaceMs
    {
      place = before.place
    }
  }

  private static func named(_ session: Session) -> Song? {
    let title = session.title.trimmingCharacters(in: .whitespacesAndNewlines)
    return title.isEmpty ? nil : songNamed(title: title, artist: session.artist)
  }

  /// The song, as long as the player last said it is.
  var songNow: Song {
    var now = song
    now.lengthMs = lengthMs
    return now
  }

  /// Whether it's this song, as long as the player last said it is.
  func plays(_ other: Song) -> Bool { isSameRecording(one: songNow, other: other) }

  var canSeek: Bool { session.lengthMs != nil }

  func positionMs(nowMs: Int64) -> Int64? {
    guard let place else { return nil }
    let position = place.positionMs + (place.playing ? max(nowMs - place.atMs, 0) : 0)
    return session.lengthMs.map { min(position, Int64($0)) } ?? position
  }

  /// The same song from another place in it, until the player says so itself.
  func moved(toMs position: UInt64, nowMs: Int64) -> Playing {
    var moved = self
    moved.place = Place(positionMs: Int64(position), atMs: nowMs, speed: 1, playing: session.isPlaying)
    return moved
  }

  /// The same song paused or playing, until the player says so itself.
  func toggled(nowMs: Int64) -> Playing {
    var toggled = self
    toggled.session.isPlaying.toggle()
    toggled.place = positionMs(nowMs: nowMs).map {
      Place(positionMs: $0, atMs: nowMs, speed: 1, playing: toggled.session.isPlaying)
    }
    return toggled
  }
}
