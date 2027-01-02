import Combine
import Foundation

/// A song's words, following it as it plays, with how they're read over them, and under each line the same in Latin letters and its
/// translation.
@MainActor
final class SongWords: ObservableObject {
  /// Someone scrolling reads somewhere else: the words wait this long before they follow the song again.
  static let readingForMs: Int64 = 5_000
  /// Kept words of another recording, shown as no site answered, are looked for again this much later.
  static let lookAgainMs: UInt64 = 60_000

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

    /// The line to move to, unless the words are heard: whoever hears them goes through them at their own pace.
    func line(whenHeard isHeard: Bool) -> Int? { isHeard ? nil : line }
  }

  /// What changes with each word sung and each time the player is looked at. It's apart from the rest, so that only the lines
  /// are made again for it: a button that is just as it's touched can lose the touch.
  @MainActor
  final class Sung: ObservableObject {
    @Published fileprivate(set) var following: Following?
    @Published fileprivate(set) var lit: Lit?
    @Published fileprivate(set) var brought: Brought?
  }

  private(set) var song: Song
  /// None while they're looked for.
  @Published private(set) var lyrics: Lyrics?
  @Published private(set) var lines: [Line] = []
  /// What helps read them, once it's worked out.
  @Published private(set) var readings = SongWords.unread
  @Published private(set) var layer = Layer.none
  /// Whether they can follow the song.
  @Published private(set) var isTimed = false
  let sung = Sung()

  private static let unread = Readings(sign: nil, over: nil, latin: nil)

  private let core: Crosstune
  private let clock: any AppClock
  private let choices: Choices
  private let seek: (UInt64, Song) -> Void
  private let showing: Showing
  private var sheet: Sheet
  /// The language they're translated into.
  private var into: String
  /// Whether the lit line has yet to be brought to its place.
  private var isOff = false
  private var readUntilMs: Int64 = 0
  private var looking: Task<Void, Never>?
  private var reading: Task<Void, Never>?
  private var lighting: Task<Void, Never>?
  private var translating: Task<Void, Never>?
  private var waiting: Task<Void, Never>?

  /// `seek` plays the song, as it's known by then, from another place in it, for one that can be moved from here.
  init(song: Song, tools: Tools, following: Following?, seek: @escaping (UInt64, Song) -> Void) {
    self.song = song
    sung.following = following
    self.seek = seek
    core = tools.core
    clock = tools.clock
    choices = tools.choices
    into = tools.choices.target
    showing = Showing(lengthMs: song.lengthMs)
    sheet = showing.sheet()
    look()
  }

  var following: Following? { sung.following }
  var lit: Lit? { sung.lit }
  var brought: Brought? { sung.brought }

  /// Whether the lit line is told apart from the rest.
  var isFollowing: Bool { following != nil && isTimed }

  /// Looks for the words, showing the first found while better timed ones are looked for. Any already shown stay meanwhile.
  func look() {
    showing.look()
    lyrics = showing.lyrics()
    looking?.cancel()
    looking = Task { [song] in
      let first = await core.firstLook(song: song)
      guard !Task.isCancelled else { return }
      take(first.lyrics)
      if !first.isFinal {
        let better = await core.retimed(song: song, lyrics: first.lyrics)
        guard !Task.isCancelled else { return }
        take(better)
      }
      lookIfOutdated()
      if first.isFallback {
        await clock.sleep(ms: Self.lookAgainMs)
        if !Task.isCancelled { look() }
      }
    }
  }

  /// The player says how long the song is, to another second or once it knows better. The words follow a song this long.
  func lasts(_ lengthMs: UInt64?) {
    guard showing.lasts(lengthMs: lengthMs) else { return }
    song.lengthMs = lengthMs
    show()
    lookIfOutdated()
  }

  /// Looks again for words that may not be the nearest for a song as long as this one is now said to be.
  private func lookIfOutdated() {
    if showing.isOutdated() { look() }
  }

  /// Ends all it waits for, once nobody sees it any more.
  func close() {
    for task in [looking, reading, lighting, translating, waiting] { task?.cancel() }
  }

  func take(_ found: Lyrics) {
    let changed = showing.found(lyrics: found)
    guard changed != .nothing else { return }
    lyrics = showing.lyrics()
    // What was added under each line still is, when only their times are new.
    if changed == .words {
      read(showing.sheet())
      dropTranslation()
      readUntilMs = 0
    }
    show()
    translate()
  }

  /// Works out how the lines are read, away from the screen: Japanese has a dictionary to open first.
  private func read(_ sheet: Sheet) {
    readings = Self.unread
    reading?.cancel()
    reading = Task {
      let read = await Task.detached { sheet.readings() }.value
      guard !Task.isCancelled else { return }
      readings = read
      if choices.now.showsReadings || choices.now.showsLatin { linesMoved() }
    }
  }

  private func show() {
    sheet = showing.sheet()
    lines = sheet.lines()
    isTimed = sheet.isTimed()
    sung.lit = nil
    light()
  }

  /// Follows the song from this place in it, or none to be only read.
  func follow(_ following: Following?) {
    guard self.following != following else { return }
    sung.following = following
    light()
  }

  /// Lights the line being sung, and wakes for the next.
  private func light() {
    lighting?.cancel()
    let now = clock.nowMs
    let place = following?.place
    let lit = place.flatMap { sheet.lit(place: $0, nowMs: now) }
    if self.lit != lit {
      if let lit, lit.line != self.lit?.line { isOff = true }
      sung.lit = lit
      bring()
    }
    guard let place, let wait = sheet.untilNext(place: place, nowMs: now) else { return }
    lighting = Task {
      await clock.sleep(ms: wait)
      if !Task.isCancelled { light() }
    }
  }

  /// Brings the lit line to its place, unless someone's reading elsewhere.
  private func bring() {
    guard isOff, let lit, clock.nowMs >= readUntilMs else { return }
    isOff = false
    sung.brought = Brought(line: Int(lit.line), before: brought.map { $0.before + 1 } ?? 0)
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
