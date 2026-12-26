/// What's told of a text's language, as Detected in extension/src/translation.ts: how much of it is in each, most first.
public struct Detected: Encodable, Equatable, Sendable {
  public struct Language: Encodable, Equatable, Sendable {
    public var language: String
    public var percentage: Int
  }

  public var isReliable: Bool
  public var languages: [Language]
}

extension Detected {
  /// A line of a text: how many letters it has, and how likely each language is for it, of 1.
  struct Line {
    var letters: Int
    var likely: [String: Double]
  }

  /// Under this a line says nothing: "Oh oh oh" is Indonesian at 0.67.
  private static let sure = 0.8

  init(_ lines: [Line]) {
    var told: [String: Int] = [:]
    for line in lines where line.letters > 0 {
      // Chinese as one: its characters tell which of the two it is, and translation.ts reads them.
      let likely = Dictionary(line.likely.map { ($0.key.hasPrefix("zh") ? "zh" : $0.key, $0.value) }, uniquingKeysWith: +)
      guard let top = likely.max(by: { $0.value < $1.value }), top.value >= Self.sure else { continue }
      told[top.key, default: 0] += line.letters
    }
    let sure = told.values.reduce(0, +)
    let all = lines.reduce(0) { $0 + $1.letters }
    // A few sure lines among many that aren't don't make a song theirs.
    isReliable = sure > 0 && sure * 2 >= all
    languages = told.sorted { ($1.value, $0.key) < ($0.value, $1.key) }
      .map { Language(language: $0.key, percentage: Int((Double($0.value) / Double(sure) * 100).rounded())) }
  }
}

#if canImport(NaturalLanguage)
import NaturalLanguage

/// Line by line: asked of a whole song, iOS names one language, and is as sure of it with half the lines in another.
public func detectLanguage(_ text: String) -> Detected {
  Detected(
    text.split(whereSeparator: \.isNewline).map { line in
      let recognizer = NLLanguageRecognizer()
      recognizer.processString(String(line))
      let likely = recognizer.languageHypotheses(withMaximum: 3).reduce(into: [:]) { $0[$1.key.rawValue] = $1.value }
      return Detected.Line(letters: line.filter(\.isLetter).count, likely: likely)
    })
}
#endif
