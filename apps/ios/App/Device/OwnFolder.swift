import Foundation

extension URL {
  /// Where the app keeps its settings and what it found, made in `place`. It stays on the phone, so it's left out of backups.
  static func ownFolder(in place: URL = .applicationSupportDirectory) -> URL {
    var folder = place.appending(path: "Crosstune", directoryHint: .isDirectory)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    // With no folder nothing is kept, and the app goes on without.
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try? folder.setResourceValues(values)
    return folder
  }
}
