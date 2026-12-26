import SwiftUI
import XCTest

@testable import CrosstuneApp

/// What the screens do that isn't seen on them.
@MainActor
final class ScreensTests: XCTestCase {
  private func window() throws -> UIWindow {
    try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.windows.first }.first)
  }

  func testTheWholeAppIsInTheThemeChosen() throws {
    let window = try window()
    for (look, style) in [(Settings.Look.dark, UIUserInterfaceStyle.dark), (.light, .light), (.system, .unspecified)] {
      look.show()
      XCTAssertEqual(window.overrideUserInterfaceStyle, style)
    }
  }

  func testOnlyAPersonsScrollingIsTold() throws {
    let scroll = Scroll()
    let between = UIView()
    let watcher = ScrollWatcher.Watcher()
    var told = 0
    watcher.moved = { told += 1 }
    between.addSubview(watcher)
    scroll.addSubview(between)
    try window().addSubview(scroll)
    defer { scroll.removeFromSuperview() }
    scroll.contentOffset.y = 10
    XCTAssertEqual(told, 0)
    scroll.isHeld = true
    scroll.contentOffset.y = 20
    XCTAssertEqual(told, 1)
  }

  /// One that can be held without a finger.
  private final class Scroll: UIScrollView {
    var isHeld = false
    override var isDragging: Bool { isHeld }
  }

  func testTheScreenStaysOnWhileTheWordsFollowASong() async throws {
    let world = World(track: .tune)
    let player = world.app.player
    player.look()
    let words = try XCTUnwrap(player.words)
    await until("its words") { !words.lines.isEmpty }
    let screen = UIHostingController(rootView: WordsView(words: words, choices: world.app.choices, choose: { _ in }))
    let shown = try XCTUnwrap(window().rootViewController)
    XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled)
    shown.present(screen, animated: false)
    await until("it stays on") { UIApplication.shared.isIdleTimerDisabled }
    player.press(.toggle)
    await until("it may go off, paused") { !UIApplication.shared.isIdleTimerDisabled }
    player.press(.toggle)
    await until("it stays on again") { UIApplication.shared.isIdleTimerDisabled }
    shown.dismiss(animated: false)
    await until("it may go off, with no words on it") { !UIApplication.shared.isIdleTimerDisabled }
  }
}
