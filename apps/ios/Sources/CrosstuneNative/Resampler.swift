#if canImport(AVFAudio)
// It says its buffers can't cross threads, and asks for one in a block it marks as if on another. It isn't.
@preconcurrency import AVFAudio
import os

/// Turns what the microphone gives, whatever its rate and channels, into mono 16-bit at 16 kHz.
final class Resampler {
  private var converter: AVAudioConverter?

  /// Nothing for a format that can't be converted.
  func samples(of buffer: AVAudioPCMBuffer) -> [Int16] {
    // It's kept between buffers, as it carries the end of one into the next. Headphones going in change the format.
    if converter?.inputFormat != buffer.format { converter = Self.converter(from: buffer.format) }
    guard let converter else { return [] }
    let ratio = converter.outputFormat.sampleRate / buffer.format.sampleRate
    // Some more than its share, for what the converter held back before.
    let room = AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 256
    guard let converted = AVAudioPCMBuffer(pcmFormat: converter.outputFormat, frameCapacity: room) else { return [] }
    let asked = OSAllocatedUnfairLock(initialState: 0)
    converter.convert(to: converted, error: nil) { _, status in
      let isFirst = asked.withLock { times in
        times += 1
        return times == 1
      }
      status.pointee = isFirst ? .haveData : .noDataNow
      return isFirst ? buffer : nil
    }
    guard let channel = converted.int16ChannelData?[0] else { return [] }
    return Array(UnsafeBufferPointer(start: channel, count: Int(converted.frameLength)))
  }

  private static func converter(from format: AVAudioFormat) -> AVAudioConverter? {
    AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: Double(Recording.rate), channels: 1, interleaved: true)
      .flatMap { AVAudioConverter(from: format, to: $0) }
      .map {
        // Without it, only the first channel is heard.
        $0.downmix = true
        return $0
      }
  }
}
#endif
