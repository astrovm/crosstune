#if DEBUG
import Foundation
import os

// What tests put in place of the web, the player and the microphone, so nothing leaves the phone and each answer is known.

/// A phone whose web gives the first answer whose address is in what's asked, and has nothing else.
final class PretendPhone: Phone {
  private struct State: Sendable {
    var unreachable: [String] = []
    var slow: (part: String, ms: UInt64)?
    var asked: [String] = []
    var language: String?
  }

  private let answers: [(at: String, says: String)]
  private let clock: any AppClock
  private let state = OSAllocatedUnfairLock(initialState: State())
  /// A file that says what else can't be reached, for a test that isn't in the app.
  private let cutOffFile: URL?

  init(answers: [(String, String)] = PretendWeb.answers, clock: any AppClock, cutOffFile: URL? = nil) {
    self.answers = answers.map { (at: $0.0, says: $0.1) }
    self.clock = clock
    self.cutOffFile = cutOffFile
  }

  /// Addresses with one of these in them can't be reached.
  func cutOff(_ parts: String...) {
    state.withLock { $0.unreachable = parts }
  }

  /// Addresses with this in them take a while to answer.
  func slowDown(_ part: String, byMs ms: UInt64) {
    state.withLock { $0.slow = (part, ms) }
  }

  /// How many times something was asked of it.
  var asked: Int { state.withLock { $0.asked.count } }

  /// Whether an address with this in it was asked for.
  func wasAsked(_ part: String) -> Bool {
    state.withLock { $0.asked.contains { $0.contains(part) } }
  }

  /// What it takes every text to be in. It can't tell until it's told.
  func reads(_ language: String) {
    state.withLock { $0.language = language }
  }

  func send(request: WebRequest) async throws -> WebAnswer {
    let slow = state.withLock {
      $0.asked.append(request.url)
      return $0.slow
    }
    if let slow, request.url.contains(slow.part) { await clock.sleep(ms: slow.ms) }
    let listed = cutOffFile.flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
    let parts = state.withLock { $0.unreachable } + listed.split(separator: "\n").map(String.init)
    if parts.contains(where: request.url.contains) { throw WebError.Unreachable }
    let found = answers.first { request.url.contains($0.at) }
    return WebAnswer(status: found == nil ? 404 : 200, url: request.url, headers: [], body: found?.says ?? "")
  }

  func sleep(ms: UInt64) async {
    await clock.sleep(ms: ms)
  }

  func languageOf(text: String) -> Told? {
    state.withLock { $0.language }.map { Told(tag: $0, confidence: 1) }
  }
}

enum PretendWeb {
  static let link = "https://www.deezer.com/track/3135556"
  static let album = "https://www.deezer.com/album/7"
  /// Someone's own, whose songs aren't known, and no album of that name is anywhere, so no other service has it.
  static let playlist = "https://www.deezer.com/playlist/9"

  private static let song = track(3_135_556, "Song", "Band", "Album", dusk)
  private static let dusk = "https://covers.example/dusk.png"
  private static let sea = "https://covers.example/sea.png"
  private static let wood = "https://covers.example/wood.png"

  /// Six pixels a side of each.
  private static let pictures = [
    dusk: "AAAAOUlEQVR42mP4vyrq15S4r3VJHzLSXgdlPbPJY0DjHzMrYUDjLzOoYkDjt2k1MKDx01TaGND4bnI9AEZgNwaaJtEZAAAAAElFTkSuQmCC",
    sea: "AAAAOklEQVR42mOIunPC79gJpw0nzGad0Go5IZd3ggGNLxe3iQGNL+c3hwGNL2fXxoDGl9MrYEDjy8lFAQC40S9F6SgbIwAAAABJRU5ErkJggg==",
    wood: "AAAAOklEQVR42mP49Wzag3t9x661rTlXN+lYWcW+PAY0fsqqLAY0fsC0NAY0vk1TEgMaXyMvjgGNLxIVBQCd7jrL+BrraAAAAABJRU5ErkJggg==",
  ]

