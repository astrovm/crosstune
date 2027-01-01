import XCTest

@testable import CrosstuneApp

final class OwnFolderTests: XCTestCase {
  func testWhatIsKeptIsLeftOutOfBackups() throws {
    let place = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    addTeardownBlock { try FileManager.default.removeItem(at: place) }
    // The second time it's already there.
    for _ in 1...2 {
      let folder = URL.ownFolder(in: place)
      XCTAssertEqual(folder.path(percentEncoded: false), place.path(percentEncoded: false) + "Crosstune/")
      XCTAssertEqual(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
      XCTAssertEqual(try folder.checkResourceIsReachable(), true)
    }
  }
}
