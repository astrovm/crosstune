import XCTest

/// What goes in the bundles of the app and the extension, read from the repository, as most of it isn't in the package.
final class BundleFilesTests: XCTestCase {
  private static let languages = [
    "de", "en", "es", "fr", "hi", "id", "it", "ja", "ko", "nl", "pl", "pt-BR", "ru", "tr", "zh-Hans", "zh-Hant",
  ]
  private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../..").standardized

  private func plist(_ path: String) throws -> [String: Any] {
    let data = try Data(contentsOf: Self.root.appendingPathComponent(path))
    return try XCTUnwrap(PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any], path)
  }

  func testEveryLanguageHasEveryString() throws {
    let sets = [
      ("Sources/CrosstuneShare/Resources", "Localizable", ["done", "linkCopied", "notMusic", "openAndPaste"]),
      ("App", "InfoPlist", ["NSAppleMusicUsageDescription", "NSMicrophoneUsageDescription"]),
    ]
    for (folder, table, keys) in sets {
      let folders = try FileManager.default.contentsOfDirectory(atPath: Self.root.appendingPathComponent(folder).path)
      XCTAssertEqual(folders.filter { $0.hasSuffix(".lproj") }.sorted(), Self.languages.map { "\($0).lproj" }, folder)
      var said: Set<String> = []
      for language in Self.languages {
        let strings = try plist("\(folder)/\(language).lproj/\(table).strings").compactMapValues { $0 as? String }
        XCTAssertEqual(strings.keys.sorted(), keys, "\(folder) \(language)")
        XCTAssertFalse(strings.values.contains(""), "\(folder) \(language)")
        said.insert(keys.compactMap { strings[$0] }.joined())
      }
      XCTAssertEqual(said.count, Self.languages.count, "\(folder) says the same in two languages")
    }
  }

  func testTheAppAndItsExtensionNameTheSameLanguages() throws {
    for path in ["App/Info.plist", "ShareExtension/Info.plist"] {
      XCTAssertEqual((try plist(path)["CFBundleLocalizations"] as? [String])?.sorted(), Self.languages, path)
    }
  }

  func testThePrivacyManifestsSayNothingIsTrackedNorCollected() throws {
    for folder in ["App", "ShareExtension"] {
      let manifest = try plist("\(folder)/PrivacyInfo.xcprivacy")
      XCTAssertEqual(manifest["NSPrivacyTracking"] as? Bool, false, folder)
      for key in ["NSPrivacyTrackingDomains", "NSPrivacyCollectedDataTypes", "NSPrivacyAccessedAPITypes"] {
        XCTAssertEqual((manifest[key] as? [Any])?.count, 0, "\(folder) \(key)")
      }
    }
  }

  /// The App Store takes no other size, and none that can be seen through.
  func testTheIconIsOpaqueAndLargeEnough() throws {
    let icon = try Data(contentsOf: Self.root.appendingPathComponent("App/Assets.xcassets/AppIcon.appiconset/AppIcon.png"))
    // A PNG's width, height, bits and kind of colour, 2 being red, green and blue alone.
    XCTAssertEqual(Array(icon[16..<26]), [0, 0, 4, 0, 0, 0, 4, 0, 8, 2])
  }
}
