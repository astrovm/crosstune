import XCTest

@testable import CrosstuneApp

/// What goes in the bundles of the app and its extension.
@MainActor
final class BundleFilesTests: XCTestCase {
  private static let languages = [
    "de", "en", "es", "fr", "hi", "id", "it", "ja", "ko", "nl", "pl", "pt-BR", "ru", "tr", "zh-Hans", "zh-Hant",
  ]

  private func extensionsBundle() throws -> Bundle {
    let folder = try XCTUnwrap(Bundle.main.builtInPlugInsURL)
    return try XCTUnwrap(Bundle(url: folder.appending(path: "CrosstuneShare.appex")))
  }

  private func said(_ key: String, _ table: String, in language: String, of bundle: Bundle) throws -> String {
    let folder = try XCTUnwrap(bundle.path(forResource: language, ofType: "lproj"), language)
    return try XCTUnwrap(Bundle(path: folder), language).localizedString(forKey: key, value: "", table: table)
  }

  func testEveryLanguageHasEveryText() throws {
    for bundle in [Bundle.main, try extensionsBundle()] {
      XCTAssertEqual(bundle.localizations.filter { $0 != "Base" }.sorted(), Self.languages)
      var sets: Set<[String]> = []
      for language in Self.languages {
        let texts = try CrosstuneApp.Phrase.allCases.map { try said($0.rawValue, "Localizable", in: language, of: bundle) }
        for (phrase, text) in zip(CrosstuneApp.Phrase.allCases, texts) where text.isEmpty || text == phrase.rawValue {
          XCTFail("\(phrase) isn't in \(language)")
        }
        sets.insert(texts)
      }
      XCTAssertEqual(sets.count, Self.languages.count, "two languages say the same")
    }
  }

  /// iOS reads them in the language, and the App Store in the file itself.
  func testIOSSaysWhyTheAppAsks() throws {
    for key in ["NSAppleMusicUsageDescription", "NSMicrophoneUsageDescription"] {
      let own = try XCTUnwrap(Bundle.main.infoDictionary?[key] as? String)
      XCTAssertEqual(try said(key, "InfoPlist", in: "en", of: .main), own)
      XCTAssertNotEqual(try said(key, "InfoPlist", in: "es", of: .main), own)
    }
  }

  func testThePrivacyManifestsSayNothingIsTrackedNorCollected() throws {
    // The core asks for the size of the files it keeps.
    let read = ["NSPrivacyAccessedAPICategoryFileTimestamp": ["C617.1"]]
    for (bundle, reads) in [(Bundle.main, read), (try extensionsBundle(), [:])] {
      let data = try Data(contentsOf: XCTUnwrap(bundle.url(forResource: "PrivacyInfo", withExtension: "xcprivacy")))
      let manifest = try XCTUnwrap(PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any])
      XCTAssertEqual(manifest["NSPrivacyTracking"] as? Bool, false)
      for key in ["NSPrivacyTrackingDomains", "NSPrivacyCollectedDataTypes"] {
        XCTAssertEqual((manifest[key] as? [Any])?.count, 0, key)
      }
      let accessed = try XCTUnwrap(manifest["NSPrivacyAccessedAPITypes"] as? [[String: Any]])
      let pairs = accessed.compactMap { one in
        (one["NSPrivacyAccessedAPIType"] as? String).map { ($0, one["NSPrivacyAccessedAPITypeReasons"] as? [String]) }
      }
      XCTAssertEqual(Dictionary(uniqueKeysWithValues: pairs), reads)
    }
  }

  func testTheExtensionIsOfTheAppsVersion() throws {
    let own = try extensionsBundle()
    XCTAssertEqual(own.version, Bundle.main.version)
    XCTAssertEqual(own.bundleIdentifier, Bundle.main.bundleIdentifier.map { "\($0).Share" })
  }

  func testTheLicensesAreInTheApp() throws {
    let page = try String(contentsOf: XCTUnwrap(LicensesPage.page), encoding: .utf8)
    for said in ["GNU General Public License", "Unicode License v3", "uniffi"] { XCTAssertTrue(page.contains(said), said) }
  }

  /// The App Store takes no other size, and none that can be seen through.
  func testTheIconIsOpaqueAndLargeEnough() throws {
    let project = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
    let icon = try Data(contentsOf: project.appending(path: "App/Assets.xcassets/AppIcon.appiconset/AppIcon.png"))
    // A PNG's width, height, bits and kind of color, 2 being red, green and blue alone.
    XCTAssertEqual(Array(icon[16..<26]), [0, 0, 4, 0, 0, 0, 4, 0, 8, 2])
  }
}
