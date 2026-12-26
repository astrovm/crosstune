import Foundation

/// The link in what an app shares, and how it's handed to Crosstune.
enum SharedLink {
  /// The first link in `text`, as the Android app's MusicLinks.kt finds it: up to a space, a quote or a bracket, which
  /// often go around it, and without the end of the sentence it's in.
  static func inText(_ text: String) -> String? {
    guard let start = text.range(of: "https?://", options: [.regularExpression, .caseInsensitive]) else { return nil }
    var link = text[start.lowerBound...].prefix { !$0.isWhitespace && !"\"'<>「」『』（）【】".contains($0) }
    while let last = link.last, ".,;:!?)]}。、".contains(last) { link.removeLast() }
    // Nothing after the "://", which also ends in a character of the above.
    return link.count > text[start].count ? String(link) : nil
  }

  /// `address` as it is, when it's a web one: a file or an app's own has no song Crosstune knows.
  static func whole(_ address: String) -> String? {
    address.range(of: "^https?://.", options: [.regularExpression, .caseInsensitive]) == nil ? nil : address
  }

  /// What opens Crosstune on `link`.
  static func opening(_ link: String) -> URL? {
    // As JavaScript's encodeURIComponent: left as it is, a "+" or "&" of the link's own would be read as the address's.
    let plain = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
    return link.addingPercentEncoding(withAllowedCharacters: plain).flatMap { URL(string: "crosstune://open?url=\($0)") }
  }
}
