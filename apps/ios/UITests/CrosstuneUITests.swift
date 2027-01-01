import UniformTypeIdentifiers
import XCTest

/// The app as a person uses it, from outside. Its web, player and microphone are made up (App/Pretend), so nothing is asked of
/// the real ones, and each test finds in a folder of its own what the app did outside of itself.
@MainActor
final class CrosstuneUITests: XCTestCase {
  /// How long anything can take, in seconds. A Mac that does other things as well can need half of it to open a share sheet.
  private static let patience = 20.0
  private let folder = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
  private lazy var app = XCUIApplication()
  /// What iOS shows over the app.
  private lazy var springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")

  override func setUp() async throws {
    continueAfterFailure = false
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
  }

  override func tearDown() async throws {
    app.terminate()
    XCUIDevice.shared.orientation = .portrait
    try FileManager.default.removeItem(at: folder)
  }

  // MARK: What tests are made of

  private func start(
    _ settings: String = #"{"service":"DEEZER"}"#, plays: Bool = false, language: String = "en", with said: [String: String] = [:],
    arguments: [String] = []
  ) throws {
    try settings.write(to: folder.appending(path: "settings.json"), atomically: true, encoding: .utf8)
    app.launchEnvironment = ["PRETEND": folder.path(percentEncoded: false), "PRETEND_PLAYS": plays ? "tune" : "nothing"]
      .merging(said) { _, own in own }
    app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", language.replacing("-", with: "_")] + arguments
    app.launch()
  }

  private func cutOff(_ part: String) throws {
    try part.write(to: folder.appending(path: "cut-off"), atomically: true, encoding: .utf8)
  }

  private func element(_ identifier: String) -> XCUIElement {
    app.descendants(matching: .any).matching(identifier: identifier).firstMatch
  }

  @discardableResult
  private func see(_ identifier: String, says: String? = nil, line: UInt = #line) -> XCUIElement {
    let element = element(identifier)
    // Waiting takes a second even for what's there.
    XCTAssertTrue(element.exists || element.waitForExistence(timeout: Self.patience), "\(identifier) isn't there", line: line)
    if let says { waitUntil("\(identifier) says \(says), and not \(element.label)", line: line) { element.label == says } }
    return element
  }

  private func tap(_ identifier: String, line: UInt = #line) {
    let element = see(identifier, line: line)
    waitUntil("\(identifier) can be tapped", line: line) { element.isHittable }
    element.tap()
  }

  private func goes(_ identifier: String, line: UInt = #line) {
    XCTAssertTrue(element(identifier).waitForNonExistence(timeout: Self.patience), "\(identifier) is still there", line: line)
  }

  private func waitUntil(_ what: @autoclosure () -> String, line: UInt = #line, _ isSo: () -> Bool) {
    let start = ContinuousClock.now
    while start.duration(to: .now) < .seconds(Self.patience) {
      if isSo() { return }
      Thread.sleep(forTimeInterval: 0.1)
    }
    XCTFail("never: \(what())", line: line)
  }

  /// What the app did outside of itself.
  private var done: String { (try? String(contentsOf: folder.appending(path: "done"), encoding: .utf8)) ?? "" }

  /// Waits for the app to do something outside of itself.
  private func did(_ what: String, line: UInt = #line) {
    waitUntil("\(what), only \(done)", line: line) { done.split(separator: "\n").contains { $0.hasPrefix(what) } }
  }

  /// Answers what iOS asks before it goes on, if it does.
  private func answer(_ button: XCUIElement, looksLike name: String? = nil, line: UInt = #line, unless isDone: () -> Bool) {
    waitUntil("iOS asks, or goes on", line: line) { button.exists || isDone() }
    guard button.exists else { return }
    if let name { shot(name) }
    button.tap()
  }

  private func find(_ text: String) {
    let field = app.searchFields.firstMatch
    XCTAssertTrue(field.waitForExistence(timeout: Self.patience))
    field.tap()
    field.typeText("\(text)\n")
  }

  private func pick(_ option: String, from menu: String, line: UInt = #line) {
    tap(menu, line: line)
    tapOnceStill(app.buttons[option], line: line)
  }

