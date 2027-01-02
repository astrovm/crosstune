import Combine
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
    await until("the last of them") { words.readings.latin != nil }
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
    // Once found, they aren't looked for again.
    let asked = world.phone.asked
    await world.clock.pass(61_000)
    XCTAssertEqual(world.phone.asked, asked)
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
    words.readElsewhere()
    await world.clock.pass(5_000)
    XCTAssertEqual(words.brought?.line, 6)
  }

  func testAMomentMoreOfReadingElsewhereIsWaitedForToo() async {
    let words = words()
    await found(words)
    words.readElsewhere()
    await world.clock.pass(1)
    words.readElsewhere()
    await world.clock.pass(4_999)
    XCTAssertEqual(words.brought?.line, 2)
    await world.clock.pass(1)
    XCTAssertEqual(words.brought?.line, 3)
  }

  func testAnotherRecordingsWordsShownOfflineAreLookedForAgain() async {
    await found(words())
    var longer = songNamed(title: "Tune", artist: "Singer")
    longer.lengthMs = 300_000
    // Nobody looks for the ones of a page that's closed.
    for closes in [true, false] {
      world.phone.cutOff("://")
      let words = SongWords(song: longer, tools: world.tools, following: nil) { _, _ in }
      for _ in 1...200 where words.lines.isEmpty { await world.clock.pass(100) }
      XCTAssertEqual(words.lines.first?.text, "Привет, мир")
      let asked = world.phone.asked
      world.phone.cutOff()
      if closes { words.close() }
      await world.clock.pass(50_000)
      XCTAssertEqual(world.phone.asked, asked)
      await world.clock.pass(10_000)
      if closes {
        try? await Task.sleep(for: .milliseconds(200))
        XCTAssertEqual(world.phone.asked, asked)
      } else {
        await until("it's asked again") { world.phone.asked > asked }
      }
    }
  }

  func testOtherWordsLeaveNothingOfTheFirst() async throws {
    world.tools.choices.change { $0.showsTranslation = true }
    let words = words()
    await found(words)
    XCTAssertNotNil(words.readings.latin)
    await until("its translation") { if case .lines = words.layer { true } else { false } }
    let others = self.words("Heard")
    await until("its words") { !others.lines.isEmpty }
    words.take(try XCTUnwrap(others.lyrics))
    XCTAssertEqual(words.lines.map(\.text), ["One line", "Another line"])
    XCTAssertNil(words.readings.latin)
    XCTAssertEqual(words.layer, .asking)
  }

  /// Lets time go by until something is so, slowly enough for what other threads do meanwhile.
  private func pass(in world: World, until isSo: () -> Bool) async {
    for _ in 1...200 where !isSo() {
      await world.clock.pass(100)
      try? await Task.sleep(for: .milliseconds(5))
    }
  }

  func testTheirTimesCanComeLater() async {
    let plain = [
      ("music.163.com/api/search", #"{"result":{"songs":[{"id":1,"name":"Tune","duration":200000,"artists":[{"name":"Singer"}],"album":{"name":"Record"}}]}}"#),
      ("music.163.com/api/song/lyric", #"{"lrc":{"lyric":"One line\nAnother line"}}"#),
    ]
    for closes in [false, true] {
      let world = World(answers: plain + [("lrclib.net/api/search", Self.english)])
      world.phone.cutOff("lrclib")
      world.phone.slowDown("lrclib", byMs: 1_000)
      let words = SongWords(song: songNamed(title: "Tune", artist: "Singer"), tools: world.tools, following: nil) { _, _ in }
      await pass(in: world) { !words.lines.isEmpty }
      XCTAssertEqual(words.lines.map(\.text), ["One line", "Another line"])
      XCTAssertFalse(words.isTimed)
      world.phone.cutOff()
      if closes { words.close() }
      await pass(in: world) { words.isTimed }
      // Nobody sees the ones of a page that's closed.
      XCTAssertEqual(words.isTimed, !closes)
    }
  }

  func testOtherWordsAreBroughtToTheLineThatIsSung() async throws {
    let words = words()
    await found(words)
    guard case .found(var others) = words.lyrics else { return XCTFail("no words") }
    others.lines[0].text = "Another line"
    let before = try XCTUnwrap(words.brought?.before)
    // Whoever was reading the first ones isn't reading these.
    words.readElsewhere()
    words.take(.found(others))
    XCTAssertEqual(words.lines.first?.text, "Another line")
    XCTAssertEqual(words.brought, SongWords.Brought(line: 2, before: before + 1))
  }

  func testBetterTimesLeaveWhatWasAdded() async throws {
    world.tools.choices.change { $0.showsTranslation = true }
    let words = words()
    await found(words)
    await until("its translation") { if case .lines = words.layer { true } else { false } }
    guard case .found(var better) = words.lyrics, case .lines(let translated) = words.layer else { return XCTFail("no words") }
    let latin = try XCTUnwrap(words.readings.latin)
    better.lines = better.lines.map { line in
      var line = line
      line.ms -= 1_000
      return line
    }
    words.take(.found(better))
    XCTAssertEqual(words.lines.map(\.ms), better.lines.map(\.ms))
    XCTAssertEqual(words.readings.latin, latin)
    XCTAssertEqual(words.layer, .lines(translated))
    await settle()
    XCTAssertEqual(words.layer, .lines(translated))
  }

  func testWordsWithNoTimesAreLookedForWithThem() async {
    let untimed = #"[{"trackName":"Tune","artistName":"Singer","duration":200,"plainLyrics":"One line\nAnother line"}]"#
    let world = World(answers: [("lrclib.net/api/search", untimed)])
    let song = songNamed(title: "Tune", artist: "Singer")
    let words = SongWords(song: song, tools: world.tools, following: nil) { _, _ in }
    await until("its words") { !words.lines.isEmpty }
    // They're kept as the best there are only once better ones were looked for.
    var isFinal = false
    for _ in 1...2_000 where !isFinal {
      isFinal = await world.tools.core.firstLook(song: song).isFinal
      try? await Task.sleep(for: .milliseconds(10))
    }
    XCTAssertTrue(isFinal)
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

  func testTheSameLineIsntLitAgain() async {
    let words = words()
    await found(words)
    // Until the next, there's nothing to look at the clock for.
    let looks = world.clock.looks
    await settle()
    XCTAssertEqual(world.clock.looks, looks)
    var lit: [Lit?] = []
    var followed = 0
    let watching = [words.sung.$lit.dropFirst().sink { lit.append($0) }, words.sung.$following.dropFirst().sink { _ in followed += 1 }]
    defer { watching.forEach { $0.cancel() } }
    words.follow(words.following)
    XCTAssertEqual(followed, 0)
    words.follow(SongWords.Following(place: Place(positionMs: 50_100, atMs: 0, speed: 1, playing: true), canSeek: true))
    XCTAssertEqual(lit, [])
    await world.clock.pass(1_700)
    XCTAssertEqual(lit.map { $0?.line }, [3])
  }

  func testOnlyALineWithATimePlaysTheSong() async {
    var played: [UInt64] = []
    let place = Place(positionMs: 50_000, atMs: 0, speed: 1, playing: true)
    let following = SongWords.Following(place: place, canSeek: true)
    var song = songNamed(title: "Tune", artist: "Singer")
    song.lengthMs = 200_000
    let words = SongWords(song: song, tools: world.tools, following: following) { ms, _ in played.append(ms) }
    await found(words)
    XCTAssertTrue(words.canPlay(from: words.lines[0]))
    XCTAssertTrue(words.canPlay(from: Line(ms: 0, text: "Right as it starts", words: [], endMs: nil)))
    XCTAssertFalse(words.canPlay(from: Line(ms: .max - 1, text: "Who knows when", words: [], endMs: nil)))
    XCTAssertFalse(words.canPlay(from: Line(ms: -1, text: "Before it starts", words: [], endMs: nil)))
    words.play(from: Line(ms: .max - 1, text: "Who knows when", words: [], endMs: nil))
    words.play(from: words.lines[2])
    XCTAssertEqual(played, [48_000])
  }

  func testTheWordsAreReadInLatinLettersAndTranslated() async throws {
    let words = words()
    await found(words)
    XCTAssertEqual(words.readings.latin?.prefix(2), ["Privet, mir", "Eto moya pesnya"])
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
    words.readAsChosen()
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

  func testWordsInChineseAreReadInPinyin() async {
    let chinese = Self.english.replacing("One line", with: "我听见").replacing("Another line", with: "晴天")
    let world = World(answers: [("lrclib.net/api/search", chinese)])
    let words = SongWords(song: songNamed(title: "Tune", artist: "Singer"), tools: world.tools, following: nil) { _, _ in }
    await until("its words") { !words.lines.isEmpty }
    await until("they're read") { words.readings.latin != nil }
    XCTAssertEqual(words.readings.latin, ["wǒ tīng jiàn", "qíng tiān"])
    XCTAssertEqual(words.readings.sign, "拼")
  }

  /// Only a line that moves as they come is brought back to its place.
  func testWordsInJapaneseHaveKanaOverTheirKanji() async throws {
    let japanese = Self.english.replacing("One line", with: "君が明ける")
    for (shows, brought) in [(false, 0), (true, 1)] {
      let world = World(answers: [("lrclib.net/api/search", japanese)])
      world.tools.choices.change { $0.showsReadings = shows }
      var song = songNamed(title: "Tune", artist: "Singer")
      song.lengthMs = 200_000
      let following = SongWords.Following(place: Place(positionMs: 60_000, atMs: 0, speed: 1, playing: false), canSeek: false)
      let words = SongWords(song: song, tools: world.tools, following: following) { _, _ in }
      await until("they're read") { words.readings.over != nil }
      let units = try XCTUnwrap(words.readings.over?[0])
      XCTAssertEqual(units.joined().map(\.text), ["君", "が", "明", "け", "る"])
      XCTAssertEqual(units.joined().compactMap(\.reading), ["きみ", "あ"])
      XCTAssertNil(words.readings.over?[1])
      XCTAssertEqual([words.readings.latin?[0], words.readings.sign], ["kimi ga akeru", "あ"])
      XCTAssertEqual(words.brought?.before, brought)
    }
  }

  func testWordsAlreadyReadableNeedNoTranslation() async {
    let world = World(answers: [("lrclib.net/api/search", Self.english)])
    world.phone.reads("en")
    world.tools.choices.change { $0.showsTranslation = true }
    let words = SongWords(song: songNamed(title: "Tune", artist: "Singer"), tools: world.tools, following: nil) { _, _ in }
    await until("its words") { !words.lines.isEmpty }
    XCTAssertNil(words.readings.latin)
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
    // Only whoever wants them asks again.
    let asked = world.phone.asked
    await world.clock.pass(61_000)
    XCTAssertEqual(words.lyrics, .unavailable)
    XCTAssertEqual(world.phone.asked, asked)
    world.phone.cutOff()
    words.look()
    XCTAssertNil(words.lyrics)
    await found(words)
  }

  func testWordsNobodySeesWaitForNothing() async {
    let words = words()
    await found(words)
    words.follow(SongWords.Following(place: Place(positionMs: 50_100, atMs: 0, speed: 1, playing: true), canSeek: true))
    words.readElsewhere()
    await world.clock.pass(3_000)
    words.readElsewhere()
    words.close()
    await world.clock.pass(20_000)
    XCTAssertEqual(words.lit?.line, 3)
    XCTAssertEqual(words.brought?.before, 0)
    let looking = self.words()
    looking.look()
    looking.close()
    try? await Task.sleep(for: .milliseconds(200))
    XCTAssertNil(looking.lyrics)
  }
}
