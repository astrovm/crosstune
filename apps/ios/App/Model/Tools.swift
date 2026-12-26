import Foundation

/// The app's own clock, which tests move by hand.
@MainActor
protocol AppClock: Sendable {
  var nowMs: Int64 { get }
  /// Returns sooner when its task is cancelled.
  func sleep(ms: UInt64) async
}

/// The phone's, counting from the first time it's asked.
struct SystemClock: AppClock {
  private let start = ContinuousClock.now

  var nowMs: Int64 { Int64(start.duration(to: .now) / .milliseconds(1)) }

  func sleep(ms: UInt64) async {
    try? await Task.sleep(for: .milliseconds(ms))
  }
}

/// What the app does outside of itself.
@MainActor
protocol Hands {
  /// Opens an address in the app it's for, or in the browser.
  func open(_ address: String)
  /// Opens the app's own page in the phone's settings.
  func openSettings()
  func copy(_ text: String)
}

/// What the app is made with.
@MainActor
struct Tools {
  let core: Crosstune
  let clock: any AppClock
  let music: AppleMusic
  let microphone: Microphone
  let choices: Choices
  let hands: any Hands
}