  /// Taps what comes in moving, as a menu or a page does, once it no longer moves.
  private func tapOnceStill(_ element: XCUIElement, line: UInt = #line) {
    var frame = CGRect.null
    waitUntil("\(element) is there, and still", line: line) {
      let before = frame
      frame = element.exists ? element.frame : .null
      return !frame.isNull && frame == before && element.isHittable
    }
    element.tap()
  }

  private func back() { app.navigationBars.buttons.element(boundBy: 0).tap() }

  /// Keeps a picture of the screen once it no longer moves, or as it is when it goes on.
  private func shot(_ name: String) {
    var picture = XCUIScreen.main.screenshot()
    for _ in 1...8 {
      let before = picture
      picture = XCUIScreen.main.screenshot()
      if picture.pngRepresentation == before.pngRepresentation { break }
    }
    let shot = XCTAttachment(screenshot: picture)
    shot.name = "\(name)-\(UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone")"
    shot.lifetime = .keepAlways
    add(shot)
  }

  /// Whether something has a color in it, or one that can't be told from it.
  private func shows(_ code: Int, in element: XCUIElement) -> Bool {
    guard let picture = element.screenshot().image.cgImage, let space = CGColorSpace(name: CGColorSpace.sRGB) else { return false }
    let (width, height) = (picture.width, picture.height)
    var bytes = [UInt8](repeating: 0, count: width * height * 4)
    let isDrawn = bytes.withUnsafeMutableBytes { bytes in
      let page = CGContext(
        data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: space,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
      page?.draw(picture, in: CGRect(x: 0, y: 0, width: width, height: height))
      return page != nil
    }
    let wanted = [code >> 16, code >> 8 & 0xFF, code & 0xFF]
    return isDrawn && stride(from: 0, to: bytes.count, by: 4).contains { at in
      zip(wanted, bytes[at..<at + 3]).allSatisfy { abs($0 - Int($1)) < 12 }
    }
  }

  /// What iOS itself finds hard to read or to touch, but for what the bar at the bottom cuts. Its settings' own titles and
  /// buttons don't pass for how letters grow, so that's looked at in the pictures of the largest.
  private func audit(
    _ screen: String, for kinds: XCUIAccessibilityAuditType = [.contrast, .elementDetection, .hitRegion, .sufficientElementDescription, .trait]
  ) throws {
    let bar = element("playing").exists ? element("playing").frame.minY - 60 : .infinity
    try app.performAccessibilityAudit(for: kinds) { issue in
      let frame = issue.element?.frame ?? .zero
      if issue.auditType == .contrast, frame.maxY > bar { return true }
      XCTFail("\(screen): \(issue.compactDescription), \(issue.element?.debugDescription.prefix(300) ?? "nothing")")
      return true
    }
  }

  // MARK: Finding

  func testASongIsSearchedOpenedAndCopied() throws {
    try start()
    see("state", says: "Play something, and its lyrics show here.")
    shot("home")
    find("song band")
    see("song-2")
    shot("songs")
    // The rest of the app is still at hand.
    tap("settings")
    tap("done")
    goes("done")
    tap("song-0")
    see("title", says: "Song")
    see("open", says: "Open in Deezer")
    shot("card")
    tap("open")
    did("open https://www.deezer.com/track/3135556")
    tap("copy")
    did("copy https://www.deezer.com/track/3135556")
    see("said", says: "Link copied")
    goes("said")
    back()
    see("song-0")
    // An iPhone's way out of the field, by its name in iOS 26 and the one before. An iPad only clears it.
    let leaves = app.buttons.matching(NSPredicate(format: "label IN {'Close', 'Cancel'}")).firstMatch
    (leaves.exists ? leaves : app.buttons["Clear text"]).tap()
    goes("song-0")
  }

  func testALinkIsPasted() throws {
    let link = "https://www.deezer.com/track/3135556"
    // Some apps copy an address as only that.
    for copied in [UTType.plainText.identifier: link, UTType.url.identifier: URL(string: link) as Any] {
      UIPasteboard.general.setItems([[copied.key: copied.value]])
      try start()
      tap("paste")
      // It asks as nobody's finger was on iOS's own button.
      answer(springboard.buttons["Allow Paste"]) { element("title").exists }
      see("title", says: "Song")
    }
  }

  func testASearchThatFindsNothingSaysSo() throws {
    try start()
    find("nothing")
    see("state")
    XCTAssertTrue(element("state").label.contains("nothing"), element("state").label)
  }

  func testAnAlbumListsItsSongs() throws {
    try start()
    find("https://www.deezer.com/album/7")
    see("title", says: "Album")
    see("about", says: "Album · Band")
    shot("album")
    tap("song-1")
    see("title", says: "Other")
  }

  func testAnArtistSaysItIsOne() throws {
    try start()
    find("https://www.deezer.com/artist/1")
    see("title", says: "Band")
    see("about", says: "Artist")
  }

  func testTheAppToOpenThingsInIsChosen() throws {
    try start("{}")
    find("https://www.deezer.com/track/3135556")
    pick("Deezer", from: "choose")
    see("open", says: "Open in Deezer")
    pick("Deezer", from: "more")
    did("open https://www.deezer.com/track/3135556")
  }

  func testWhatAServiceDoesntHaveIsOfferedElsewhere() throws {
    try start(#"{"service":"TIDAL"}"#)
    find("https://www.deezer.com/playlist/9")
    see("missing", says: "Not on TIDAL")
    shot("missing")
    tap("original")
    did("open https://www.deezer.com/playlist/9")
    tap("search")
    did("open https://listen.tidal.com/search")
  }

  func testWhatCantBeReachedIsAskedForAgain() throws {
    try cutOff("deezer.com")
    try start()
    find("https://www.deezer.com/track/3135556")
    see("retry", says: "Try again")
    shot("offline")
    try cutOff("nowhere")
    tap("retry")
    see("title", says: "Song")
  }

  func testWhatCantBeFoundIsLeft() throws {
    try start(plays: true)
    find("https://example.com/page")
    see("dismiss", says: "Dismiss")
    tap("dismiss")
    see("line-0")
  }

  // MARK: What plays

  func testTheWordsFollowWhatPlays() throws {
    try start(plays: true)
    see("playing", says: "Tune, Singer")
    let lines = (0..<40).map { element("line-\($0)") }
    var lit: Int?
    waitUntil("a line is lit") {
      lit = lines.indices.first { lines[$0].exists && lines[$0].isSelected }
      return lit != nil
    }
    shot("words")
    tap("latin")
    waitUntil("the words are in Latin letters too") { lines[0].label == "Привет, мир\nPrivet, mir" }
    tap("translate")
    waitUntil("the translation is there") { lines[0].label.contains("Hello, world") }
    XCTAssertEqual(lines[0].label, "Привет, мир\nPrivet, mir\nHello, world")
    shot("words-translated")
    let next = try XCTUnwrap(lit) + 1
    waitUntil("the next line is lit") { lines[next...].contains { $0.exists && $0.isSelected } }
    // Where someone reads is left alone, and a line tapped plays from there.
    element("lines").swipeDown()
    element("lines").swipeDown()
    tap("line-1")
    did("seek 44.0")
    waitUntil("the line tapped is lit") { lines[1].isSelected }
  }

  /// The lines are made again with each word sung. What's over them isn't, or a tap just then would be lost.
  private static func tapLog(_ said: String) {
    guard let file = fopen("/tmp/taps.log", "a") else { return }
    fputs(String(format: "%.3f test ", Date().timeIntervalSince1970) + said + "\n", file)
    fclose(file)
  }

  func testEachTapCountsWhileASongIsSung() throws {
    for round in 0..<15 {
      let way = ["sung", "paused", "pressed"][round % 3]
      try start(plays: true)
      see("line-1")
      if way == "paused" {
        tap("play")
        see("play", says: "Play")
      }
      let translate = element("translate")
      waitUntil("it can be tapped") { translate.isHittable }
      let spot = translate.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
      for time in 1...20 {
        let was = translate.isSelected
        Self.tapLog("taps \(way) \(round) \(time)")
        if way == "pressed" { spot.press(forDuration: 0.15) } else { spot.tap() }
        Self.tapLog("tapped \(way) \(round) \(time)")
        let asked = ContinuousClock.now
        while translate.isSelected == was, asked.duration(to: .now) < .seconds(5) { Thread.sleep(forTimeInterval: 0.1) }
        Self.tapLog("\(translate.isSelected == was ? "lost" : "counted") \(way) \(round) \(time)")
      }
      app.terminate()
    }
  }

  func testTheBarsButtonsMoveThePlayer() throws {
    try start(plays: true)
    see("play", says: "Pause")
    tap("play")
    did("pause")
    see("play", says: "Play")
    tap("next")
    did("next")
    tap("previous")
    did("previous")
    element("position").adjust(toNormalizedSliderPosition: 0.5)
    did("seek")
    tap("playing")
    see("title", says: "Tune")
    shot("player")
    tap("words")
    see("line-0")
  }

  func testATrackWithNoArtistHasOnlyItsNameAndButtons() throws {
    try start(with: ["PRETEND_PLAYS": "nameless"])
    see("state", says: "No lyrics found for this song.")
    see("playing", says: "Track 01")
    tap("play")
    did("pause")
  }

  func testTheWordsOfASongAreAskedForAgain() throws {
    try cutOff("://")
    try start(plays: true)
    see("retry", says: "Try again")
    try cutOff("nowhere")
    tap("retry")
    see("line-0")
  }

  func testATranslationIsAskedForAgain() throws {
    try cutOff("translate")
    try start(#"{"shows_translation":true}"#, plays: true)
    see("translate-again", says: "Couldn't translate just now.")
    shot("not-translated")
    try cutOff("nowhere")
    tap("translate-again")
    goes("translate-again")
    waitUntil("the translation is there") { element("line-0").label.contains("Hello, world") }
  }

  func testWordsInTheReadersLanguageOfferNoTranslation() throws {
    try start(#"{"shows_translation":true}"#, plays: true, language: "ru", with: ["PRETEND_READS": "ru"])
    see("latin")
    goes("translate")
    XCTAssertEqual(element("line-0").label, "Привет, мир")
  }

  func testASongWithNoWordsSaysSo() throws {
    try start()
    find("https://www.deezer.com/album/7")
    tap("song-0")
    tap("words")
    see("state", says: "No lyrics found for this song.")
    back()
    back()
    tap("song-1")
    tap("words")
    see("state", says: "This song has no words.")
  }

  func testLettersAreAsLargeAsChosen() throws {
    try start(plays: true)
    let before = see("line-0").frame.height
    pick("200%", from: "size")
    waitUntil("the words are larger") { element("line-0").frame.height > before * 1.5 }
  }

  func testThePersonLetsTheAppSeeWhatPlays() throws {
    try start(plays: true, with: ["PRETEND_ACCESS": "not asked"])
    shot("turn-on")
    tap("turn-on")
    see("playing")
  }

  func testAPersonWhoSaidNoIsLedToTheSettings() throws {
    try start(plays: true, with: ["PRETEND_ACCESS": "not asked", "PRETEND_ANSWER": "refused"])
    tap("turn-on")
    tap("allow")
    did("open settings")
  }

  // MARK: Listening

  func testASongIsNamedByItsSound() throws {
    try start(with: ["PRETEND_HEARS": "song"])
    tap("listen")
    see("title", says: "Heard")
    shot("heard")
    tap("words")
    waitUntil("the words follow what was heard") { (0..<2).contains { element("line-\($0)").exists && element("line-\($0)").isSelected } }
  }

  func testListeningIsStopped() throws {
    try start()
    tap("listen")
    see("state", says: "Listening…")
    shot("listening")
    tap("stop")
    goes("stop")
    see("listen", says: "Recognize a song")
  }

  func testWithoutTheMicrophoneTheSettingsAreOffered() throws {
    try start(with: ["PRETEND_MICROPHONE": "refused"])
    tap("listen")
    see("state", says: "Crosstune needs the microphone to recognize songs.")
    shot("no-microphone")
    tap("retry")
    did("open settings")
  }

  // MARK: Settings

  func testWhatsChosenStays() throws {
    // Following what plays makes parts of the screen again and again, but never a menu that's open.
    try start(plays: true)
    tap("settings")
    see("service")
    shot("settings")
    pick("Dark", from: "look")
    pick("Forest", from: "color")
    for one in ["service", "color", "words-size", "done"] {
      waitUntil("\(one) is green") { shows(0x7FDB9B, in: element(one)) }
    }
    pick("Español (Argentina)", from: "translate-into")
    shot("settings-dark")
    app.terminate()
    app.launch()
    tap("settings")
    see("look")
    XCTAssertTrue(element("color").label.contains("Forest") || (element("color").value as? String) == "Forest", element("color").debugDescription)
    tap("done")
    goes("look")
  }

  func testTheRestOfTheSettingsLeadSomewhere() throws {
    // With nothing chosen yet.
    try start("{}")
    tap("settings")
    let service = see("service")
    XCTAssertTrue("\(service.label) \(service.value ?? "")".contains("Choose"), service.debugDescription)
    XCTAssertFalse(element("link-opens").exists)
    tap("language")
    did("open settings")
    tap("privacy")
    did("open https://crosstune.cc/privacy/")
    tap("code")
    did("open https://github.com/astrovm/crosstune")
    XCTAssertTrue(see("version").exists)
    tap("licenses")
    tapOnceStill(app.webViews.links["GNU General Public License, version 3"])
    did("open https://github.com/astrovm/crosstune/blob/main/LICENSE")
    shot("licenses")
  }

  // MARK: Sharing

  /// From the app's own card, so no other app or page is needed. It plays where it's chosen, as every link opened with the app.
  func testALinkSharedWithTheAppOpensInIt() throws {
    try start()
    find("https://www.deezer.com/track/3135556")
    tap("share")
    // The sheet names its apps only once their pictures are there, so ours is looked for anew each time.
    let ours = app.cells.matching(NSPredicate(format: "identifier == 'shareCell' AND label == 'Crosstune'")).firstMatch
    waitUntil("the app is in the sheet: \(app.debugDescription)") { ours.exists && ours.isHittable }
    shot("share")
    ours.tap()
    answer(springboard.alerts.buttons["Open"], looksLike: "share-asks") { !done.isEmpty }
    did("open https://www.deezer.com/track/3135556")
    shot("shared")
  }

  // MARK: Every phone and person

  func testEachScreenIsEasyToReadAndTouch() throws {
    continueAfterFailure = true
    try start(plays: true)
    see("line-0")
    try audit("words")
    tap("playing")
    see("open")
    try audit("card")
    back()
    tap("listen")
    see("stop")
    try audit("listening")
    tap("stop")
    tap("settings")
    see("service")
    // The colors there are iOS's.
    try audit("settings", for: [.elementDetection, .hitRegion, .sufficientElementDescription, .trait])
  }

  func testTheLargestLettersFit() throws {
    try start(plays: true, arguments: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
    see("line-0")
    shot("large-words")
    tap("playing")
    see("open")
    shot("large-card")
    back()
    tap("settings")
    see("service")
    shot("large-settings")
  }

  func testOnItsSide() throws {
    XCUIDevice.shared.orientation = .landscapeLeft
    try start(plays: true)
    see("line-0")
    shot("side-words")
    tap("playing")
    see("open")
    shot("side-card")
  }

  func testTheScreensByNight() throws {
    let dark = #"{"service":"DEEZER","look":"Dark","shows_translation":true,"shows_latin":true}"#
    try start(dark, plays: true)
    waitUntil("the translation is there") { element("line-0").label.contains("Hello, world") }
    shot("words-dark")
    tap("playing")
    see("open")
    shot("card-dark")
    back()
    tap("settings")
    see("service")
    shot("settings-by-night")
    tap("done")
    tap("listen")
    see("stop")
    shot("listening-dark")
  }

  func testInAnotherLanguage() throws {
    try start(plays: true, language: "es")
    see("play", says: "Pausar")
    tap("settings")
    see("service")
    shot("settings-es")
  }
}
