import AVFAudio
import XCTest

@testable import CrosstuneApp

final class ResamplerTests: XCTestCase {
  /// `seconds` of a tone, each channel as loud as `levels` says, in the pieces a microphone would give it in, the channels one
  /// after the other or a sample of each in turn.
  private func tone(_ hertz: Double, _ seconds: Double, rate: Double, levels: [Float], inTurn: Bool = false) throws -> [AVAudioPCMBuffer] {
    let format = try XCTUnwrap(
      AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: rate, channels: AVAudioChannelCount(levels.count), interleaved: inTurn))
    let piece = 4096
    return try stride(from: 0, to: Int(seconds * rate), by: piece).map { start in
      let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(piece)))
      buffer.frameLength = AVAudioFrameCount(piece)
      let channels = try XCTUnwrap(buffer.floatChannelData)
      for (channel, level) in levels.enumerated() {
        for frame in 0..<piece {
          channels[channel][frame * buffer.stride] = level * Float(sin(2 * .pi * hertz * Double(start + frame) / rate))
        }
      }
      return buffer
    }
  }

  /// How often the wave goes up through zero in a second, and how high it gets, without the ends.
  private func measure(_ samples: [Int16]) -> (hertz: Double, peak: Double) {
    let middle = Array(samples.dropFirst(1600).dropLast(1600))
    let crossings = zip(middle, middle.dropFirst()).filter { $0 < 0 && $1 >= 0 }.count
    return (Double(crossings) * 16_000 / Double(middle.count), Double(middle.max() ?? 0) / 32_768)
  }

  func testKeepsTheSoundWhateverTheMicrophoneGives() throws {
    for (rate, levels) in [(48_000, [0.5]), (44_100, [0.5]), (16_000, [0.5]), (24_000, [0.5]), (48_000, [0.5, 0.5])] as [(Double, [Float])] {
      let resampler = Resampler()
      let samples = try tone(440, 2, rate: rate, levels: levels).flatMap(resampler.samples)
      let (hertz, peak) = measure(samples)
      XCTAssertEqual(Double(samples.count), 32_000, accuracy: 1600, "\(rate) \(levels)")
      XCTAssertEqual(hertz, 440, accuracy: 2, "\(rate) \(levels)")
      XCTAssertEqual(peak, 0.5, accuracy: 0.02, "\(rate) \(levels)")
    }
  }

  /// The converter holds back some of the first of it, and gives it with what comes later.
  func testASlowMicrophonesSoundIsAllThereInTheEnd() throws {
    let resampler = Resampler()
    let samples = try tone(440, 5, rate: 8_000, levels: [0.5]).flatMap(resampler.samples)
    XCTAssertEqual(Double(samples.count), 80_000, accuracy: 1600)
    XCTAssertEqual(measure(samples).hertz, 440, accuracy: 2)
  }

  func testHearsEveryChannel() throws {
    for inTurn in [false, true] {
      let resampler = Resampler()
      let samples = try tone(440, 1, rate: 48_000, levels: [0, 0.8], inTurn: inTurn).flatMap(resampler.samples)
      XCTAssertEqual(Double(samples.count), 16_000, accuracy: 1600)
      XCTAssertEqual(measure(samples).hertz, 440, accuracy: 3)
      XCTAssertGreaterThan(measure(samples).peak, 0.3)
    }
  }

  func testGoesOnWhenTheMicrophoneChanges() throws {
    let resampler = Resampler()
    let built = try tone(440, 1, rate: 48_000, levels: [0.5]).flatMap(resampler.samples)
    let headset = try tone(440, 1, rate: 16_000, levels: [0.5]).flatMap(resampler.samples)
    XCTAssertEqual(measure(built).hertz, 440, accuracy: 3)
    XCTAssertEqual(measure(headset).hertz, 440, accuracy: 3)
  }
}
