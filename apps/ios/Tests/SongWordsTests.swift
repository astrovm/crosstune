import XCTest

@testable import CrosstuneApp

@MainActor
final class SongWordsTests: XCTestCase {
  private let world = World()

  /// The words of the song that plays, 50 seconds in.
  private func words(_ title: String = "Tune", at positionMs: Int64? = 50_000, playing: Bool = true) -> SongWords {
    var song = songNamed(title: title, artist: "Singer")
    song.lengthMs = 200_000
    let following = positionMs.map {
      SongWords.Following(place: Place(positionMs: $0, atMs: world.clock.nowMs, speed: 1, playing: playing), canSeek: true)
    }
    return SongWords(song: song, tools: world.tools, following: following) { _, _ in }
  }

  private func found(_ words: SongWords) async {
    await until("its words") { !words.lines.isEmpty }
    await until("the last of them") { words.latin != nil }
    await settle()
  }

  func testTheWordsFollowWhatPlays() async {
    let words = words()
    XCTAssertNil(words.lyrics)
    await found(words)
    XCTAssertTrue(words.isFollowing)
    // Two seconds into a line that starts at 48, its second word sung.
    XCTAssertEqual(words.lit, Lit(line: 2, parts: Parts(sung: "Всё хорошо", left: "")))
    XCTAssertEqual(words.brought, SongWords.Brought(line: 2, before: 0))
    await world.clock.pass(1_700)
    XCTAssertEqual(words.lit, Lit(line: 3, parts: Parts(sung: "Привет, ", left: "мир")))
    XCTAssertEqual(words.brought, SongWords.Brought(line: 3, before: 1))
    XCTAssertEqual(words.brought?.line(whenHeard: false), 3)
    XCTAssertNil(words.brought?.line(whenHeard: true))
    await world.clock.pass(1_000)
    XCTAssertEqual(words.lit?.parts, Parts(sung: "Привет, мир", left: ""))
    XCTAssertEqual(words.brought?.before, 1)
    await world.clock.pass(20_000)
    XCTAssertEqual(words.lit?.line, 8)
  }

  func testSomeoneWhoReadsElsewhereIsLeftAlone() async {
    let words = words()
    await found(words)
    words.readElsewhere()
    await world.clock.pass(3_000)
    words.readElsewhere()
    XCTAssertEqual(words.lit?.line, 3)
    XCTAssertEqual(words.brought?.line, 2)
    await world.clock.pass(4_900)
    XCTAssertEqual(words.lit?.line, 4)
    XCTAssertEqual(words.brought?.line, 2)
    await world.clock.pass(100)
    XCTAssertEqual(words.brought, SongWords.Brought(line: 4, before: 1))
    await world.clock.pass(4_000)
    XCTAssertEqual(words.brought?.line, 5)
  }

  func testAnotherRecordingsWordsShownOfflineAreLookedForAgain() async {
    await found(words())
    world.phone.cutOff("://")
    var longer = songNamed(title: "Tune", artist: "Singer")
    longer.lengthMs = 300_000
    let words = SongWords(song: longer, tools: world.tools, following: nil) { _, _ in }
    for _ in 1...200 where words.lines.isEmpty { await world.clock.pass(100) }
    XCTAssertEqual(words.lines.first?.text, "Привет, мир")
    let asked = world.phone.asked
    world.phone.cutOff()
    await world.clock.pass(50_000)
    XCTAssertEqual(world.phone.asked, asked)
    await world.clock.pass(10_000)
    await until("it's asked again") { world.phone.asked > asked }
    // Nobody looks for the ones of a page that's closed.
    world.phone.cutOff("://")
    let closed = SongWords(song: longer, tools: world.tools, following: nil) { _, _ in }
    for _ in 1...200 where closed.lines.isEmpty { await world.clock.pass(100) }
    closed.close()
    await settle()
    let last = world.phone.asked
    await world.clock.pass(61_000)
    XCTAssertEqual(world.phone.asked, last)
  }

  func testOtherWordsLeaveNothingOfTheFirst() async throws {
    let words = words()
    await found(words)
    XCTAssertNotNil(words.latin)
    let others = self.words("Heard")
    await until("its words") { !others.lines.isEmpty }
    words.take(try XCTUnwrap(others.lyrics))
    XCTAssertEqual(words.lines.map(\.text), ["One line", "Another line"])
    XCTAssertNil(words.latin)
  }

  func testBetterTimesLeaveWhatWasAdded() async throws {
    world.tools.choices.change { $0.showsTranslation = true }
    let words = words()
    await found(words)
    await until("its translation") { if case .lines = words.layer { true } else { false } }
    guard case .found(var better) = words.lyrics, case .lines(let translated) = words.layer else { return XCTFail("no words") }
    let latin = try XCTUnwrap(words.latin)
    better.lines = better.lines.map { line in
      var line = line
      line.ms -= 1_000
      return line
    }
    words.take(.found(better))
    XCTAssertEqual(words.lines.map(\.ms), better.lines.map(\.ms))
    XCTAssertEqual(words.latin, latin)
    XCTAssertEqual(words.layer, .lines(translated))
    await settle()
    XCTAssertEqual(words.layer, .lines(translated))
  }

  func testAPausedSongIsReadInPeace() async {
    let words = words(playing: false)
    await found(words)
    words.readElsewhere()
    await world.clock.pass(20_000)
    XCTAssertEqual(words.brought, SongWords.Brought(line: 2, before: 0))
  }

