import XCTest

@testable import CrosstuneApp

/// A clock that's moved by hand.
@MainActor
final class HandClock: AppClock {
  /// What to do the next time the app looks at it.
  var whenRead: () -> Void = {}
  /// How many times the app looked at it.
  private(set) var looks = 0
  private var time: Int64 = 0
  private var sleepers: [Int: (untilMs: Int64, wake: CheckedContinuation<Void, Never>)] = [:]
  private var count = 0

  var nowMs: Int64 {
    looks += 1
    let act = whenRead
    whenRead = {}
    act()
    return time
  }

  func sleep(ms: UInt64) async {
    count += 1
    let id = count
    await withTaskCancellationHandler {
      if Task.isCancelled { return }
      await withCheckedContinuation { sleepers[id] = (time + Int64(ms), $0) }
    } onCancel: {
      Task { @MainActor in sleepers.removeValue(forKey: id)?.wake.resume() }
    }
  }

  /// Lets a while go by, waking each sleeper at its time.
  func pass(_ ms: Int64) async {
    let end = time + ms
    while true {
      await settle()
      guard let next = sleepers.min(by: { $0.value.untilMs < $1.value.untilMs }), next.value.untilMs <= end else { break }
      time = max(time, next.value.untilMs)
      sleepers.removeValue(forKey: next.key)?.wake.resume()
    }
    time = end
    await settle()
  }
}

/// Lets everything that's ready be done. What another thread hands over, on a busy computer, needs a moment too.
@MainActor
func settle() async {
  for _ in 1...3 {
    for _ in 1...20 { await Task.yield() }
    try? await Task.sleep(for: .milliseconds(1))
  }
}

/// Waits until something is so, and fails when it never is.
@MainActor
func until(_ what: String, file: StaticString = #filePath, line: UInt = #line, _ isSo: () -> Bool) async {
  for _ in 1...2_000 {
    if isSo() { return }
    try? await Task.sleep(for: .milliseconds(10))
  }
  XCTFail("never: \(what)", file: file, line: line)
}

/// The app, and all there is around it.
@MainActor
final class World {
  let clock = HandClock()
  let phone: PretendPhone
  let player: PretendPlayer
  let microphone = PretendMicrophone()
  let hands = PretendHands()
  let shelf: PretendShelf
  let tools: Tools
  let app: AppModel
  private let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)

  init(
    settings: String = "", access: AppleMusic.Access = .allowed, track: Track? = nil,
    answers: [(String, String)] = PretendWeb.answers
  ) {
    phone = PretendPhone(answers: answers, clock: clock)
    player = PretendPlayer(access: access, track: track, clock: clock)
    shelf = PretendShelf(settings)
    tools = Tools(
      core: Crosstune(phone: phone, folder: folder.path, country: "US", version: "1.0"), clock: clock,
      music: AppleMusic(player: player), microphone: Microphone(input: microphone, patience: 30),
      choices: Choices(shelf: shelf, reader: "en-US"), hands: hands)
    app = AppModel(tools: tools)
  }

  deinit { try? FileManager.default.removeItem(at: folder) }

  var card: Card? {
    if case .card(let card) = app.pages.last { card } else { nil }
  }

  var words: SongWords? {
    if case .words(let words) = app.pages.last { words } else { nil }
  }

  var kept: Settings { Choices(shelf: shelf, reader: "en-US").now }

  func find(_ text: String) async {
    app.find(text)
    await until("\(text) is found") { if case .looking = app.finding { false } else { true } }
  }

  /// Its card, once it's known where it opens.
  func openedCard(file: StaticString = #filePath, line: UInt = #line) async throws -> Card {
    await until("a card", file: file, line: line) { card?.opening != nil }
    return try XCTUnwrap(card, file: file, line: line)
  }
}
