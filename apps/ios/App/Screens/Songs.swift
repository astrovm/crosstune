import SwiftUI

/// A cover, or a note where there's none.
struct Cover: View {
  let address: String?
  let size: CGFloat
  @State private var picture: UIImage?

  var body: some View {
    RoundedRectangle(cornerRadius: min(max(size * 0.12, 6), 16), style: .continuous)
      .fill(Shade.high.color)
      .overlay {
        if let picture {
          Image(uiImage: picture).resizable().interpolation(.high).scaledToFill()
        } else {
          Image(systemName: "music.note").font(.system(size: size * 0.4)).foregroundColor(Shade.dim.color)
        }
      }
      .clipShape(RoundedRectangle(cornerRadius: min(max(size * 0.12, 6), 16), style: .continuous))
      .frame(width: size, height: size)
      .accessibilityHidden(true)
      .task(id: address) {
        picture = nil
        if let address { picture = await Pictures.picture(at: address) }
      }
  }
}

/// A title over its artist, each cut to a line.
struct Names: View {
  let title: String
  let artist: String

  var body: some View {
    VStack(alignment: .leading, spacing: 2) {
      Text(title).foregroundColor(Shade.text.color)
      if !artist.isEmpty { Text(artist).font(.subheadline).foregroundColor(Shade.dim.color) }
    }
    .lineLimit(1)
    .frame(maxWidth: .infinity, alignment: .leading)
  }
}

/// Songs to pick from.
struct SongRows: View {
  let songs: [Song]
  let pick: (Song) -> Void

  var body: some View {
    ForEach(Array(songs.enumerated()), id: \.offset) { at, song in
      Button { pick(song) } label: {
        HStack(spacing: 12) {
          Cover(address: song.artwork, size: 48)
          Names(title: song.title, artist: song.artist)
        }
        .padding(.vertical, 6)
        .contentShape(Rectangle())
      }
      .buttonStyle(.plain)
      .accessibilityLabel(song.artist.isEmpty ? song.title : "\(song.title), \(song.artist)")
      .accessibilityIdentifier("song-\(at)")
    }
  }
}
