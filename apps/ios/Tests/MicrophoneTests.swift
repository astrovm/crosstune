import XCTest

@testable import CrosstuneApp

@MainActor
final class MicrophoneTests: XCTestCase {
  /// 16 samples.
  private let blink = 0.001
  private let input = PretendMicrophone()

  /// The last of what's told of the sound, and why it ended.
  private func hear(seconds: Double, patience: Double = 5) async -> (sound: Data?, trouble: Microphone.Trouble?) {
    await hear(Microphone(input: input, patience: patience).listen(seconds: seconds))
  }

  private func hear(_ sounds: AsyncThrowingStream<Data, any Error>) async -> (sound: Data?, trouble: Microphone.Trouble?) {
    var last: Data?
    do {
      for try await sound in sounds { last = sound }
      return (last, nil)
    } catch {
      return (last, error as? Microphone.Trouble)
    }
  }

  func testEndsOnceItHasItsSeconds() async {
    input.hears = [.samples(Array(repeating: 1, count: 10)), .samples(Array(repeating: 2, count: 10)), .samples([3]), .lost]
    let heard = await hear(seconds: blink)
    XCTAssertEqual(heard.sound, Data((Array(repeating: 1, count: 10) + Array(repeating: 2, count: 6)).flatMap { [$0, 0] }))
    XCTAssertNil(heard.trouble)
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testTellsOfTheSoundAlongTheWay() async throws {
    var sounds = Microphone(input: input).listen(seconds: 10).makeAsyncIterator()
    await until("it's open") { input.hear != nil }
    input.hear?(.samples([1]))
    let first = try await sounds.next()
    XCTAssertEqual(first, Data([1, 0]))
    // Only the latest matters, as it has all before it.
    input.hear?(.samples([2]))
    input.hear?(.samples([3]))
    let later = try await sounds.next()
    XCTAssertEqual(later, Data([1, 0, 2, 0, 3, 0]))
    input.hear?(.leftScreen)
    let end = try await sounds.next()
    XCTAssertNil(end)
  }

  func testSaysWhenThePersonSaidNo() async {
    input.isAllowed = false
    let refused = await hear(seconds: 1)
    XCTAssertEqual(refused.trouble, .refused)
    XCTAssertEqual(input.did, [])
  }

  func testStaysClosedWhenLetGoOfWhileAsking() async {
    let microphone = Microphone(input: input)
    var listening: Task<Void, Never>?
    input.whileAsking = {
      listening?.cancel()
      // The microphone hears of it from another thread.
      while !Task.isCancelled { await Task.yield() }
    }
    listening = Task { _ = await hear(microphone.listen(seconds: 1)) }
    await listening?.value
    input.whileAsking = {}
    // It waits for the one before, so that one is over.
    input.hears = [.leftScreen]
    _ = await hear(microphone.listen(seconds: 1))
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testSaysWhenItCannotOpenAndClosesWhatDid() async {
    input.opens = false
    let failed = await hear(seconds: 1)
    XCTAssertEqual(failed.trouble, .unavailable)
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testSaysWhenACallTakesIt() async {
    input.hears = [.samples([3]), .lost]
    let lost = await hear(seconds: 1)
    XCTAssertEqual(lost.trouble, .unavailable)
    XCTAssertEqual(input.did, ["open", "close"])
  }

  func testHearsOnWhenHeadphonesGoInOrOut() async {
    var started = 0
    let changed = Sound.changed { started += 1 }
    input.hears = [.samples([1]), changed, .samples([2]), .leftScreen, changed]
    let heard = await hear(seconds: 1)
    XCTAssertEqual(heard.sound, Data([1, 0, 2, 0]))
    XCTAssertNil(heard.trouble)
    // One that comes once the listening is over starts nothing.
    XCTAssertEqual(started, 1)
    input.hears = [.samples([1]), .changed { throw CancellationError() }, .samples([2])]
    let lost = await hear(seconds: 1)
    XCTAssertEqual(lost.trouble, .unavailable)
  }

  func testGivesUpOnSoundThatDoesNotCome() async {
    let silent = await hear(seconds: 0.01, patience: 0.05)
    XCTAssertEqual(silent.trouble, .unavailable)
    input.hears = [.samples([3])]
    let short = await hear(seconds: 0.01, patience: 0.05)
    XCTAssertEqual(short.sound, Data([3, 0]))
    XCTAssertNil(short.trouble)
  }

  func testWaitsTwoSecondsForSoundUnlessItsToldOtherwise() async {
    var over: [String] = []
    var waiting: [Task<Void, Never>] = []
    // Each opens after the one before, so which is over first doesn't depend on how busy the computer is.
    let patiences: [(String, Double?)] = [("sooner", 1.5), ("its own", nil), ("later", 2.5)]
    for (name, patience) in patiences {
      let input = PretendMicrophone()
      let microphone = patience.map { Microphone(input: input, patience: $0) } ?? Microphone(input: input)
      waiting.append(
        Task {
          _ = await hear(microphone.listen(seconds: 0))
          over.append(name)
        })
      await until("\(name) is open") { input.hear != nil }
    }
    for one in waiting { await one.value }
    XCTAssertEqual(over, ["sooner", "its own", "later"])
  }

  func testWaitsItsSecondsAndMoreForSound() async throws {
    let hearing = Task { await hear(seconds: 0.2, patience: 2) }
    await until("it's open") { input.hear != nil }
    try await Task.sleep(for: .seconds(0.3))
    input.hear?(.samples(Array(repeating: 1, count: 3200)))
    let heard = await hearing.value
    XCTAssertEqual(heard.sound?.count, 6400)
    XCTAssertNil(heard.trouble)
  }

  func testLettingGoOfItClosesItForTheNext() async throws {
    let microphone = Microphone(input: input)
    let first = Task { await hear(microphone.listen(seconds: 10)) }
    await until("it's open") { input.hear != nil }
    let second = Task { await hear(microphone.listen(seconds: blink)) }
    try await Task.sleep(for: .milliseconds(50))
    XCTAssertEqual(input.did, ["open"])
    input.hears = [.samples(Array(repeating: 5, count: 16))]
    first.cancel()
    let heard = await second.value
    XCTAssertEqual(heard.sound?.count, 32)
    XCTAssertEqual(input.did, ["open", "close", "open", "close"])
  }
}
