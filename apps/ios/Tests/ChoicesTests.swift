import XCTest

@testable import CrosstuneApp

@MainActor
final class ChoicesTests: XCTestCase {
  private func read(_ kept: String) -> Settings {
    Choices(shelf: PretendShelf(kept), reader: "en-US").now
  }

  func testNothingIsChosenAtFirst() {
    let first = Settings(
      service: nil, linkOpens: .inService, notFound: .ask, look: .system, tone: .violet, translateInto: nil, showsReadings: false,
      showsLatin: false, showsTranslation: false, wordsScale: 1)
    XCTAssertEqual(read(""), first)
  }

  func testChoicesAreKept() {
    let shelf = PretendShelf()
    let choices = Choices(shelf: shelf, reader: "en-US")
    XCTAssertEqual(choices.now, Settings())
    let chosen = Settings(
      service: .tidal, linkOpens: .here, notFound: .search, look: .dark, tone: .rose, translateInto: "ja", showsReadings: true,
      showsLatin: true, showsTranslation: true, wordsScale: 1.5)
    choices.change { $0 = chosen }
    XCTAssertEqual(choices.now, chosen)
    XCTAssertEqual(Choices(shelf: shelf, reader: "en-US").now, chosen)
  }

  func testTheyAreKeptAsTheDesktopAppDoes() throws {
    let shelf = PretendShelf()
    Choices(shelf: shelf, reader: "en-US").change {
      $0.service = .youtubeMusic
      $0.translateInto = "pt-BR"
    }
    let kept = try XCTUnwrap(shelf.kept.flatMap { try JSONSerialization.jsonObject(with: $0) as? [String: Any] })
    XCTAssertEqual(kept["service"] as? String, serviceKey(service: .youtubeMusic))
    XCTAssertEqual(
      kept.keys.sorted(),
      [
        "color", "link_opens", "look", "not_found", "service", "shows_latin", "shows_readings", "shows_translation", "translate_into",
        "words_scale",
      ])
    XCTAssertEqual(["look", "color", "not_found", "link_opens"].map { kept[$0] as? String }, ["System", "Violet", "Ask", "InService"])
  }

  func testEachChoiceKeepsItsName() {
    let kept = { (name: String, values: [String]) in values.map { self.read(#"{"\#(name)":"\#($0)"}"#) } }
    XCTAssertEqual(kept("link_opens", ["InService", "Here"]).map(\.linkOpens), Settings.LinkOpens.allCases)
    XCTAssertEqual(kept("not_found", ["Ask", "Original", "Search"]).map(\.notFound), Settings.NotFound.allCases)
    XCTAssertEqual(kept("look", ["System", "Light", "Dark"]).map(\.look), Settings.Look.allCases)
    XCTAssertEqual(kept("color", ["Violet", "Ocean", "Forest", "Sunset", "Rose"]).map(\.tone), Settings.Tone.allCases)
  }

  func testTheWordsSizesGoFromSmallToLarge() {
    XCTAssertEqual(Settings.wordsScales, Settings.wordsScales.sorted())
    XCTAssertEqual(Settings.wordsScales.map { self.read(#"{"words_scale":\#($0)}"#).wordsScale }, Settings.wordsScales)
  }

  func testOneChoiceThatCanNotBeReadCostsOnlyItself() {
    let kept = read(#"{"look":"Sepia","color":"Rose","words_scale":99,"service":"NOBODY","new_one":1,"shows_latin":true}"#)
    XCTAssertEqual(kept, Settings(tone: .rose, showsLatin: true, wordsScale: 2))
    XCTAssertEqual(read(#"{"words_scale":0}"#).wordsScale, 0.6)
    for text in ["", "[]", "nothing"] { XCTAssertEqual(read(text), Settings(), text) }
  }

  func testWordsAreTranslatedIntoTheReadersLanguage() {
    let choices = Choices(shelf: PretendShelf(), reader: "es-CL")
    XCTAssertEqual(choices.target, "es-AR")
    choices.change { $0.translateInto = "ja" }
    XCTAssertEqual(choices.target, "ja")
  }

  func testALanguageNothingIsTranslatedIntoIsNotChosen() throws {
    for (kept, target) in [("es-ES", "es-ES"), ("es_ES", "en-US"), ("es", "en-US"), ("", "en-US")] {
      let shelf = PretendShelf()
      Choices(shelf: shelf, reader: "en-US").change { $0.translateInto = kept }
      XCTAssertEqual(Choices(shelf: shelf, reader: "en-US").target, target, kept)
    }
  }

  func testAFileLongerThanSettingsEverAreIsNone() throws {
    let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: file) }
    let shelf = FileShelf(file: file)
    var kept = Data(#"{"look":"Dark"}"#.utf8)
    kept.append(Data(repeating: UInt8(ascii: " "), count: 65_536 - kept.count))
    try kept.write(to: file)
    XCTAssertEqual(shelf.read(), kept)
    XCTAssertEqual(Choices(shelf: shelf, reader: "en-US").now, Settings(look: .dark))
    kept.append(UInt8(ascii: " "))
    try kept.write(to: file)
    XCTAssertNil(shelf.read())
    XCTAssertEqual(Choices(shelf: shelf, reader: "en-US").now, Settings())
    // Only as much of a gigabyte is read as it takes to tell.
    try FileHandle(forWritingTo: file).truncate(atOffset: 1 << 30)
    let before = mostMemory()
    XCTAssertNil(shelf.read())
    XCTAssertLessThan(mostMemory() - before, 1 << 28)
  }

  /// The most memory taken so far, in bytes.
  private func mostMemory() -> Int {
    var usage = rusage()
    getrusage(RUSAGE_SELF, &usage)
    return usage.ru_maxrss
  }

  func testAFileKeepsWhatItsGiven() throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let shelf = FileShelf(file: folder.appendingPathComponent("deep/settings.json"))
    XCTAssertNil(shelf.read())
    shelf.write(Data("one".utf8))
    shelf.write(Data("two".utf8))
    XCTAssertEqual(shelf.read(), Data("two".utf8))
    // Under a file there's no room for another: it's only not kept.
    let nowhere = FileShelf(file: folder.appendingPathComponent("deep/settings.json/more"))
    nowhere.write(Data("three".utf8))
    XCTAssertNil(nowhere.read())
  }
}
