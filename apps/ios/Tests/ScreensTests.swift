import SwiftUI
import WebKit
import XCTest
import os

@testable import CrosstuneApp

/// What the screens do that isn't seen on them.
@MainActor
final class ScreensTests: XCTestCase {
  private func window() throws -> UIWindow {
    try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.windows.first }.first)
  }

  /// Shows a screen over the app's, which it answers. iOS shows none while the one before it is still going away.
  private func show(_ screen: UIViewController) async throws -> UIViewController {
    let app = try XCTUnwrap(window().rootViewController)
    await until("it's shown") {
      if app.presentedViewController == nil { app.present(screen, animated: false) }
      return app.presentedViewController === screen && !screen.isBeingPresented
    }
    return app
  }

  func testTheWholeAppIsInTheThemeChosen() throws {
    let window = try window()
    for (look, style) in [(Settings.Look.dark, UIUserInterfaceStyle.dark), (.light, .light), (.system, .unspecified)] {
      look.show()
      XCTAssertEqual(window.overrideUserInterfaceStyle, style)
    }
  }

  func testACoverIsAskedForAtItsSizeOnTheScreen() async throws {
    let asked = OSAllocatedUnfairLock(initialState: [String]())
    let pictures = Pictures { address in
      asked.withLock { $0.append(address.lastPathComponent) }
      return try await PretendWeb.picture(at: address)
    }
    let address = { (name: String) in "https://covers.example/\(name).png" }
    let cover = { (address: String?, size: CGFloat) in AnyView(Cover(address: address, size: size).environment(\.pictures, pictures)) }
    let screen = UIHostingController(rootView: cover(nil, 48))
    let app = try await show(screen)
    defer { app.dismiss(animated: false) }
    // This one is there when it's shown, so it isn't asked for again.
    let dusk = await pictures.picture(at: address("dusk"), side: Int(48 * screen.traitCollection.displayScale))
    XCTAssertNotNil(dusk)
    screen.rootView = cover(address("dusk"), 48)
    try await Task.sleep(for: .milliseconds(300))
    screen.rootView = cover(address("sea"), 48)
    await until("another") { asked.withLock { $0.count } == 2 }
    screen.rootView = cover(address("sea"), 90)
    await until("a larger one") { asked.withLock { $0.count } == 3 }
    XCTAssertEqual(asked.withLock { $0 }, ["dusk.png", "sea.png", "sea.png"])
    XCTAssertNil(EnvironmentValues().pictures)
  }

  func testALinkOfTheLicensesOpensOutsideOfTheApp() async throws {
    var opened: [String] = []
    let screen = UIHostingController(rootView: LicensesPage { opened.append($0) })
    let app = try await show(screen)
    defer { app.dismiss(animated: false) }
    func web(in view: UIView) -> WKWebView? { view as? WKWebView ?? view.subviews.lazy.compactMap(web).first }
    await until("the page") { web(in: screen.view).map { $0.url != nil && !$0.isLoading } ?? false }
    let page = try XCTUnwrap(web(in: screen.view))
    // What's behind it shows, which is dark by night.
    XCTAssertFalse(page.isOpaque)
    let address = try await page.evaluateJavaScript("var link = document.querySelector('a[href^=https]'); link.click(); link.href")
    await until("it opens") { !opened.isEmpty }
    XCTAssertEqual(opened, [try XCTUnwrap(address as? String)])
    XCTAssertEqual(page.url, LicensesPage.page)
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

  func testWhoeverShowsTheScrollingIsTold() async throws {
    var told = 0
    let screen = UIHostingController(rootView: ScrollWatcher { told += 1 })
    let app = try await show(screen)
    defer { app.dismiss(animated: false) }
    func watcher(in view: UIView) -> ScrollWatcher.Watcher? {
      view as? ScrollWatcher.Watcher ?? view.subviews.lazy.compactMap(watcher).first
    }
    await until("it's there") { watcher(in: screen.view) != nil }
    watcher(in: screen.view)?.moved()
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
    XCTAssertFalse(UIApplication.shared.isIdleTimerDisabled)
    let app = try await show(screen)
    await until("it stays on") { UIApplication.shared.isIdleTimerDisabled }
    player.press(.toggle)
    await until("it may go off, paused") { !UIApplication.shared.isIdleTimerDisabled }
    player.press(.toggle)
    await until("it stays on again") { UIApplication.shared.isIdleTimerDisabled }
    app.dismiss(animated: false)
    await until("it may go off, with no words on it") { !UIApplication.shared.isIdleTimerDisabled }
  }

  func testTheScreenStaysOnFromOnePageOfWordsToTheNext() async throws {
    let world = World(track: .tune)
    let player = world.app.player
    player.look()
    let words = try XCTUnwrap(player.words)
    await until("its words") { !words.lines.isEmpty }
    let page = { (id: Int) in AnyView(WordsView(words: words, choices: world.app.choices, choose: { _ in }).id(id)) }
    let screen = UIHostingController(rootView: page(1))
    let app = try await show(screen)
    await until("it stays on") { UIApplication.shared.isIdleTimerDisabled }
    screen.rootView = page(2)
    try await Task.sleep(for: .milliseconds(300))
    XCTAssertTrue(UIApplication.shared.isIdleTimerDisabled)
    app.dismiss(animated: false)
    await until("it may go off") { !UIApplication.shared.isIdleTimerDisabled }
  }
}
