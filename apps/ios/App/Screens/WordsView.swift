import SwiftUI

/// A song's words, the line being sung kept in sight.
struct WordsView: View {
  @ObservedObject var words: SongWords
  @ObservedObject var choices: Choices
  let choose: ((inout Settings) -> Void) -> Void
  @Environment(\.verticalSizeClass) private var height

  var body: some View {
    switch words.lyrics {
    case nil: Waiting(says: Phrase.lyricsLoading.text)
    case .some(.none): StateView(icon: "text.magnifyingglass", says: Phrase.lyricsNone.text)
    case .instrumental, .likelyInstrumental: StateView(icon: "music.note", says: Phrase.lyricsInstrumental.text)
    case .unavailable:
      StateView(icon: "exclamationmark.circle", says: Phrase.errorServiceUnavailable.text) {
        Button(action: words.look) { Label.retry }.buttonStyle(MainButton()).accessibilityIdentifier("retry")
      }
    case .found:
      LinesView(words: words, sung: words.sung, choices: choices)
        .safeAreaInset(edge: .top, spacing: 0) { if height != .compact { tools.background(Shade.ground.color.opacity(0.94)) } }
        // There's more room beside the words than over them.
        .overlay(alignment: .topTrailing) { if height == .compact { tools } }
    }
  }

  private var tools: some View {
    WordsTools(
      choices: choices.now, sign: words.readings.sign, hasLatin: words.readings.latin != nil, translation: WordsTools.Translation(words.layer), choose: choose,
      translate: words.translate
    )
    .equatable()
  }
}

/// The lines, made again with each word sung, which what's over them isn't.
private struct LinesView: View {
  /// How far down the line being sung is, as part of the height.
  private static let sungAt = UnitPoint(x: 0.5, y: 0.35)

  @ObservedObject var words: SongWords
  @ObservedObject var sung: SongWords.Sung
  @ObservedObject var choices: Choices
  @Environment(\.verticalSizeClass) private var height
  @Environment(\.accessibilityReduceMotion) private var isStill
  @Environment(\.accessibilityVoiceOverEnabled) private var isHeard

  var body: some View {
    ScrollViewReader { scroll in
      ScrollView {
        lines.background(ScrollWatcher(moved: words.readElsewhere))
      }
      .accessibilityIdentifier("lines")
      .onAppear { bring(sung.brought, with: scroll, glides: false) }
      .onChange(of: sung.brought) { bring($0, with: scroll, glides: !isStill) }
    }
    .modifier(KeepsAwake(isOn: words.isFollowing && sung.following?.place.playing == true))
  }

  private func bring(_ brought: SongWords.Brought?, with scroll: ScrollViewProxy, glides: Bool) {
    guard let line = brought?.line(whenHeard: isHeard) else { return }
    withAnimation(glides ? .easeOut(duration: 0.35) : nil) { scroll.scrollTo(line, anchor: Self.sungAt) }
  }

  private var lines: some View {
    VStack(alignment: .leading, spacing: 14) {
      ForEach(Array(words.lines.enumerated()), id: \.offset) { at, line in
        LineView(
          line: line, over: choices.now.showsReadings ? words.readings.over?[at] : nil, layers: layers(at), lit: sung.lit.flatMap { $0.line == at ? $0 : nil }, isFollowing: words.isFollowing,
          scale: choices.now.wordsScale, play: words.canPlay(from: line) ? { words.play(from: line) } : nil
        )
        .accessibilityIdentifier("line-\(at)")
      }
    }
    .padding(.horizontal, 20)
    // Lying down, the first line starts under the tools, which are over the words there.
    .padding(.top, height == .compact ? 52 : 8)
    // So the last line can come up to its place too.
    .padding(.bottom, 320)
    .frame(maxWidth: 760, alignment: .leading)
    .frame(maxWidth: .infinity)
  }

  /// What's under a line: how it's said in Latin letters, and its translation.
  private func layers(_ at: Int) -> [String] {
    var layers: [String?] = []
    if choices.now.showsLatin, let latin = words.readings.latin { layers.append(latin[at]) }
    if choices.now.showsTranslation, case .lines(let lines) = words.layer { layers.append(lines[at]) }
    return layers.compactMap { $0 }
  }
}

/// What can be chosen of the words. It's only made again when something in it changes, and not with each word sung: a menu
/// that's open would lose a touch.
private struct WordsTools: View, Equatable {
  enum Translation {
    case none, asking, failed, notNeeded

    init(_ layer: SongWords.Layer) {
      switch layer {
      case .none, .lines: self = .none
      case .asking: self = .asking
      case .failed: self = .failed
      case .notNeeded: self = .notNeeded
      }
    }
  }

  let choices: Settings
  /// What the button for the readings over the words shows, when there are some.
  let sign: String?
  let hasLatin: Bool
  let translation: Translation
  let choose: ((inout Settings) -> Void) -> Void
  let translate: () -> Void

