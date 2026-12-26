import XCTest

@testable import CrosstuneApp

final class RecordingTests: XCTestCase {
  func testIsFullAtItsSecondsAndKeepsNoMore() {
    var recording = Recording(seconds: 0.001)
    XCTAssertFalse(recording.isFull)
    recording.add(Array(1...10))
    XCTAssertFalse(recording.isFull)
    recording.add(Array(11...20))
    XCTAssertTrue(recording.isFull)
    recording.add([21])
    XCTAssertEqual(recording.data, Data((1...16).flatMap { [UInt8($0), 0] }))
    XCTAssertEqual(Recording.lastsMs(recording.data), 1)
  }

  func testWritesTheLowerByteFirst() {
    var recording = Recording(seconds: 1)
    recording.add([0x1234, -2])
    XCTAssertEqual(recording.data, Data([0x34, 0x12, 0xFE, 0xFF]))
  }
}
