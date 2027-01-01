import SwiftUI

/// An item: what it is, where it opens, and its songs when it has some.
struct CardPage: View {
  @ObservedObject var app: AppModel
  @ObservedObject var card: Card
  @Environment(\.horizontalSizeClass) private var width
  @Environment(\.verticalSizeClass) private var height
  /// The least a button is wide, so two go side by side unless the letters are large.
  @ScaledMetric private var tile = 150.0

  private var song: Song { card.item.song }
  /// Whether there's more room beside the cover than under it.
  private var isWide: Bool { width == .regular || height == .compact }

  var body: some View {
    ScrollView {
      VStack(spacing: 24) {
        let parts = isWide ? AnyLayout(HStackLayout(spacing: 32)) : AnyLayout(VStackLayout(spacing: 24))
        parts {
          Cover(address: song.artwork, size: height == .compact ? 180 : 260)
          VStack(spacing: 24) {
            names
            whereTo
          }
          .frame(maxWidth: 460)
        }
        if !song.tracks.isEmpty {
          LazyVStack(alignment: .leading, spacing: 0) { SongRows(songs: song.tracks, pick: app.show) }.frame(maxWidth: 760)
        }
      }
      .padding(24)
      .frame(maxWidth: .infinity)
    }
    .onGround()
    .navigationBarTitleDisplayMode(.inline)
  }

  private var names: some View {
    VStack(spacing: 4) {
      Text(song.title).font(.title2.bold()).accessibilityAddTraits(.isHeader).accessibilityIdentifier("title")
      if !about.isEmpty { Text(about).foregroundColor(Shade.dim.color).accessibilityIdentifier("about") }
    }
    .multilineTextAlignment(.center)
  }

  /// "Artist · Album", with what it is for an album, an artist or a playlist.
  private var about: String {
    let kind: Phrase? =
      switch song.item {
      case .track: nil
      case .album: .typeAlbum
      case .artist: .typeArtist
      case .playlist: .typePlaylist
      }
    return [kind?.text, song.artist, song.album].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
  }

  @ViewBuilder
  private var whereTo: some View {
    VStack(spacing: 12) {
      if let service = card.service {
        if card.isMissing { offers(service) } else { opens(service) }
      } else {
        Menu {
          Services(now: nil) { service in app.choose { $0.service = service } }
        } label: {
          Label(Phrase.chooseAppButton.text, systemImage: "chevron.down").frame(maxWidth: .infinity)
        }
        .menuStyle(.button)
        .buttonStyle(MainButton())
        .accessibilityIdentifier("choose")
      }
      LazyVGrid(columns: [GridItem(.adaptive(minimum: tile), spacing: 8)], spacing: 8) {
        if card.service != nil {
          Menu {
            Services(now: card.service, pick: card.open(in:))
          } label: {
            Label(Phrase.chooseAppButton.text, systemImage: "square.grid.2x2")
          }
          .menuStyle(.button)
          .accessibilityIdentifier("more")
        }
        if song.item == .track {
          Button { app.showWords(of: card) } label: { Label(Phrase.lyricsButton.text, systemImage: "text.quote") }
            .accessibilityIdentifier("words")
        }
        // Neither moves the others as the link is found.
        Button { app.copyLink(of: card) } label: { Label(Phrase.copyLinkButton.text, systemImage: "doc.on.doc") }
          .disabled(card.link == nil)
          .accessibilityIdentifier("copy")
        ShareLink(item: card.link ?? "") { Label(Phrase.shareLinkButton.text, systemImage: "square.and.arrow.up") }
          .disabled(card.link == nil)
          .accessibilityIdentifier("share")
      }
      .buttonStyle(OtherButton())
    }
  }

  private func opens(_ service: Service) -> some View {
    Button { card.open(in: service) } label: {
      HStack(spacing: 8) {
        Text(Phrase.openInCustom.text(serviceLabel(service: service)))
        if card.opens { ProgressView() } else { Image(systemName: "arrow.up.forward").accessibilityHidden(true) }
      }
      .frame(maxWidth: .infinity)
    }
    .buttonStyle(MainButton())
    .accessibilityIdentifier("open")
  }

  /// What to do with one the service doesn't have.
  @ViewBuilder
  private func offers(_ service: Service) -> some View {
    Text(Phrase.notFoundOn.text(serviceLabel(service: service))).accessibilityIdentifier("missing")
    if let source = card.source {
      Button { card.openOriginal() } label: {
        HStack(spacing: 8) {
          Text(Phrase.openInCustom.text(serviceLabel(service: source)))
          Image(systemName: "arrow.up.forward").accessibilityHidden(true)
        }
        .frame(maxWidth: .infinity)
      }
      .buttonStyle(MainButton())
      .accessibilityIdentifier("original")
    }
    Button(Phrase.searchAnyway.text(serviceLabel(service: service))) { card.openSearch() }
      .buttonStyle(OtherButton())
      .accessibilityIdentifier("search")
  }
}

/// Every service, to pick one.
private struct Services: View {
  let now: Service?
  let pick: (Service) -> Void

  var body: some View {
    ForEach(services(), id: \.self) { service in
      Button { pick(service) } label: {
        if service == now { Label(serviceLabel(service: service), systemImage: "checkmark") } else { Text(serviceLabel(service: service)) }
      }
    }
  }
}
