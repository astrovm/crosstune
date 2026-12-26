import Foundation

/// What Apple Music plays, and its buttons. It's the only player iOS lets another app see.
@MainActor
public final class AppleMusic {
  private static let id = "apple-music"

  private let player: any MusicPlayer
  /// iOS asking the person. What's asked for meanwhile waits for the same answer.
  private var asking: Task<Bool, Never>?

  init(player: any MusicPlayer) {
    self.player = player
  }

  /// The song, playing or paused; none when there's none. The first call asks the person, and throws `musicDenied`
  /// when they say no, as every later one does.
  public func sessions() async throws -> [Session] {
    try await askOnce()
    guard let track = player.track else { return [] }
    let durationMs = milliseconds(track.duration).flatMap { $0 > 0 ? $0 : nil }
    return [
      Session(
        id: Self.id, app: "Apple Music", browser: false, title: track.title, artist: track.artist, album: track.album,
        url: nil, durationMs: durationMs, positionMs: milliseconds(player.position), playing: player.isPlaying, ad: false,
        // A live station has no length, and nowhere to seek to.
        can: Session.Can(play: true, next: true, previous: true, seek: durationMs != nil)
      )
    ]
  }

  public func control(_ id: String, _ action: Action, positionMs: Double? = nil) async throws {
    guard id == Self.id else { throw Failure.failed }
    try await askOnce()
    switch action {
    case .toggle:
      if player.isPlaying { player.pause() } else { player.play() }
    case .next:
      player.next()
    case .previous:
      // At the first song of the queue, iOS takes "previous" as the end of it and stops the music.
      if player.isAtFirst { player.restart() } else { player.previous() }
    case .seek:
      guard let positionMs, positionMs.isFinite else { throw Failure.failed }
      player.seek(to: max(positionMs, 0) / 1000)
    }
  }

  private func askOnce() async throws {
    if let allowed = player.isAllowed {
      guard allowed else { throw Failure.musicDenied }
      return
    }
    let answer = asking ?? Task { await player.ask() }
    asking = answer
    let allowed = await answer.value
    asking = nil
    guard allowed else { throw Failure.musicDenied }
  }

  /// Nothing for the not-a-number a player gives when it doesn't know.
  private func milliseconds(_ seconds: TimeInterval) -> Int? {
    seconds >= 0 && seconds.isFinite ? Int((seconds * 1000).rounded()) : nil
  }
}

/// What `AppleMusic` needs of iOS, so its tests can do without a phone.
@MainActor
protocol MusicPlayer: Sendable {
  /// What the person answered, nil when they weren't asked yet.
  var isAllowed: Bool? { get }
  func ask() async -> Bool
  var track: Track? { get }
  var position: TimeInterval { get }
  var isPlaying: Bool { get }
  /// Whether it's the first song of the queue.
  var isAtFirst: Bool { get }
  func play()
  func pause()
  func next()
  func previous()
  func restart()
  func seek(to seconds: TimeInterval)
}

struct Track {
  var title: String
  var artist: String
  var album: String
  var duration: TimeInterval
}
