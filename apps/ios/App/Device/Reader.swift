import Foundation

/// Who reads the app.
enum Reader {
  /// The language the app speaks, as it's spoken where the person is: "es-AR" when the app speaks "es" and that's what the
  /// phone is in. `spoken` are the person's languages, the most wanted first, and `own` those the app has.
  static func language(spoken: [String] = Locale.preferredLanguages, own: [String] = Bundle.main.localizations) -> String {
    func closest(_ wanted: [String]) -> String { Bundle.preferredLocalizations(from: own, forPreferences: wanted).first ?? "en" }
    func language(_ tag: String) -> Locale.LanguageCode? { Locale.Language(identifier: tag).languageCode }
    let speaks = closest(spoken)
    // One the app doesn't speak is taken for its first, which isn't what the person speaks.
    return spoken.first { closest([$0]) == speaks && language($0) == language(speaks) } ?? speaks
  }

  /// What a language calls itself, "Português (Brasil)", and Chinese by its script rather than by where it's written.
  static func name(of tag: String) -> String {
    let tag = ["zh-CN": "zh-Hans", "zh-TW": "zh-Hant"][tag] ?? tag
    let own = Locale(identifier: tag)
    let name = own.localizedString(forIdentifier: tag) ?? tag
    return name.prefix(1).uppercased(with: own) + name.dropFirst()
  }

  /// Two letters, or blank when unknown.
  static func country(_ locale: Locale = .current) -> String {
    locale.region?.identifier ?? ""
  }
}
