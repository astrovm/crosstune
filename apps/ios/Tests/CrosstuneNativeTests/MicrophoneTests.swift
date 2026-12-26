import XCTest

@testable import CrosstuneNative

@MainActor
private final class FakeInput: AudioInput {
  var allowed = true
  var opens = true
  /// What to do while iOS is asking the person.
  var whileAsking: () -> Void = {}
  /// What's heard as soon as it opens.
  var heard: [Heard] = []
  var hear: ((Heard) -> Void)?
  var did: [String] = []

  func ask() async -> Bool {
    whileAsking()
    return allowed
  }
  func open(_ hear: @escaping @MainActor (Heard) -> Void) throws {
    did.append("open")
    guard opens else { throw CancellationError() }
    self.hear = hear
    heard.forEach(hear)
  }
  func close() { did.append("close") }
}

@MainActor
final class MicrophoneTests: XCTestCase {
  /// 16 samples.
  private let blink = 0.001

  private func microphone(_ input: FakeInput, patience: Double = 5) -> Microphone {
    Microphone(input: input, patience: patience)
  }

  /// Waits until `input` is open, and gives how to make it hear.
  private func opened(_ input: FakeInput) async throws -> (Heard) -> Void {
    for _ in 1...200 where input.hear == nil { try await Task.sleep(for: .milliseconds(5)) }
    return try XCTUnwrap(input.hear)
  }

  func testAnswersOnceItHasItsSeconds() async throws {
    let input = FakeInput()
    input.heard = [.sound(Array(repeating: 1, count: 10)), .sound(Array(repeating: 2, count: 10)), .lost]
    let sound = try await microphone(input).listen(seconds: blink)
    XCTAssertEqual(sound, Data((Array(repeating: 1, count: 10) + Array(repeating: 2, count: 6)).flatMap { [$0, 0] }))
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testStopAnswersWithWhatItHas() async throws {
    let input = FakeInput()
    let microphone = microphone(input)
    async let listening = microphone.listen(seconds: 10)
    let hear = try await opened(input)
    hear(.sound([3]))
    microphone.stop()
    // Too late to count.
    hear(.sound([4]))
    hear(.lost)
    let sound = try await listening
    XCTAssertEqual(sound, Data([3, 0]))
    XCTAssertEqual(input.did, ["open", "close"])
    microphone.stop()
  }

  func testLeavingTheScreenAnswersWithWhatItHas() async throws {
    let input = FakeInput()
    input.heard = [.sound([3]), .leftScreen]
    let sound = try await microphone(input).listen(seconds: 10)
    XCTAssertEqual(sound, Data([3, 0]))
  }

  func testSaysWhenThePersonSaidNo() async {
    let input = FakeInput()
    input.allowed = false
    let refused = await failure { _ = try await self.microphone(input).listen(seconds: 1) }
    XCTAssertEqual(refused, .microphoneDenied)
    XCTAssertEqual(input.did, [])
  }

  func testStaysClosedWhenStoppedWhileAsking() async throws {
    let input = FakeInput()
    let microphone = microphone(input)
    input.whileAsking = { microphone.stop() }
    let sound = try await microphone.listen(seconds: 1)
    XCTAssertEqual(sound, Data())
    XCTAssertEqual(input.did, [])
  }

  func testNeedsNoMicrophoneForNoTime() async throws {
    let input = FakeInput()
    let sound = try await microphone(input).listen(seconds: 0)
    XCTAssertEqual(sound, Data())
    XCTAssertEqual(input.did, [])
  }

  func testSaysWhenItCannotOpenAndClosesWhatDid() async {
    let input = FakeInput()
    input.opens = false
    let failed = await failure { _ = try await self.microphone(input).listen(seconds: 1) }
    XCTAssertEqual(failed, .microphoneUnavailable)
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testSaysWhenACallTakesIt() async {
    let input = FakeInput()
    input.heard = [.sound([3]), .lost]
    let lost = await failure { _ = try await self.microphone(input).listen(seconds: 1) }
    XCTAssertEqual(lost, .microphoneUnavailable)
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testGivesUpOnSoundThatDoesNotCome() async throws {
    let input = FakeInput()
    let silent = await failure { _ = try await self.microphone(input, patience: 0.05).listen(seconds: 0.01) }
    XCTAssertEqual(silent, .microphoneUnavailable)
    input.heard = [.sound([3])]
    let sound = try await microphone(input, patience: 0.05).listen(seconds: 0.01)
    XCTAssertEqual(sound, Data([3, 0]))
  }

  func testWaitsItsSecondsAndMoreForSound() async throws {
    let input = FakeInput()
    let microphone = microphone(input, patience: 0.2)
    async let listening = microphone.listen(seconds: 0.2)
    let hear = try await opened(input)
    try await Task.sleep(for: .seconds(0.3))
    hear(.sound(Array(repeating: 1, count: 3200)))
    let sound = try await listening
    XCTAssertEqual(sound.count, 6400)
  }

  func testOneListensAtATime() async throws {
    let input = FakeInput()
    let microphone = microphone(input)
    async let first = microphone.listen(seconds: 10)
    let hear = try await opened(input)
    let second = await failure { _ = try await microphone.listen(seconds: 1) }
    XCTAssertEqual(second, .microphoneUnavailable)
    XCTAssertEqual(input.did, ["open"])
    hear(.sound([1]))
    microphone.stop()
    let sound = try await first
    XCTAssertEqual(sound, Data([1, 0]))
    input.heard = [.sound(Array(repeating: 5, count: 16))]
    let again = try await microphone.listen(seconds: blink)
    XCTAssertEqual(again.count, 32)
  }

  func testStopsWithTheTaskThatListens() async throws {
    let input = FakeInput()
    let microphone = microphone(input)
    let listening = Task { try await microphone.listen(seconds: 10) }
    let hear = try await opened(input)
    hear(.sound([1]))
    let cancelled = ContinuousClock.now
    listening.cancel()
    let sound = try await listening.value
    XCTAssertLessThan(cancelled.duration(to: .now), .seconds(5), "it went on listening")
    XCTAssertEqual(sound, Data([1, 0]))
    XCTAssertEqual(input.did, ["open", "close"])
  }
}
