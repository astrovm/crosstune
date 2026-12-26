import XCTest

@testable import CrosstuneNative

final class LanguageTests: XCTestCase {
  private func told(_ lines: [(Int, [String: Double])]) -> String {
    let detected = Detected(lines.map { Detected.Line(letters: $0.0, likely: $0.1) })
    return "\(detected.isReliable) " + detected.languages.map { "\($0.language) \($0.percentage)" }.joined(separator: ", ")
  }

  func testTellsHowMuchOfTheTextIsInEach() {
    XCTAssertEqual(told([(30, ["en": 0.99]), (50, ["ko": 1]), (10, ["en": 0.8, "nl": 0.2])]), "true ko 56, en 44")
    XCTAssertEqual(told([(10, ["fr": 1]), (10, ["en": 1])]), "true en 50, fr 50")
  }

  func testAnUnsureLineSaysNothing() {
    XCTAssertEqual(told([(30, ["en": 0.99]), (8, ["id": 0.67, "de": 0.16])]), "true en 100")
    XCTAssertEqual(told([(30, ["en": 0.79])]), "false ")
  }

  func testAFewSureLinesAmongManyAreNotEnough() {
    XCTAssertEqual(told([(10, ["en": 1]), (10, ["hr": 0.6])]), "true en 100")
    XCTAssertEqual(told([(10, ["en": 1]), (11, ["hr": 0.6])]), "false en 100")
  }

  func testChineseIsOne() {
    XCTAssertEqual(told([(4, ["zh-Hant": 0.606, "zh-Hans": 0.39, "ja": 0.004]), (9, ["zh-Hans": 1])]), "true zh 100")
  }

  func testNothingIsInNoLanguage() {
    XCTAssertEqual(told([]), "false ")
    XCTAssertEqual(told([(0, [:])]), "false ")
    XCTAssertEqual(told([(0, ["en": 1])]), "false ")
  }

  #if canImport(NaturalLanguage)
  private func top(_ text: String) -> String {
    let detected = detectLanguage(text)
    return detected.isReliable ? detected.languages.first.map { "\($0.language) \($0.percentage)" } ?? "" : "?"
  }

  func testKnowsASong() {
    XCTAssertEqual(top("Is this the real life? Is this just fantasy?\nCaught in a landslide, no escape from reality\nOh oh oh"), "en 100")
    XCTAssertEqual(top("Quiero bailar contigo toda la noche\nLas luces bajas y la música fuerte"), "es 100")
    XCTAssertEqual(top("君の名前を呼ぶよ\n夜空に輝く星のように"), "ja 100")
    XCTAssertEqual(top("我們說過的話還記得嗎\n天空很高"), "zh 100")
    XCTAssertEqual(top("Oh oh oh"), "?")
    XCTAssertEqual(top("123\n\n456"), "?")
    XCTAssertEqual(top(""), "?")
  }

  func testASongInTwoLanguagesIsNotTakenForOneOfThem() {
    for song in [
      "I want to dance with you all night long\nThe lights are low and the music is loud\nQuiero bailar contigo toda la noche\nLas luces bajas y la música fuerte",
      "사랑해 너를 정말 사랑해\nLike dynamite tonight\n오늘 밤 함께 있어줘\nShining through the city",
    ] {
      let languages = detectLanguage(song).languages
      XCTAssertEqual(languages.count, 2, song)
      XCTAssertLessThan(languages.first?.percentage ?? 100, 80, song)
    }
  }
  #endif
}
