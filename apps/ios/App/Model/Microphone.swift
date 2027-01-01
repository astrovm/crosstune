import Foundation

/// The sound around the phone, a few seconds at a time. It's only ever in memory.
@MainActor
final class Microphone {
  /// Why it can't be heard.
  enum Trouble: Error {
    /// The person said no.
    case refused
    /// There's none, or a call has it.
    case unavailable
  }

  private let input: any AudioInput
  /// How long over the time asked for to wait for sound that doesn't come.
  private let patience: Double
  private var last: Task<Void, Never>?

  init(input: any AudioInput, patience: Double = 2) {
    self.input = input
    self.patience = patience
  }

  /// All the sound so far, each time there's more of it, until there are `seconds`: mono 16-bit at 16 kHz, little-endian.
  /// It throws a `Trouble`. Letting go of it closes the microphone.
  func listen(seconds: Double) -> AsyncThrowingStream<Data, any Error> {
    let (sounds, tell) = AsyncThrowingStream.makeStream(of: Data.self, bufferingPolicy: .bufferingNewest(1))
    let before = last
    let listening = Task {
      // Only one can have it, and the one before may still be closing it.
      await before?.value
      do {
        try await hear(Listen(seconds: seconds, tell: tell), seconds: seconds)
        tell.finish()
      } catch {
        tell.finish(throwing: error)
      }
    }
    last = listening
    tell.onTermination = { _ in listening.cancel() }
    return sounds
  }

  private func hear(_ listen: Listen, seconds: Double) async throws {
    guard await input.ask() else { throw Trouble.refused }
    // Let go of while iOS was asking: the microphone needn't open.
    if Task.isCancelled { return }
    do {
      try await input.open { listen.take($0) }
    } catch {
      await input.close()
      throw Trouble.unavailable
    }
    let deadline = Task {
      try await Task.sleep(for: .seconds(seconds + patience))
      listen.giveUp()
    }
    let end = await withTaskCancellationHandler {
      await listen.end()
    } onCancel: {
      Task { @MainActor in listen.stop() }
    }
    deadline.cancel()
    await input.close()
    try end.get()
  }
}

/// What a microphone tells while it's open.
enum Sound: Sendable {
  /// Mono 16-bit samples at 16 kHz.
  case samples([Int16])
  /// The app isn't on screen any more, where iOS lets no app listen.
  case leftScreen
  /// What it's heard with changed, as headphones went in or out, and it hears nothing until it's started again.
  case changed(startAgain: @MainActor @Sendable () throws -> Void)
  /// A call or another app took the microphone.
  case lost
}

/// What `Microphone` needs of iOS, so its tests can do without a phone.
@MainActor
protocol AudioInput {
  /// Whether the person lets the app listen, asking them the first time.
  func ask() async -> Bool
  func open(_ hear: @escaping @MainActor (Sound) -> Void) async throws
  /// Also after an `open` that failed half way.
  func close() async
}

/// One listen, from the microphone's opening to its end. The first end is the one that counts.
@MainActor
private final class Listen {
  typealias End = Result<Void, Microphone.Trouble>

  private let tell: AsyncThrowingStream<Data, any Error>.Continuation
  private var recording: Recording
  private var ended: End?
  private var waiting: CheckedContinuation<End, Never>?

  init(seconds: Double, tell: AsyncThrowingStream<Data, any Error>.Continuation) {
    self.tell = tell
    recording = Recording(seconds: seconds)
  }

  func end() async -> End {
    if let ended { return ended }
    return await withCheckedContinuation { waiting = $0 }
  }

  func take(_ sound: Sound) {
    guard ended == nil else { return }
    switch sound {
    case .samples(let samples):
      recording.add(samples)
      tell.yield(recording.data)
      if recording.isFull { stop() }
    case .changed(let startAgain):
      do { try startAgain() } catch { finish(.failure(.unavailable)) }
    case .leftScreen:
      stop()
    case .lost:
      finish(.failure(.unavailable))
    }
  }

  func stop() {
    finish(.success(()))
  }

  /// No sound at all is a microphone that doesn't work.
  func giveUp() {
    finish(recording.data.isEmpty ? .failure(.unavailable) : .success(()))
  }

  private func finish(_ end: End) {
    guard ended == nil else { return }
    ended = end
    waiting?.resume(returning: end)
    waiting = nil
  }
}