  nonisolated static func == (one: Self, other: Self) -> Bool {
    one.choices == other.choices && one.sign == other.sign && one.hasLatin == other.hasLatin && one.translation == other.translation
  }

  var body: some View {
    HStack(spacing: 0) {
      if choices.showsTranslation, translation == .failed {
        Button(action: translate) { Label(Phrase.lyricsTranslationFailed.text, systemImage: "arrow.clockwise").font(.footnote) }
          .accessibilityIdentifier("translate-again")
      }
      Spacer(minLength: 0)
      if choices.showsTranslation, translation == .asking { ProgressView() }
      if let sign {
        tool(Icon(says: .lyricsReadings, name: sign, isLetter: true), isOn: choices.showsReadings) {
          choose { $0.showsReadings.toggle() }
        }
          .accessibilityIdentifier("readings")
      }
      if hasLatin {
        tool(Icon(says: .lyricsRomanized, name: "textformat.abc"), isOn: choices.showsLatin) { choose { $0.showsLatin.toggle() } }
          .accessibilityIdentifier("latin")
      }
      if translation != .notNeeded {
        tool(Icon(says: .lyricsTranslation, name: "character.bubble"), isOn: choices.showsTranslation) {
          choose { $0.showsTranslation.toggle() }
        }
          .accessibilityIdentifier("translate")
      }
      Menu {
        WordsSizes(size: Binding(get: { choices.wordsScale }, set: { size in choose { $0.wordsScale = size } }))
      } label: {
        Icon(says: .lyricsWordsSize, name: "textformat.size")
      }
      .accessibilityIdentifier("size")
    }
    .padding(.horizontal, 12)
  }

  private func tool(_ icon: Icon, isOn: Bool, act: @escaping () -> Void) -> some View {
    Button(action: act) {
      icon
        .background(isOn ? Shade.high.color : .clear, in: RoundedRectangle(cornerRadius: 13).inset(by: 5))
    }
    .accessibilityAddTraits(isOn ? .isSelected : [])
  }
}

/// How large the words can be.
struct WordsSizes: View {
  @Binding var size: Double

  var body: some View {
    Picker(Phrase.lyricsWordsSize.text, selection: $size) {
      ForEach(Settings.wordsScales, id: \.self) { Text($0, format: .percent) }
    }
    .accessibilityIdentifier("words-size")
  }
}

/// One line, with what's under it.
private struct LineView: View {
  let line: Line
  /// The line in parts with their readings over them, when they're shown.
  let over: [[Ruby]]?
  let layers: [String]
  /// How much of it has been sung, when it's the one being sung.
  let lit: Lit?
  let isFollowing: Bool
  let scale: Double
  /// Plays the song from here, when it can.
  let play: (() -> Void)?
  @ScaledMetric(relativeTo: .title2) private var letters = 24.0

  var body: some View {
    if let play { Button(action: play) { text }.buttonStyle(.plain) } else { text }
  }

  private var text: some View {
    VStack(alignment: .leading, spacing: 2) {
      if let over {
        ReadOver(units: over, sung: lit?.parts?.sung.unicodeScalars.count, shade: shade, letters: letters * scale).equatable()
      } else {
        Text(said).font(.system(size: letters * scale, weight: .bold))
      }
      ForEach(Array(layers.enumerated()), id: \.offset) { _, layer in
        Text(layer).font(.system(size: letters * scale * 0.75, weight: .medium)).foregroundColor(Shade.dim.color)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .contentShape(Rectangle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(([line.text] + layers).joined(separator: "\n"))
    .accessibilityAddTraits(lit == nil ? [] : .isSelected)
  }

  /// The line, what's still to be sung of it dimmed when its words are timed.
  private var said: AttributedString {
    func part(_ text: String, _ shade: Shade) -> AttributedString {
      var part = AttributedString(text)
      part.foregroundColor = shade.color
      return part
    }
    if let parts = lit?.parts { return part(parts.sung, .text) + part(parts.left, .dim) }
    return part(line.text, shade)
  }

  private var shade: Shade { isFollowing && lit == nil ? .dim : .text }
}

/// Keeps the screen on while someone reads what's sung, without touching it.
private struct KeepsAwake: ViewModifier {
  /// Those that keep it on. One page can come before the one it covers is gone.
  @MainActor private static var all: Set<UUID> = []

  let isOn: Bool
  @State private var id = UUID()
  @State private var isShown = false

  func body(content: Content) -> some View {
    content
      .onAppear {
        isShown = true
        keep(isOn)
      }
      .onChange(of: isOn) { keep($0 && isShown) }
      .onDisappear {
        isShown = false
        keep(false)
      }
  }

  private func keep(_ isOn: Bool) {
    if isOn { Self.all.insert(id) } else { Self.all.remove(id) }
    UIApplication.shared.isIdleTimerDisabled = !Self.all.isEmpty
  }
}
