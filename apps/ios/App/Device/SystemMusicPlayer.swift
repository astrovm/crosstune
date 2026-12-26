import MediaPlayer

/// The Music app's own player. Each poll asks it for the song, the state and the time, and never for the artwork.
@MainActor
final class SystemMusicPlayer: MusicPlayer {
  /// Made at the first use, which comes after the person allowed it: iOS may ask as soon as it's made.
  private lazy var player: MPMusicPlayerController = {
    let player = MPMusicPlayerController.systemMusicPlayer
    // Without it, the state stays as it was when the player was made.
    player.beginGeneratingPlaybackNotifications()
    return player
  }()

  var access: AppleMusic.Access {
    switch MPMediaLibrary.authorizationStatus() {
    case .authorized: .allowed
    case .notDetermined: .notAsked
    default: .refused
    }
  }

  func ask() async {
    _ = await MPMediaLibrary.requestAuthorization()
  }

  var track: Track? {
    player.nowPlayingItem.map {
      Track(title: $0.title ?? "", artist: $0.artist ?? "", album: $0.albumTitle ?? "", duration: $0.playbackDuration)
    }
  }

  var position: TimeInterval { player.currentPlaybackTime }
  var isPlaying: Bool { player.playbackState == .playing }
  var isAtFirst: Bool { player.indexOfNowPlayingItem == 0 }
  func play() { player.play() }
  func pause() { player.pause() }
  func next() { player.skipToNextItem() }
  func previous() { player.skipToPreviousItem() }
  func restart() { player.skipToBeginning() }
  func seek(to seconds: TimeInterval) { player.currentPlaybackTime = seconds }
}
