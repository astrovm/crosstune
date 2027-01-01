import Combine
import Foundation

/// What Apple Music plays, followed for as long as the app is on the screen.
@MainActor
final class Player: ObservableObject {
  /// How often it's asked what it plays.
  static let lookEveryMs: UInt64 = 1_000

  @Published private(set) var playing: Playing?
  /// The words of what plays, when it's a song.
  @Published private(set) var words: SongWords?
  /// The address of its cover, once there's one.
  @Published private(set) var cover: String?
  @Published private(set) var access: AppleMusic.Access
  /// What else follows it does so again, each time its place may have changed.
  var moved: () -> Void = {}

  private let tools: Tools
  private var covering: Task<Void, Never>?

  init(tools: Tools) {
    self.tools = tools
    access = tools.music.access
  }

  /// Looks at what plays again and again, until its task is cancelled.
  func follow() async {
    while !Task.isCancelled {
      look()
      await tools.clock.sleep(ms: Self.lookEveryMs)
    }
  }

  /// Asks the person to let the app see what plays, which iOS does only once.
  func turnOn() async {
    await tools.music.ask()
    look()
  }

  func look() {
    // Only what changed is told, as each time it is, what's on the screen is made again.
    if access != tools.music.access { access = tools.music.access }
    let now = tools.music.session.flatMap { Playing($0, after: playing, nowMs: tools.clock.nowMs) }
    if now?.song != playing?.song { change(to: now) }
    if playing != now { playing = now }
    words?.lasts(now?.session.lengthMs)
    words?.follow(following)
    moved()
  }

  private func change(to now: Playing?) {
    covering?.cancel()
    cover = nil
    words?.close()
    let now = now.flatMap { $0.isASong ? $0 : nil }
    words = now.map { now in
      SongWords(song: now.song, tools: tools, following: nil) { [weak self] in self?.seek(toMs: $0, in: $1) }
    }
    guard let song = now?.song else { return }
    covering = Task {
      let cover = await tools.core.cover(song: song)
      if !Task.isCancelled { self.cover = cover }
    }
  }

  var following: SongWords.Following? {
    playing.flatMap { playing in playing.place.map { SongWords.Following(place: $0, canSeek: playing.canSeek) } }
  }

  /// Presses a button, and shows it pressed until the player says so itself.
  func press(_ action: Action) {
    guard let playing else { return }
    let now = tools.clock.nowMs
    switch action {
    case .toggle: self.playing = playing.toggled(nowMs: now)
    case .seek(let position): self.playing = playing.moved(toMs: position, nowMs: now)
    case .next, .previous: break
    }
    words?.follow(following)
    moved()
    tools.music.press(action)
  }

  /// Plays a song from another place in it, unless something else plays by now, or it has no places to go to. The Music app can say
  /// its album or its length a little later.
  func seek(toMs position: UInt64, in song: Song) {
    look()
    if let playing, playing.canSeek, playing.plays(song) { press(.seek(toMs: position)) }
  }

  /// Where in the song it is now.
  var positionMs: Int64? { playing?.positionMs(nowMs: tools.clock.nowMs) }
}

/// Where the slider of a player is held, as part of the song it's held in. SwiftUI may tell of it in the middle of an update,
/// where its own state can't change.
@MainActor
final class HeldPlace {
  private var place: (song: Song, at: Double)?

  /// Where it's held in a song that plays, which another one's place says nothing of.
  func at(in song: Song) -> Double? {
    place.flatMap { isSameRecording(one: $0.song, other: song) ? $0.at : nil }
  }

  /// Moved in a song, it's still of the one it was held in first, whichever plays by now.
  func move(to at: Double, in song: Song) {
    place = (place?.song ?? song, at)
  }

  /// Where it was held, when it was.
  func letGo() -> (song: Song, at: Double)? {
    defer { place = nil }
    return place
  }
}
