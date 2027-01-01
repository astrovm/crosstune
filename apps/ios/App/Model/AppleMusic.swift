import Foundation

/// What Apple Music plays, and its buttons. It's the only player iOS lets another app see.
@MainActor
final class AppleMusic {
  /// What the person answered when they were asked.
  enum Access {
    case notAsked, allowed, refused
  }

  private let player: any MusicPlayer

  init(player: any MusicPlayer) {
    self.player = player
  }

  var access: Access { player.access }

  func ask() async {
    await player.ask()
  }

  /// The song, playing or paused; none when there's none, or it can't be seen.
  var session: Session? {
    guard access == .allowed, let track = player.track else { return nil }
    return Session(
      title: track.title, artist: track.artist, album: track.album,
      lengthMs: milliseconds(track.duration).flatMap { $0 > 0 ? $0 : nil }, positionMs: milliseconds(player.position),
      isPlaying: player.isPlaying)
  }

  func press(_ action: Action) {
    guard access == .allowed else { return }
    switch action {
    case .toggle:
      if player.isPlaying { player.pause() } else { player.play() }
    case .next:
      player.next()
    case .previous:
      // At the first song of the queue, iOS takes "previous" as the end of it and stops the music.
      if player.isAtFirst { player.restart() } else { player.previous() }
    case .seek(let position):
      player.seek(to: Double(position) / 1000)
    }
  }

  /// Nothing for the not-a-number or the endless time a player gives when it doesn't know.
  private func milliseconds(_ seconds: TimeInterval) -> UInt64? {
    (0..<1e9).contains(seconds) ? UInt64((seconds * 1000).rounded()) : nil
  }
}

/// What `AppleMusic` needs of iOS, so its tests can do without a phone.
@MainActor
protocol MusicPlayer {
  var access: AppleMusic.Access { get }
  func ask() async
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
