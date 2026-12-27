import SwiftUI

/// All the app shows: the first screen with its field, those over it, and what plays at the bottom.
struct Home: View {
  @ObservedObject var app: AppModel
  @ObservedObject var choices: Choices
  @Environment(\.scenePhase) private var phase

  init(app: AppModel) {
    self.app = app
    choices = app.choices
  }

  var body: some View {
    NavigationStack(path: $app.pages) {
      first
        .onGround()
        .navigationTitle("Crosstune")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { tools }
        .searchable(
          text: $app.typed, placement: .navigationBarDrawer(displayMode: .always), prompt: Text(Phrase.spotifyLinkPlaceholder.text)
        )
        .modifier(ToolsStay())
        .onSubmit(of: .search) { app.find(app.typed) }
        .autocorrectionDisabled()
        .navigationDestination(for: AppModel.Page.self) { page in
          switch page {
          case .card(let card): CardPage(app: app, card: card)
          case .words(let words):
            WordsView(words: words, choices: choices, choose: app.choose)
              .onGround()
              .navigationTitle(words.song.title)
              .navigationBarTitleDisplayMode(.inline)
          }
        }
    }
    .safeAreaInset(edge: .bottom, spacing: 0) {
      VStack(spacing: 0) {
        if let said = app.said { PassingWord(says: said.text) }
        PlayerBar(player: app.player, showSong: app.showPlaying)
      }
      .animation(.default, value: app.said)
    }
    // The keyboard goes over the bar, or there would be little left between them.
    .ignoresSafeArea(.keyboard)
    .sheet(isPresented: $app.isInSettings) {
      SettingsPage(app: app, choices: choices).environment(\.tone, choices.now.tone).tint(choices.now.tone.shade.color)
    }
    .environment(\.tone, choices.now.tone)
    .tint(choices.now.tone.shade.color)
    .onOpenURL(perform: app.open)
    .onAppear { choices.now.look.show() }
    .onChange(of: choices.now.look) { $0.show() }
    // iOS stops the app off the screen, and what plays is looked at again once it's back.
    .task(id: phase) { if phase == .active { await app.player.follow() } }
  }

  @ViewBuilder
  private var first: some View {
    switch app.finding {
    case .looking(let isLink): Waiting(says: (isLink ? Phrase.loadingText : .searchButton).text)
    case .listening: ListeningView(stop: app.listen)
    case .songs(let typed, let songs):
      if songs.isEmpty {
        StateView(icon: "magnifyingglass", says: Phrase.songSearchNone.text(typed))
      } else {
        ScrollView {
          LazyVStack(spacing: 0) { SongRows(songs: songs, pick: app.show) }
            .padding(.horizontal, 20)
            .frame(maxWidth: 760)
            .frame(maxWidth: .infinity)
        }
      }
    case .problem(let why, let way):
      StateView(icon: "exclamationmark.circle", says: why.text) {
        if let way {
          Button((way == .openSettings ? Phrase.openSettingsButton : .retryButton).text) { app.leave(by: way) }
            .buttonStyle(MainButton())
            .accessibilityIdentifier("retry")
        }
      }
    case .nothing: WhatPlays(app: app, player: app.player)
    }
  }

  @ToolbarContentBuilder
  private var tools: some ToolbarContent {
    ToolbarItem(placement: .navigationBarLeading) {
      Button { app.isInSettings = true } label: { Image(systemName: "gearshape") }
        .keyboardShortcut(",")
        .accessibilityLabel(Phrase.settingsTitle.text)
        .accessibilityIdentifier("settings")
    }
    ToolbarItemGroup(placement: .navigationBarTrailing) {
      // Its own button of iOS's, so it doesn't ask each time.
      PasteButton(payloadType: Copied.self) { copied in
        guard let text = copied.first?.text else { return }
        Task { @MainActor in app.paste(text) }
      }
      .labelStyle(.iconOnly)
      .buttonBorderShape(.capsule)
      // It would grow with the letters, and the bar cuts what's taller than it.
      .dynamicTypeSize(...DynamicTypeSize.large)
      .accessibilityIdentifier("paste")
      Button(action: app.listen) { Image(systemName: app.finding == .listening ? "stop.fill" : "waveform") }
        .keyboardShortcut("l")
        .accessibilityLabel((app.finding == .listening ? Phrase.lyricsStopListening : .recognizeButton).text)
        .accessibilityIdentifier("listen")
    }
  }
}

/// Leaves the buttons at the top while the field is used. Where iOS hides them, an iPad has no other way back to them.
private struct ToolsStay: ViewModifier {
  func body(content: Content) -> some View {
    if #available(iOS 17.1, *) { content.searchPresentationToolbarBehavior(.avoidHidingContent) } else { content }
  }
}

/// The words of what plays, or how to have them. It's apart from the rest, which isn't made again each time the player is
/// looked at: a menu that's open would lose a touch.
private struct WhatPlays: View {
  let app: AppModel
  @ObservedObject var player: Player

  var body: some View {
    if let words = player.words {
      WordsView(words: words, choices: app.choices, choose: app.choose).id(ObjectIdentifier(words))
    } else {
      switch player.access {
      case .allowed:
        if player.playing == nil {
          StateView(icon: "music.note", says: Phrase.askFollowGets.text)
        } else {
          // What plays names no song.
          StateView(icon: "text.magnifyingglass", says: Phrase.lyricsNone.text)
        }
      case .notAsked:
        StateView(icon: "music.note", title: Phrase.followHelpTitle.text, says: Phrase.playerFollowAllow.text) {
          Button(Phrase.followTurnOn.text) { Task { await player.turnOn() } }
            .buttonStyle(MainButton())
            .accessibilityIdentifier("turn-on")
        }
      case .refused:
        StateView(icon: "music.note", title: Phrase.followHelpTitle.text, says: Phrase.playerFollowAllow.text) {
          Button(Phrase.openSettingsButton.text, action: app.openSettings)
            .buttonStyle(MainButton())
            .accessibilityIdentifier("allow")
        }
      }
    }
  }
}

/// Something said for a moment, over the bottom of the screen.
private struct PassingWord: View {
  let says: String

  var body: some View {
    Text(says)
      .font(.subheadline.weight(.medium))
      .padding(.horizontal, 18)
      .padding(.vertical, 10)
      .foregroundColor(Shade.ground.color)
      .background(Shade.text.color, in: Capsule())
      .padding(8)
      .transition(.opacity)
      .accessibilityIdentifier("said")
      .onAppear { UIAccessibility.post(notification: .announcement, argument: says) }
  }
}

/// What was copied: a text, or an address that an app copied as nothing else.
private struct Copied: Transferable {
  let text: String

  static var transferRepresentation: some TransferRepresentation {
    ProxyRepresentation(importing: { (text: String) in Copied(text: text) })
    ProxyRepresentation(importing: { (address: URL) in Copied(text: address.absoluteString) })
  }
}