  func testWordsWithNothingToFollowAreRead() async {
    let words = words(at: nil)
    await found(words)
    XCTAssertFalse(words.isFollowing)
    XCTAssertNil(words.lit)
    XCTAssertFalse(words.canPlay(from: words.lines[0]))
    words.follow(SongWords.Following(place: Place(positionMs: 40_000, atMs: 0, speed: 1, playing: false), canSeek: false))
    XCTAssertTrue(words.isFollowing)
    XCTAssertEqual(words.lit?.line, 0)
    XCTAssertFalse(words.canPlay(from: words.lines[0]))
    words.follow(nil)
    XCTAssertNil(words.lit)
  }

  func testOnlyALineWithATimePlaysTheSong() async {
    let words = words()
    await found(words)
    XCTAssertTrue(words.canPlay(from: words.lines[0]))
    XCTAssertFalse(words.canPlay(from: Line(ms: .max - 1, text: "Who knows when", words: [], endMs: nil)))
    XCTAssertFalse(words.canPlay(from: Line(ms: -1, text: "Before it starts", words: [], endMs: nil)))
  }

  func testTheWordsAreReadInLatinLettersAndTranslated() async throws {
    let words = words()
    await found(words)
    XCTAssertEqual(words.latin?.prefix(2), ["Privet, mir", "Eto moya pesnya"])
    XCTAssertEqual(words.layer, .none)
    world.tools.choices.change { $0.showsTranslation = true }
    let before = try XCTUnwrap(words.brought?.before)
    words.readAsChosen()
    XCTAssertEqual(words.layer, .asking)
    await until("it's translated") { words.layer != .asking }
    guard case .lines(let lines) = words.layer else { return XCTFail("\(words.layer)") }
    XCTAssertEqual(lines.count, 40)
    XCTAssertEqual(lines.prefix(3), ["Hello, world", "This is my song", "All is well"])
    // The lit line is brought back as the lines move.
    XCTAssertEqual(words.brought, SongWords.Brought(line: 2, before: before + 2))
    // Asked for again, there's nothing to do.
    words.translate()
    guard case .lines = words.layer else { return XCTFail("\(words.layer)") }
    // Another language needs another translation.
    world.tools.choices.change { $0.translateInto = "ru" }
    words.readAsChosen()
    XCTAssertEqual(words.layer, .asking)
  }

  func testATranslationThatComesLateLeavesTheOneAskedForSince() async {
    world.phone.reads("ru")
    let words = words()
    await found(words)
    world.phone.slowDown("tl=en", byMs: 5_000)
    world.tools.choices.change { $0.showsTranslation = true }
    words.readAsChosen()
    await until("it's asked for") { world.phone.wasAsked("tl=en") }
    // The words are in this one already.
    world.tools.choices.change { $0.translateInto = "ru" }
    words.readAsChosen()
    await until("it needs none") { words.layer == .notNeeded }
    await world.clock.pass(5_000)
    await settle()
    XCTAssertEqual(words.layer, .notNeeded)
  }

  func testATranslationThatFailsIsAskedForAgain() async {
    let words = words()
    await found(words)
    world.phone.cutOff("translate_a")
    world.tools.choices.change { $0.showsTranslation = true }
    words.readAsChosen()
    await until("it fails") { words.layer == .failed }
    world.phone.cutOff()
    words.translate()
    await until("it's translated") { if case .lines = words.layer { true } else { false } }
  }

  func testWordsAlreadyReadableNeedNoTranslation() async {
    let world = World(answers: [("lrclib.net/api/search", Self.english)])
    world.phone.reads("en")
    world.tools.choices.change { $0.showsTranslation = true }
    let words = SongWords(song: songNamed(title: "Tune", artist: "Singer"), tools: world.tools, following: nil) { _, _ in }
    await until("its words") { !words.lines.isEmpty }
    XCTAssertNil(words.latin)
    await until("it's over") { words.layer != .none && words.layer != .asking }
    XCTAssertEqual(words.layer, .notNeeded)
    XCTAssertFalse(world.phone.wasAsked("translate"))
  }

  private static let english = """
    [{"trackName":"Tune","artistName":"Singer","duration":200,"syncedLyrics":"[00:09.00] One line\\n[00:12.00] Another line"}]
    """

  func testWordsThatCanNotBeHadAreLookedForAgain() async {
    world.phone.cutOff("://")
    let words = words()
    for _ in 1...20 where words.lyrics == nil {
      await world.clock.pass(1_000)
      try? await Task.sleep(for: .milliseconds(10))
    }
    XCTAssertEqual(words.lyrics, .unavailable)
    XCTAssertEqual(words.lines, [])
    world.phone.cutOff()
    words.look()
    XCTAssertNil(words.lyrics)
    await found(words)
  }

  func testWordsNobodySeesWaitForNothing() async {
    let words = words()
    await found(words)
    words.readElsewhere()
    words.close()
    await world.clock.pass(20_000)
    XCTAssertEqual(words.lit?.line, 2)
    XCTAssertEqual(words.brought?.before, 0)
    let looking = self.words()
    looking.close()
    try? await Task.sleep(for: .milliseconds(200))
    XCTAssertNil(looking.lyrics)
  }
}
