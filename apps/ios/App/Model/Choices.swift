import Combine
import Foundation

/// Where what was chosen is kept.
@MainActor
protocol Shelf {
  func read() -> Data?
  func write(_ kept: Data)
}

/// A file of the app's own.
struct FileShelf: Shelf {
  /// Far more than settings ever take.
  private static let mostBytes = 64 * 1024

  let file: URL

  /// Nothing for a longer file, which is only read as far as it takes to tell.
  func read() -> Data? {
    guard let handle = try? FileHandle(forReadingFrom: file) else { return nil }
    guard let kept = try? handle.read(upToCount: Self.mostBytes + 1), kept.count <= Self.mostBytes else { return nil }
    return kept
  }

  /// What can't be kept is only for now.
  func write(_ kept: Data) {
    try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try? kept.write(to: file, options: .atomic)
  }
}

/// What's chosen now.
@MainActor
final class Choices: ObservableObject {
  @Published private(set) var now: Settings
  private let shelf: any Shelf
  /// The language the app speaks, as it's spoken where the person is: "es-AR".
  private let reader: String

  init(shelf: any Shelf, reader: String) {
    self.shelf = shelf
    self.reader = reader
    var kept = shelf.read().flatMap { try? JSONDecoder().decode(Settings.self, from: $0) } ?? Settings()
    // A language this version doesn't translate into is as if none was chosen.
    if let into = kept.translateInto, !translatedInto().contains(into) { kept.translateInto = nil }
    now = kept
  }

  func change(_ change: (inout Settings) -> Void) {
    change(&now)
    if let kept = try? JSONEncoder().encode(now) { shelf.write(kept) }
  }

  /// The language words are translated into.
  var target: String { now.translateInto ?? translatedFor(reader: reader) }
}
