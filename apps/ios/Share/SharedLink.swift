import Foundation

/// What an app shares that can have a link in it. Which link is music, how one is written, where it ends in a sentence and what
/// the words around it say of the song is the core's to tell, so a text is handed to the app whole.
enum SharedLink {
  /// The most that's handed over, in bytes. A link has a few hundred.
  static let most = 4_000

  /// `text`, or only its web addresses when it's too long.
  static func inText(_ text: String) -> [String] {
    text.utf8.count < most ? [text] : text.matches(of: #/https?://\S+/#.ignoresCase()).map { String($0.output) }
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
