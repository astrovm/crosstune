import Foundation

/// What an app shares that can have a link in it. Which link is music, how one is written, where it ends in a sentence and what
/// the words around it say of the song is the core's to tell, so a text is handed to the app whole.
enum SharedLink {
  /// The most that's handed over, in bytes. A link has a few hundred.
  static let most = 4_000
  /// The most that's read of a text, in bytes: as many as a book has. An extension that takes more memory than iOS gives it is ended.
  static let mostRead = 500_000
  /// The most a line that names a song has, in bytes.
  static let mostOfAName = 500

  /// `text`, or only its addresses when it's too long to hand over, and nothing when it's too long to read.
  static func inText(_ text: String) -> [String] {
    if text.utf8.count < most { return [text] }
    guard text.utf8.count <= mostRead else { return [] }
    let lines = self.lines(of: text)
    let links = lines.flatMap(links(in:))
    // A phone that names what it hears shares the song on a line, and a search for it on the next, at the end of the text: neither
    // says the song to the core alone.
    guard let last = lines.last, links.last == last, let song = lines.dropLast().last, self.links(in: song).isEmpty,
      song.utf8.count < mostOfAName
    else { return links }
    return links.dropLast() + ["\(song)\n\(last)"]
  }

  /// Whether `text` has an address in it, music's or not.
  static func hasLink(_ text: String) -> Bool { lines(of: text).contains { !links(in: $0).isEmpty } }

  private static func lines(of text: String) -> [String] {
    text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
  }

  private static func links(in line: String) -> [String] {
    // Up to what the core ends one at, so what follows it doesn't make it too long to hand over. An apostrophe inside a word is no quote.
    let link = #/https?://(?:[\p{L}\p{N}]'(?=[\p{L}\p{N}])|[^\s"'<>「」『』（）【】])+/#.ignoresCase().matchingSemantics(.unicodeScalar)
    let onTheWeb = line.matches(of: link).map { String($0.output) }
    guard onTheWeb.isEmpty else { return onTheWeb }
    // "spotify:track:…", or one without its "https://", is one only when it's all of its line.
    return line.contains { ":/".contains($0) } && !line.contains(where: \.isWhitespace) ? [line] : []
  }

  /// A text of the first of the parts that fit, each once, whole and on lines of its own: part of a link would lead elsewhere.
  static func together(_ parts: [String]) -> String? {
    var text = ""
    var had: Set<String> = [""]
    for part in parts.map({ $0.trimmingCharacters(in: .whitespacesAndNewlines) })
    where text.utf8.count + part.utf8.count < most && had.insert(part).inserted {
      text += text.isEmpty ? part : "\n" + part
    }
    return text.isEmpty ? nil : text
  }
}
