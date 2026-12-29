import XCTest

@testable import CrosstuneApp

final class ReaderTests: XCTestCase {
  private let own = ["en", "es", "pt-BR", "zh-Hans", "zh-Hant"]

  func testTheLanguageIsTheOneTheAppSpeaksAsThePersonDoes() {
    for (spoken, language) in [
      (["es-AR", "en-US"], "es-AR"), (["sv-SE", "es-419", "en"], "es-419"), (["pt-PT"], "pt-PT"), (["zh-HK"], "zh-HK"),
      (["en-GB"], "en-GB"), (["es-AR", "es-ES"], "es-AR"),
    ] {
      XCTAssertEqual(Reader.language(spoken: spoken, own: own), language)
    }
    // None of theirs: the app speaks its first.
    XCTAssertEqual(Reader.language(spoken: ["sv-SE"], own: own), "en")
    XCTAssertEqual(Reader.language(spoken: ["sv-SE", "es-MX"], own: own), "es-MX")
    XCTAssertEqual(Reader.language(spoken: ["sv-SE"], own: []), "en")
  }

  func testALanguageIsNamedAsItNamesItself() {
    XCTAssertEqual(
      ["es", "pt-BR", "ja", "zh-CN", "zh-TW"].map(Reader.name), ["Español", "Português (Brasil)", "日本語", "简体中文", "繁體中文"])
  }

  func testACountryIsNamedWhenItsKnown() {
    XCTAssertEqual(Reader.country(Locale(identifier: "es_AR")), "AR")
    XCTAssertEqual(Reader.country(Locale(identifier: "es")), "")
  }
}