  static func picture(at address: URL) async throws -> Data {
    guard let drawn = pictures[address.absoluteString],
      let picture = Data(base64Encoded: "iVBORw0KGgoAAAANSUhEUgAAAAYAAAAGCAIAAABvrngf" + drawn)
    else { throw URLError(.fileDoesNotExist) }
    return picture
  }

  private static func track(_ id: Int, _ title: String, _ artist: String, _ album: String, _ cover: String) -> String {
    #"{"id":\#(id),"title":"\#(title)","duration":200,"link":"https://www.deezer.com/track/\#(id)","artist":{"id":1,"name":"\#(artist)"},"#
      + #""album":{"title":"\#(album)","cover_big":"\#(cover)","cover_medium":"\#(cover)"}}"#
  }

  /// The words of the song that plays, a line every four seconds from 40 seconds in, its words timed.
  private static let tune = (0..<40).map { at in
    let words = ["Привет, мир", "Это моя песня", "Всё хорошо"][at % 3].split(separator: " ")
    let start = 40 + at * 4
    let timed = words.enumerated().map { "<\(clock(start + $0))>\($1)" }.joined(separator: " ")
    return "[\(clock(start))] \(timed)"
  }

  static let answers: [(String, String)] = [
    ("api.deezer.com/track/3135556", song),
    (
      "api.deezer.com/album/7",
      """
      {"id":7,"title":"Album","artist":{"id":1,"name":"Band"},"cover_big":"\(dusk)","nb_tracks":2,
      "tracks":{"data":[\(song),\(track(8, "Other", "Band", "Album", dusk))]}}
      """
    ),
    (
      "api.deezer.com/playlist/9",
      #"{"id":9,"title":"Playlist","creator":{"name":"Someone"},"nb_tracks":0,"tracks":{"data":[]}}"#
    ),
    ("api.deezer.com/artist/1", #"{"id":1,"name":"Band","picture_big":"\#(dusk)"}"#),
    // A playlist without songs may be an album put up as one, so it's looked for as that. Nobody has it.
    ("api.deezer.com/search/album?q=Playlist", #"{"data":[]}"#),
    ("api.deezer.com/search/track?q=nothing", #"{"data":[]}"#),
    ("api.deezer.com/search/track?q=Tune", #"{"data":[\#(track(5, "Tune", "Singer", "Record", sea))]}"#),
    ("api.deezer.com/search/track?q=Heard", #"{"data":[\#(track(6, "Heard", "Singer", "Record", wood))]}"#),
    ("api.deezer.com/search/track?q=Yoru", #"{"data":[\#(track(11, "Yoru", "Singer", "Record", dusk))]}"#),
    (
      "api.deezer.com/search/track",
      #"{"data":[\#(song),\#(track(9, "A Song for the Sea", "Sailors", "Harbor", sea)),\#(track(10, "Song of the Woods", "Trees", "Leaves", wood))]}"#
    ),
    ("amp.shazam.com", #"{"matches":[{"id":"1","offset":10.0}],"track":{"title":"Heard","subtitle":"Singer"}}"#),
    ("lrclib.net/api/search?track_name=Tune", words(of: "Tune", tune)),
    ("lrclib.net/api/search?track_name=Heard", words(of: "Heard", ["[00:09.00] One line", "[00:12.00] Another line"])),
    (
      "lrclib.net/api/search?track_name=Yoru",
      words(of: "Yoru", ["[00:09.00] 夜が明けるまで、君と二人で歌い続けた「約束の歌」", "[00:12.00] Hello, 世界"])
    ),
    (
      "lrclib.net/api/search?track_name=Other",
      #"[{"trackName":"Other","artistName":"Band","duration":200,"instrumental":true}]"#
    ),
    ("lrclib.net/api/search", "[]"),
    ("translate_a/t", #"[["Hello, world","ru"],["This is my song","ru"],["All is well","ru"]]"#),
  ]

  private static func words(of title: String, _ lines: [String]) -> String {
    #"[{"trackName":"\#(title)","artistName":"Singer","duration":200,"syncedLyrics":"\#(lines.joined(separator: "\\n"))"}]"#
  }

  private static func clock(_ seconds: Int) -> String {
    String(format: "%02d:%02d.00", seconds / 60, seconds % 60)
  }
}

/// A player that does as its buttons say.
@MainActor
final class PretendPlayer: MusicPlayer {
  private(set) var access: AppleMusic.Access
  /// What the person will answer.
  var answer = AppleMusic.Access.allowed
  var track: Track?
  var isPlaying = true
  var isAtFirst = false
  private(set) var pressed: [String] = []
  private let clock: any AppClock
  /// Hears of each button too.
  var tell: (String) -> Void = { _ in }
  /// Where it was, and when.
  private var place: (seconds: TimeInterval, atMs: Int64)

  init(access: AppleMusic.Access = .allowed, track: Track? = .tune, at seconds: TimeInterval = 50, clock: any AppClock) {
    self.access = access
    self.track = track
    self.clock = clock
    place = (seconds, clock.nowMs)
  }

  func ask() async { access = answer }

  var position: TimeInterval {
    place.seconds + (isPlaying ? TimeInterval(clock.nowMs - place.atMs) / 1000 : 0)
  }

  func play() { turn(true) }
  func pause() { turn(false) }

  private func turn(_ plays: Bool) {
    place = (position, clock.nowMs)
    isPlaying = plays
    press(plays ? "play" : "pause")
  }

  private func press(_ button: String) {
    pressed.append(button)
    tell(button)
  }

  func next() { press("next") }
  func previous() { press("previous") }
  func restart() { press("restart") }

  func seek(to seconds: TimeInterval) {
    place = (seconds, clock.nowMs)
    press("seek \(seconds)")
  }
}

extension Track {
  static let tune = Track(title: "Tune", artist: "Singer", album: "Record", duration: 200)
}

/// A microphone that hears what it's told to, and listens on when that's nothing.
@MainActor
final class PretendMicrophone: AudioInput {
  /// Ten seconds of a sound.
  static let tone = Sound.samples((0..<160_000).map { Int16(sin(Double($0) * 0.3) * 8_000) })

  var isAllowed = true
  var opens = true
  /// What to do while iOS is asking the person.
  var whileAsking: () async -> Void = {}
  /// What's heard as soon as it opens.
  var hears: [Sound] = []
  private(set) var hear: (@MainActor (Sound) -> Void)?
  private(set) var did: [String] = []

  func ask() async -> Bool {
    await whileAsking()
    return isAllowed
  }

  func open(_ hear: @escaping @MainActor (Sound) -> Void) async throws {
    did.append("open")
    guard opens else { throw CancellationError() }
    self.hear = hear
    hears.forEach(hear)
  }

  func close() async {
    did.append("close")
    hear = nil
  }
}

/// Keeps what's asked of the outside instead of doing it.
@MainActor
final class PretendHands: Hands {
  private(set) var opened: [String] = []
  private(set) var copied: [String] = []
  private(set) var openedSettings = 0
  /// Hears of each too.
  var tell: (String) -> Void = { _ in }

  func open(_ address: String) {
    opened.append(address)
    tell("open \(address)")
  }

  func openSettings() {
    openedSettings += 1
    tell("open settings")
  }

  func copy(_ text: String) {
    copied.append(text)
    tell("copy \(text)")
  }
}

/// A shelf that lasts as long as the app.
@MainActor
final class PretendShelf: Shelf {
  private(set) var kept: Data?

  init(_ kept: String = "") { self.kept = Data(kept.utf8) }

  func read() -> Data? { kept }
  func write(_ kept: Data) { self.kept = kept }
}
#endif
