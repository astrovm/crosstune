#if os(iOS)
import AVFAudio
import UIKit

extension Microphone {
  public convenience init() {
    self.init(input: DeviceMicrophone())
  }
}

@MainActor
final class DeviceMicrophone: AudioInput {
  private var engine: AVAudioEngine?
  private var observers: [any NSObjectProtocol] = []

  func ask() async -> Bool {
    if #available(iOS 17, *) { return await AVAudioApplication.requestRecordPermission() }
    return await withCheckedContinuation { answer in
      // iOS answers on a thread of its own, where code of the main actor's ends the app.
      AVAudioSession.sharedInstance().requestRecordPermission { @Sendable allowed in answer.resume(returning: allowed) }
    }
  }

  func open(_ hear: @escaping @MainActor (Heard) -> Void) async throws {
    let session = AVAudioSession.sharedInstance()
    // The song may well be playing in another app of this phone, so it goes on as it was: only this category both
    // records and mixes. It sends all sound to the earpiece unless told of the speaker, and off Bluetooth and AirPlay
    // unless told of them. Bluetooth here is for playing only: a headset's own microphone would turn the music into a call.
    try session.setCategory(
      .playAndRecord, mode: .default, options: [.mixWithOthers, .defaultToSpeaker, .allowBluetoothA2DP, .allowAirPlay])
    try await Self.activate(true)
    guard session.isInputAvailable else { throw Failure.microphoneUnavailable }
    let engine = AVAudioEngine()
    self.engine = engine
    try start(engine, hear)
    listenForTrouble(engine, session, hear)
  }

  func close() async {
    observers.forEach(NotificationCenter.default.removeObserver)
    observers = []
    engine?.inputNode.removeTap(onBus: 0)
    engine?.stop()
    engine = nil
    try? await Self.activate(false)
  }

  /// Out of the main actor, as it can take longer than the screen can wait.
  private nonisolated static func activate(_ active: Bool) async throws {
    try AVAudioSession.sharedInstance().setActive(active)
  }

  private func start(_ engine: AVAudioEngine, _ hear: @escaping @MainActor (Heard) -> Void) throws {
    let format = engine.inputNode.outputFormat(forBus: 0)
    // A tap on a microphone that isn't there ends the app.
    guard format.sampleRate > 0, format.channelCount > 0 else { throw Failure.microphoneUnavailable }
    engine.inputNode.installTap(onBus: 0, bufferSize: 4096, format: nil, block: Self.tap(hear))
    engine.prepare()
    try engine.start()
  }

  private func listenForTrouble(
    _ engine: AVAudioEngine, _ session: AVAudioSession, _ hear: @escaping @MainActor (Heard) -> Void
  ) {
    on(AVAudioSession.interruptionNotification, of: session) { hear(.lost) }
    on(AVAudioSession.mediaServicesWereResetNotification, of: session) { hear(.lost) }
    on(UIApplication.didEnterBackgroundNotification, of: nil) { hear(.leftScreen) }
    // Headphones going in or out stop the engine, and it starts again with what's there now.
    on(.AVAudioEngineConfigurationChange, of: engine) { [weak self] in
      guard let self, self.engine === engine else { return }
      engine.inputNode.removeTap(onBus: 0)
      do { try self.start(engine, hear) } catch { hear(.lost) }
    }
  }

  private func on(_ name: Notification.Name, of object: AnyObject?, _ act: @escaping @MainActor () -> Void) {
    // On the main queue, so later than the notice itself: an engine can't be changed from within its own.
    observers.append(
      NotificationCenter.default.addObserver(forName: name, object: object, queue: .main) { _ in
        MainActor.assumeIsolated(act)
      })
  }

  /// Out of the main actor, as the sound comes on a thread of its own.
  private nonisolated static func tap(_ hear: @escaping @MainActor (Heard) -> Void) -> AVAudioNodeTapBlock {
    let resampler = Resampler()
    return { buffer, _ in
      let samples = resampler.samples(of: buffer)
      // A queue keeps them in order, which tasks don't promise.
      DispatchQueue.main.async { hear(.sound(samples)) }
    }
  }
}
#endif
