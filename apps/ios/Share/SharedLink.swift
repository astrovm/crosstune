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
    let reader = Reader()
    let links = lines.flatMap(reader.links(in:))
    // A phone that names what it hears shares the song on a line, and a search for it on the next, at the end of the text: neither
    // says the song to the core alone.
    guard let last = lines.last, links.last == last, let song = lines.dropLast().last, reader.links(in: song).isEmpty,
      song.utf8.count < mostOfAName
    else { return links }
    return links.dropLast() + ["\(song)\n\(last)"]
  }

  /// What to copy of `text` for the app to read, where words with no link among them would be a song's name to look for: all of it
  /// with an address on the web, which names no song, and otherwise only its words that are an address. Nothing when it has none.
  static func toCopy(of text: String) -> String? {
    let reader = Reader()
    if text.contains(reader.onTheWeb) { return text }
    let links = lines(of: text).flatMap(reader.links(in:))
    return links.isEmpty ? nil : links.joined(separator: "\n")
  }

  private static func lines(of text: String) -> [String] {
    text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
  }

  /// Finds the links of a text's lines, with patterns made once for all of them: a text can have a hundred thousand.
  private struct Reader {
    /// An address up to what the core ends one at, so what follows it doesn't make it too long to hand over. An apostrophe inside a
    /// word is no quote.
    let onTheWeb = #/https?://(?:[\p{L}\p{N}]'(?=[\p{L}\p{N}])|[^\s"'<>「」『』（）【】])+/#.ignoresCase()
      .matchingSemantics(.unicodeScalar)
    private let port = #/\.?(?::\d+)?$/#
    /// What the core takes to be around a link, an apostrophe aside.
    private static let quotes: Set<Character> = ["\"", "<", ">", "「", "」", "『", "』", "（", "）", "【", "】"]

    /// A line's links in their order, as the first that's music is the one that opens.
    func links(in line: String) -> [String] {
      var links: [String] = []
      var from = line.startIndex
      for address in line.matches(of: onTheWeb) {
        links += addresses(among: line[from..<address.range.lowerBound]) + [String(address.output)]
        from = address.range.upperBound
      }
      return links + addresses(among: line[from...])
    }

    /// The words that are an address without its "https://", each from its first letter: what a sentence leaves after one is for the
    /// core to cut.
    private func addresses(among words: Substring) -> [String] {
      let words = words.split { $0.isWhitespace || Self.quotes.contains($0) }
      return words.map { word in String(word.drop { !$0.isLetter && !$0.isNumber }) }.filter(isAnAddress)
    }

    /// Whether a word is "spotify:track:…", or an address without its "https://", which can say its port. "18:30" is none, nor is
    /// "and/or".
    private func isAnAddress(_ word: String) -> Bool {
      if word.prefix(8).lowercased() == "spotify:" { return true }
      guard let slash = word.firstIndex(of: "/") else { return false }
      let host = word[..<slash].replacing(port, with: "")
      guard let dot = host.lastIndex(of: ".") else { return false }
      let domain = host[dot...].dropFirst()
      return domain.count >= 2 && domain.allSatisfy(\.isLetter)
    }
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
