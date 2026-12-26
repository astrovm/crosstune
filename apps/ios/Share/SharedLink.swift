import Foundation

/// The links in what an app shares. Which of them is music, and where one ends in a sentence, is the core's to tell, so all
/// are handed to the app.
enum SharedLink {
  /// The most that's handed over, in bytes. A link has a few hundred.
  static let most = 4_000

  /// Each web address in `text`, up to the next space.
  static func inText(_ text: String) -> [String] {
    text.matches(of: #/https?://\S+/#.ignoresCase()).map { String($0.output) }
  }

  /// `address` when it's a web one: a file or an app's own has no song Crosstune knows.
  static func whole(_ address: String) -> [String] {
    address.wholeMatch(of: #/https?://.+/#.ignoresCase()) == nil ? [] : [address]
  }

  /// A text of the first of the links that fit, each once and whole: part of one would lead elsewhere.
  static func together(_ links: [String]) -> String? {
    var text = ""
    var had: Set<String> = []
    for link in links where text.utf8.count + link.utf8.count < most && had.insert(link).inserted {
      text += text.isEmpty ? link : " " + link
    }
    return text.isEmpty ? nil : text
  }
}
