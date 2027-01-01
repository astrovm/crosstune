import Foundation

/// So many seconds of sound, mono 16-bit at 16 kHz, as they're heard.
struct Recording {
  static let rate = 16_000

  private let wanted: Int
  private var samples: [Int16] = []

  init(seconds: Double) {
    wanted = Int((seconds * Double(Self.rate)).rounded())
  }

  var isFull: Bool { samples.count == wanted }

  mutating func add(_ more: [Int16]) {
    samples += more.prefix(wanted - samples.count)
  }

  /// The samples' bytes, the lower one first.
  var data: Data {
    samples.map(\.littleEndian).withUnsafeBytes { Data($0) }
  }

  /// How long a sound of these bytes lasts.
  static func lastsMs(_ sound: Data) -> Int64 {
    Int64(sound.count / 2 * 1000 / rate)
  }
}
