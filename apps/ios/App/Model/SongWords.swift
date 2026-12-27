import Combine
import Foundation

/// A song's words, following it as it plays, with what's added under each line: the line in Latin letters, and its translation.
@MainActor
final class SongWords: ObservableObject {
  /// Someone scrolling reads somewhere else: the words wait this long before they follow the song again.
  static let readingForMs: Int64 = 5_000

  /// Where the song that plays is.
  struct Following: Equatable {
    var place: Place
    /// Plays the song from this many milliseconds in, when it can be moved from here.
    var canSeek: Bool
  }

  /// Where the translation is.
  enum Layer: Equatable {
    /// Not asked for.
    case none
    case asking
    /// The words are in the reader's language already.
    case notNeeded
    case lines([String?])
    case failed
  }

  /// A line to bring to its place on the screen.
  struct Brought: Equatable {
    var line: Int
    /// How many were before, as the same line can need it again.
    var before: Int
  }

  private(set) var song: Song
  /// None while they're looked for.
  @Published private(set) var lyrics: Lyrics?
  @Published private(set) var lines: [Line] = []
  /// Each line in Latin letters, if the song isn't in them.
  @Published private(set) var latin: [String?]?
  @Published private(set) var layer = Layer.none
  @Published private(set) var following: Following?
  @Published private(set) var lit: Lit?
  @Published private(set) var brought: Brought?
  /// Whether they can follow the song.
  @Published private(set) var isTimed = false

  private let core: Crosstune
  private let clock: any AppClock
  private let choices: Choices
  private let seek: (UInt64, Song) -> Void
  private var sheet: Sheet?
  /// The language they're translated into.
  private var into: String
  /// Whether the lit line has yet to be brought to its place.
  private var isOff = false
  private var readUntilMs: Int64 = 0
  private var looking: Task<Void, Never>?
  private var lighting: Task<Void, Never>?
  private var translating: Task<Void, Never>?
  private var waiting: Task<Void, Never>?

  /// `seek` plays the song, as it's known by then, from another place in it, for one that can be moved from here.
  init(song: Song, tools: Tools, following: Following?, seek: @escaping (UInt64, Song) -> Void) {
    self.song = song
    self.following = following
    self.seek = seek
    core = tools.core
    clock = tools.clock
    choices = tools.choices
    into = tools.choices.target
    look()
  }

  /// Whether the lit line is told apart from the rest.
  var isFollowing: Bool { following != nil && isTimed }

  /// Looks for the words, showing the first found while better timed ones are looked for.
  func look() {
    lyrics = nil
    looking = Task {
      let first = await core.firstLook(song: song)
      guard !Task.isCancelled else { return }
      take(first.lyrics)
      guard !first.isFinal else { return }
      let better = await core.retimed(song: song, lyrics: first.lyrics)
      guard !Task.isCancelled else { return }
      take(better)
    }
  }

  /// The player says how long the song is, which nobody knew. There can be other words for one that long.
  func lasts(_ lengthMs: UInt64?) {
    var lasting = song
    lasting.lengthMs = lengthMs
    guard lengthMs != nil, song.lengthMs == nil || !isSameRecording(one: song, other: lasting) else { return }
    song = lasting
    looking?.cancel()
    look()
  }

  /// Ends all it waits for, once nobody sees it any more.
  func close() {
    for task in [looking, lighting, translating, waiting] { task?.cancel() }
  }

  func take(_ found: Lyrics) {
    guard lyrics != found else { return }
    lyrics = found
    let before = sheet
    sheet = if case .found(let words) = found { Sheet(words: words, lengthMs: song.lengthMs) } else { nil }
    lines = sheet?.lines() ?? []
    isTimed = sheet?.isTimed() ?? false
    let areSame = if let before, let sheet { before.hasSameWords(other: sheet) } else { false }
    // What was added under each line still is, when only their times are new.
    if !areSame {
      latin = sheet?.latin()
      dropTranslation()
      readUntilMs = 0
    }
    lit = nil
    light()
    translate()
  }

  /// Follows the song from this place in it, or none to be only read.
  func follow(_ following: Following?) {
    guard self.following != following else { return }
    self.following = following
    light()
  }

  /// Lights the line being sung, and wakes for the next.
  private func light() {
    lighting?.cancel()
    let now = clock.nowMs
    let place = following?.place
    let lit = place.flatMap { sheet?.lit(place: $0, nowMs: now) }
    if self.lit != lit {
      if let lit, lit.line != self.lit?.line { isOff = true }
      self.lit = lit
      bring()
    }
    guard let place, let wait = sheet?.untilNext(place: place, nowMs: now) else { return }
    lighting = Task {
      await clock.sleep(ms: wait)
      if !Task.isCancelled { light() }
    }
  }

  /// Brings the lit line to its place, unless someone's reading elsewhere.
  private func bring() {
    guard isOff, let lit, clock.nowMs >= readUntilMs else { return }
    isOff = false
    brought = Brought(line: Int(lit.line), before: brought.map { $0.before + 1 } ?? 0)
  }

  /// Someone moved the words: they stay there for a while.
  func readElsewhere() {
    readUntilMs = clock.nowMs + Self.readingForMs
    guard waiting == nil else { return }
    waiting = Task {
      while !Task.isCancelled, case let left = readUntilMs - clock.nowMs, left > 0 { await clock.sleep(ms: UInt64(left)) }
      waiting = nil
      bring()
    }
  }

  /// Plays the song from a line, if it's known when it's sung.
  func play(from line: Line) {
    if canPlay(from: line) { seek(UInt64(line.ms), song) }
  }

  func canPlay(from line: Line) -> Bool {
    following?.canSeek == true && isTimed && isLineTimed(line: line) && line.ms >= 0
  }

  /// Reads them as it's chosen now.
  func readAsChosen() {
    if into != choices.target {
      into = choices.target
      dropTranslation()
    }
    linesMoved()
    translate()
  }

  /// The lines move as what's under them comes and goes.
  private func linesMoved() {
    isOff = lit != nil
    bring()
  }

  private func dropTranslation() {
    layer = .none
    translating?.cancel()
  }

  /// Asks for the translation once it's wanted, and again when it failed.
  func translate() {
    guard choices.now.showsTranslation, !lines.isEmpty, layer == .none || layer == .failed else { return }
    layer = .asking
    translating = Task {
      let told = await core.translate(lines: lines.map(\.text), into: into)
      guard !Task.isCancelled else { return }
      layer =
        switch told {
        case .notNeeded: .notNeeded
        case .lines(let lines): .lines(lines)
        case .failed: .failed
        }
      linesMoved()
    }
  }
}
