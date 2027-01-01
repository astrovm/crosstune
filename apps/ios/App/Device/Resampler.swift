import AVFAudio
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
    let left = OSAllocatedUnfairLock<Piece?>(initialState: Piece(of: buffer))
    converter.convert(to: converted, error: nil) { _, status in
      let piece = left.withLock { left in
        defer { left = nil }
        return left
      }
      let next = piece?.buffer
      status.pointee = next == nil ? .noDataNow : .haveData
      return next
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

/// The sound in a buffer. The converter asks for it as if from another thread, where a buffer can't go.
private struct Piece: Sendable {
  private let format: AVAudioFormat
  private let frames: AVAudioFrameCount
  /// The bytes of each channel, or of all of them when they're together.
  private let channels: [[UInt8]]

  init(of buffer: AVAudioPCMBuffer) {
    (format, frames) = (buffer.format, buffer.frameLength)
    channels = UnsafeMutableAudioBufferListPointer(buffer.mutableAudioBufferList).map {
      Array(UnsafeRawBufferPointer(start: $0.mData, count: Int($0.mDataByteSize)))
    }
  }

  var buffer: AVAudioPCMBuffer? {
    let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)
    buffer?.frameLength = frames
    guard let list = buffer?.mutableAudioBufferList else { return nil }
    for (channel, bytes) in zip(UnsafeMutableAudioBufferListPointer(list), channels) {
      channel.mData?.copyMemory(from: bytes, byteCount: bytes.count)
    }
    return buffer
  }
}
