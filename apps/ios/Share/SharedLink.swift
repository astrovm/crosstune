/// The link in what an app shares. Which one is music, how it's written and where it ends is the core's to tell, as it is of a
/// text that's pasted.
enum SharedLink {
  /// The most that's read of a text, in bytes: as many as a book has. An extension that takes more memory than iOS gives it is ended.
  static let mostRead = 500_000

  /// The first link to music in `text`, without the words around it. None in one that's too long to read.
  static func inText(_ text: String) -> String? {
    text.utf8.count > mostRead ? nil : linkIn(text: text)
  }
}
