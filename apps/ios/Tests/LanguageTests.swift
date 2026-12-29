import XCTest

@testable import CrosstuneApp

final class LanguageTests: XCTestCase {
  private func told(_ lines: [(Int, [String: Double])]) -> Told? {
    Told(lines.map { ToldLine(letters: $0.0, likely: $0.1) })
  }

  func testTellsHowMuchOfTheTextIsInTheMost() {
    XCTAssertEqual(told([(30, ["en": 0.99]), (50, ["ko": 1]), (20, ["en": 0.8, "nl": 0.2])]), Told(tag: "en", confidence: 0.5))
    XCTAssertEqual(told([(10, ["fr": 1]), (10, ["en": 1]), (5, ["ja": 1])]), Told(tag: "en", confidence: 0.4))
    // A line can be a single character.
    XCTAssertEqual(told([(1, ["ja": 0.9])]), Told(tag: "ja", confidence: 1))
  }

  func testAnUnsureLineSaysNothing() {
    XCTAssertEqual(told([(30, ["en": 0.99]), (8, ["id": 0.67, "de": 0.16])]), Told(tag: "en", confidence: 1))
    XCTAssertNil(told([(30, ["en": 0.79])]))
  }

  func testAFewSureLinesAmongManyAreNotEnough() {
    XCTAssertEqual(told([(10, ["en": 1]), (10, ["hr": 0.6])]), Told(tag: "en", confidence: 1))
    XCTAssertNil(told([(10, ["en": 1]), (11, ["hr": 0.6])]))
  }

  func testChineseIsOne() {
    let chinese = told([(4, ["zh-Hant": 0.606, "zh-Hans": 0.39, "ja": 0.004]), (9, ["zh-Hans": 1])])
    XCTAssertEqual(chinese, Told(tag: "zh", confidence: 1))
  }

  func testNothingIsInNoLanguage() {
    XCTAssertNil(told([]))
    XCTAssertNil(told([(0, [:])]))
    XCTAssertNil(told([(0, ["en": 1])]))
  }

  #if canImport(NaturalLanguage)
  func testKnowsASong() {
    let songs = [
      "I walk along the empty street tonight\nThe rain is falling and I miss your light\nOh oh oh": "en",
      "Quiero bailar contigo toda la noche\nLas luces bajas y la música fuerte": "es",
      "君の名前を呼ぶよ\n夜空に輝く星のように": "ja",
      "我們說過的話還記得嗎\n天空很高": "zh",
    ]
    for (words, tag) in songs { XCTAssertEqual(Told(ofLanguageIn: words), Told(tag: tag, confidence: 1), words) }
    for nothing in ["Oh oh oh", "123\n\n456", ""] { XCTAssertNil(Told(ofLanguageIn: nothing), nothing) }
  }

  func testASongInTwoLanguagesIsNotTakenForOneOfThem() throws {
    for song in [
      "I want to dance with you all night long\nThe lights are low and the music is loud\nQuiero bailar contigo toda la noche\nLas luces bajas y la música fuerte",
      "사랑해 너를 정말 사랑해\nLike dynamite tonight\n오늘 밤 함께 있어줘\nShining through the city",
    ] {
      XCTAssertLessThan(try XCTUnwrap(Told(ofLanguageIn: song)).confidence, 0.8, song)
    }
  }
  #endif
}
