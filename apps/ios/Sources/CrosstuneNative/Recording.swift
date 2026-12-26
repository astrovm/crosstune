import Foundation

/// So many seconds of sound, mono 16-bit at 16 kHz, as they're heard.
struct Recording {
  static let rate = 16_000
  /// More than a song needs to be named, and under 2 MB.
  private static let longest = 60.0

  let seconds: Double
  private let wanted: Int
  private var samples: [Int16] = []

  init(seconds: Double) {
    // This way around, as nothing compares with not-a-number.
    self.seconds = seconds > 0 ? min(seconds, Self.longest) : 0
    wanted = Int((self.seconds * Double(Self.rate)).rounded())
  }

  var isFull: Bool { samples.count == wanted }

  mutating func add(_ more: [Int16]) {
    samples += more.prefix(wanted - samples.count)
  }

  /// The samples' bytes, the lower one first.
  var data: Data {
    samples.map(\.littleEndian).withUnsafeBytes { Data($0) }
  }
}
