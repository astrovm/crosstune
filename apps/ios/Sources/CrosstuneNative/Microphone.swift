import Foundation

/// The sound around the phone, a few seconds at a time. It's only ever in memory.
@MainActor
public final class Microphone {
  private let input: any AudioInput
  /// How long over the time asked for to wait for sound that doesn't come.
  private let patience: Double
  private var listen: Listen?

  init(input: any AudioInput, patience: Double = 2) {
    self.input = input
    self.patience = patience
  }

  /// `seconds` of sound, mono 16-bit at 16 kHz, little-endian. Throws `microphoneDenied` when the person said no, and
  /// `microphoneUnavailable` when there's no microphone, a call takes it, or someone is listening already.
  public func listen(seconds: Double) async throws -> Data {
    guard listen == nil else { throw Failure.microphoneUnavailable }
    let listen = Listen(seconds: seconds)
    self.listen = listen
    defer { self.listen = nil }
    guard await input.ask() else { throw Failure.microphoneDenied }
    // Stopped while iOS was asking: the microphone needn't open.
    if listen.isOver { return try await listen.answer().get() }
    do {
      try await input.open { listen.take($0) }
    } catch {
      await input.close()
      throw Failure.microphoneUnavailable
    }
    let deadline = Task {
      try await Task.sleep(for: .seconds(listen.seconds + patience))
      listen.giveUp()
    }
    let answer = await withTaskCancellationHandler {
      await listen.answer()
    } onCancel: {
      Task { @MainActor in listen.stop() }
    }
    deadline.cancel()
    await input.close()
    return try answer.get()
  }

  /// Ends a listen early: it then answers with what it has.
  public func stop() {
    listen?.stop()
  }
}

/// What a microphone tells while it's open.
enum Heard: Sendable {
  /// Mono 16-bit samples at 16 kHz.
  case sound([Int16])
  /// The app isn't on screen any more, where iOS lets no app listen.
  case leftScreen
  /// A call or another app took the microphone.
  case lost
}

/// What `Microphone` needs of iOS, so its tests can do without a phone.
@MainActor
protocol AudioInput: Sendable {
  /// Whether the person lets the app listen, asking them the first time.
  func ask() async -> Bool
  func open(_ hear: @escaping @MainActor (Heard) -> Void) async throws
  /// Also after an `open` that failed half way.
  func close() async
}

/// One listen, from when it's asked for to its answer. Its first end is the one that counts.
@MainActor
private final class Listen {
  private var recording: Recording
  private var end: Result<Data, Failure>?
  private var waiting: CheckedContinuation<Result<Data, Failure>, Never>?

  init(seconds: Double) {
    recording = Recording(seconds: seconds)
    if recording.isFull { stop() }
  }

  var seconds: Double { recording.seconds }
  var isOver: Bool { end != nil }

  func answer() async -> Result<Data, Failure> {
    if let end { return end }
    return await withCheckedContinuation { waiting = $0 }
  }

  func take(_ heard: Heard) {
    switch heard {
    case .sound(let samples):
      recording.add(samples)
      if recording.isFull { stop() }
    case .leftScreen:
      stop()
    case .lost:
      finish(.failure(.microphoneUnavailable))
    }
  }

  func stop() {
    finish(.success(recording.data))
  }

  /// No sound at all is a microphone that doesn't work.
  func giveUp() {
    finish(recording.data.isEmpty ? .failure(.microphoneUnavailable) : .success(recording.data))
  }

  private func finish(_ result: Result<Data, Failure>) {
    guard !isOver else { return }
    end = result
    waiting?.resume(returning: result)
    waiting = nil
  }
}
