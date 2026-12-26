import Foundation

extension Phrase {
  /// What it says in the language the app speaks.
  var text: String { Bundle.main.localizedString(forKey: rawValue, value: nil, table: nil) }

  /// A text with these in its places.
  func text(_ names: String...) -> String { String(format: text, arguments: names) }
}
