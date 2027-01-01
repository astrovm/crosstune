/// A line of a text: how many letters it has, and how likely each language is for it, of 1.
struct ToldLine {
  var letters: Int
  var likely: [String: Double]
}

extension Told {
  /// Under this a line says nothing: "Oh oh oh" is Indonesian at 0.67.
  private static let sure = 0.8

  /// The language most of a text is in, and how much of it, or nothing when too little of it tells.
  init?(_ lines: [ToldLine]) {
    var told: [String: Int] = [:]
    for line in lines where line.letters > 0 {
      // Chinese as one: its characters tell which of the two it is, and the core reads them.
      let likely = Dictionary(line.likely.map { ($0.key.hasPrefix("zh") ? "zh" : $0.key, $0.value) }, uniquingKeysWith: +)
      guard let top = likely.max(by: { $0.value < $1.value }), top.value >= Self.sure else { continue }
      told[top.key, default: 0] += line.letters
    }
    let sure = told.values.reduce(0, +)
    let all = lines.reduce(0) { $0 + $1.letters }
    // A few sure lines among many that aren't don't make a song theirs.
    guard let most = told.max(by: { ($0.value, $1.key) < ($1.value, $0.key) }), sure * 2 >= all else { return nil }
    self.init(tag: most.key, confidence: Float(most.value) / Float(sure))
  }
}

#if canImport(NaturalLanguage)
import NaturalLanguage

extension Told {
  /// Line by line: asked of a whole song, iOS names one language, and is as sure of it with half the lines in another.
  init?(ofLanguageIn text: String) {
    self.init(
      text.split(whereSeparator: \.isNewline).map { line in
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(String(line))
        let likely = recognizer.languageHypotheses(withMaximum: 3).reduce(into: [:]) { $0[$1.key.rawValue] = $1.value }
        return ToldLine(letters: line.filter(\.isLetter).count, likely: likely)
      })
  }
}
#endif
