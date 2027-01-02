import Foundation

/// What the person chose, kept under the names the desktop app has.
struct Settings: Equatable {
  /// What a link opened with Crosstune does.
  enum LinkOpens: String, Codable, CaseIterable {
    case inService = "InService"
    case here = "Here"
  }

  /// What a song the service doesn't have does.
  enum NotFound: String, Codable, CaseIterable {
    case ask = "Ask"
    case original = "Original"
    case search = "Search"
  }

  enum Look: String, Codable, CaseIterable {
    case system = "System"
    case light = "Light"
    case dark = "Dark"
  }

  enum Tone: String, Codable, CaseIterable {
    case violet = "Violet"
    case ocean = "Ocean"
    case forest = "Forest"
    case sunset = "Sunset"
    case rose = "Rose"
  }

  /// How large the words can be, 1 as they come.
  static let wordsScales = [0.6, 0.8, 1, 1.25, 1.5, 2]

  /// The music service things open in, none until it's chosen.
  var service: Service?
  var linkOpens = LinkOpens.inService
  var notFound = NotFound.ask
  var look = Look.system
  var tone = Tone.violet
  /// The tag of the language words are translated into, none for the app's.
  var translateInto: String?
  /// Kana over kanji, and pinyin over Chinese.
  var showsReadings = false
  var showsLatin = false
  var showsTranslation = false
  var wordsScale = 1.0
}

extension Settings: Codable {
  private enum Key: String, CodingKey {
    case service, look
    case linkOpens = "link_opens"
    case notFound = "not_found"
    case tone = "color"
    case translateInto = "translate_into"
    case showsReadings = "shows_readings"
    case showsLatin = "shows_latin"
    case showsTranslation = "shows_translation"
    case wordsScale = "words_scale"
  }

  /// A choice this version doesn't know, or that can't be read, costs only itself.
  init(from decoder: any Decoder) throws {
    self.init()
    let kept = try decoder.container(keyedBy: Key.self)
    func read<Value: Decodable>(_ key: Key, _ into: WritableKeyPath<Settings, Value>) {
      if let value = try? kept.decode(Value.self, forKey: key) { self[keyPath: into] = value }
    }
    service = (try? kept.decode(String.self, forKey: .service)).flatMap(serviceFromKey)
    read(.linkOpens, \.linkOpens)
    read(.notFound, \.notFound)
    read(.look, \.look)
    read(.tone, \.tone)
    translateInto = try? kept.decode(String.self, forKey: .translateInto)
    read(.showsReadings, \.showsReadings)
    read(.showsLatin, \.showsLatin)
    read(.showsTranslation, \.showsTranslation)
    read(.wordsScale, \.wordsScale)
    let sizes = Self.wordsScales
    wordsScale = min(max(wordsScale, sizes[0]), sizes[sizes.count - 1])
  }

  func encode(to encoder: any Encoder) throws {
    var kept = encoder.container(keyedBy: Key.self)
    try kept.encodeIfPresent(service.map(serviceKey), forKey: .service)
    try kept.encode(linkOpens, forKey: .linkOpens)
    try kept.encode(notFound, forKey: .notFound)
    try kept.encode(look, forKey: .look)
    try kept.encode(tone, forKey: .tone)
    try kept.encodeIfPresent(translateInto, forKey: .translateInto)
    try kept.encode(showsReadings, forKey: .showsReadings)
    try kept.encode(showsLatin, forKey: .showsLatin)
    try kept.encode(showsTranslation, forKey: .showsTranslation)
    try kept.encode(wordsScale, forKey: .wordsScale)
  }
}
