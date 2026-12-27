import SwiftUI

/// What plays, and its buttons, at the bottom of every screen.
struct PlayerBar: View {
  @ObservedObject var player: Player
  let showSong: () -> Void
  @Environment(\.verticalSizeClass) private var height
  @State private var held = Held()

  /// Where the slider is held, as part of the song it's held in. SwiftUI may tell of it in the middle of an update, where its
  /// own state can't change.
  @MainActor
  private final class Held {
    var place: (song: Song, at: Double)?

    /// Where it's held in a song that plays, which another one's place says nothing of.
    func at(in song: Song) -> Double? {
      place.flatMap { isSameRecording(one: $0.song, other: song) ? $0.at : nil }
    }
  }

  var body: some View {
    if let playing = player.playing { bar(of: playing) }
  }

  private func bar(of playing: Playing) -> some View {
    let isFlat = height == .compact
    let parts = isFlat ? AnyLayout(HStackLayout(spacing: 16)) : AnyLayout(VStackLayout(spacing: 0))
    return parts {
      if let lengthMs = playing.session.lengthMs { slider(playing.songNow, lengthMs).frame(maxWidth: isFlat ? 220 : .infinity) }
      HStack(spacing: 4) {
        name(of: playing.song).disabled(!playing.isASong)
        // The keys the Music app has for them.
        button(.lyricsPreviousSong, "backward.fill", .previous)
          .keyboardShortcut(.leftArrow)
          .accessibilityIdentifier("previous")
        button(playing.session.isPlaying ? .lyricsPause : .lyricsPlay, playing.session.isPlaying ? "pause.fill" : "play.fill", .toggle)
          .keyboardShortcut(.space, modifiers: [])
          .accessibilityIdentifier("play")
        button(.lyricsNextSong, "forward.fill", .next)
          .keyboardShortcut(.rightArrow)
          .accessibilityIdentifier("next")
      }
    }
    .frame(maxWidth: 760)
    .padding(.horizontal, 16)
    .padding(.vertical, 6)
    .frame(maxWidth: .infinity)
    // It's over every screen, so it leaves them room.
    .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    .background(.bar)
    .overlay(alignment: .top) { Divider() }
  }

  private func name(of song: Song) -> some View {
    Button(action: showSong) {
      HStack(spacing: 12) {
        Cover(address: player.cover, size: 44)
        Names(title: song.title, artist: song.artist)
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .accessibilityLabel(song.artist.isEmpty ? song.title : "\(song.title), \(song.artist)")
    .accessibilityIdentifier("playing")
  }

  private func button(_ says: Phrase, _ icon: String, _ action: Action) -> some View {
    Button { player.press(action) } label: { Icon(says: says, name: icon).font(.title3) }
  }

  private func slider(_ song: Song, _ lengthMs: UInt64) -> some View {
    let length = Double(lengthMs)
    let now = held.at(in: song) ?? Double(player.positionMs ?? 0) / length
    let place = Binding(get: { held.at(in: song) ?? now }, set: { held.place = (held.place?.song ?? song, $0) })
    return Slider(value: place, in: 0...1) { isHeld in
      guard !isHeld, let place = held.place else { return }
      held.place = nil
      player.seek(toMs: UInt64(place.at * length), in: place.song)
    }
    // Gone from under the finger, as with nothing left to play, it may never say it was let go of.
    .onDisappear { held.place = nil }
    .controlSize(.mini)
    .accessibilityLabel(song.title)
    .accessibilityValue(Phrase.playerPosition.text(Self.time(now * length), Self.time(length)))
    .accessibilityIdentifier("position")
  }

  /// "3:20".
  private static func time(_ ms: Double) -> String {
    Duration.milliseconds(ms).formatted(.time(pattern: .minuteSecond))
  }
}
