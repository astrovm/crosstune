import Foundation

/// The app's own address for a link, or a text of some, which the share extension opens: "crosstune://open?link=…".
enum OpenLink {
  static func address(for link: String) -> URL? {
    // As JavaScript's encodeURIComponent: left as it is, a "+" or "&" of the link's own would be read as the address's.
    let plain = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
    return link.addingPercentEncoding(withAllowedCharacters: plain).flatMap { URL(string: "crosstune://open?link=\($0)") }
  }

  /// The link inside, none in any other address.
  static func link(in address: URL) -> String? {
    guard address.scheme?.lowercased() == "crosstune", address.host == "open" else { return nil }
    let parts = URLComponents(url: address, resolvingAgainstBaseURL: false)?.queryItems
    return parts?.first { $0.name == "link" }?.value
  }
}
