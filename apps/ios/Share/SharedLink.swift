import Foundation

/// What an app shares that has a link in it. Which link is music, where one ends in a sentence and what the words around it say
/// of the song is the core's to tell, so a text is handed to the app whole.
enum SharedLink {
  /// The most that's handed over, in bytes. A link has a few hundred.
  static let most = 4_000

  /// `text` when it has a web address in it or is Spotify's own for an item, or only its web addresses when it's too long.
  static func inText(_ text: String) -> [String] {
    let links = text.matches(of: #/https?://\S+/#.ignoresCase()).map { String($0.output) }
    if links.isEmpty { return text.contains(#/^\s*spotify:\S+\s*$/#.ignoresCase()) ? [text] : [] }
    return text.utf8.count < most ? [text] : links
  }

  /// `address` when it's a web one or Spotify's own: a file or another app's has no song Crosstune knows.
  static func whole(_ address: String) -> [String] {
    address.wholeMatch(of: #/(?:https?://|spotify:).+/#.ignoresCase()) == nil ? [] : [address]
  }

  /// A text of the first of the parts that fit, each once and whole: part of a link would lead elsewhere.
  static func together(_ parts: [String]) -> String? {
    var text = ""
    var had: Set<String> = []
    for part in parts where text.utf8.count + part.utf8.count < most && had.insert(part).inserted {
      text += text.isEmpty ? part : "\n" + part
    }
    return text.isEmpty ? nil : text
  }
}
