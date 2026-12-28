import SwiftUI
import XCTest

private final class FakeContext: NSExtensionContext {
  let shared: [Any]
  var closed = 0

  init(_ shared: [Any]) { self.shared = shared }

  override var inputItems: [Any] { shared }
  override func completeRequest(returningItems items: [Any]?, completionHandler: ((Bool) -> Void)? = nil) { closed += 1 }
}

/// Not the real clipboard, which never answers a test that runs without an app.
private final class FakeHandover: Handover {
  let opens: Bool
  var opened: [URL] = []
  var copied: [String] = []

  init(opens: Bool) { self.opens = opens }

  func open(_ url: URL, from screen: UIViewController) async -> Bool {
    opened.append(url)
    return opens
  }
  func copy(_ link: String) { copied.append(link) }
}

private final class TestController: ShareViewController {
  var context: FakeContext?

  override var extensionContext: NSExtensionContext? { context }

  var notice: Notice? { children.compactMap { $0 as? UIHostingController<Notice> }.first?.rootView }
}

@MainActor
final class ShareViewControllerTests: XCTestCase {
  private let link = "https://www.deezer.com/track/1?b=c"

  private func controller(sharing text: String, opens: Bool) async throws -> (TestController, FakeContext, FakeHandover) {
    let item = NSExtensionItem()
    item.attributedContentText = NSAttributedString(string: text)
    let context = FakeContext([item])
    let (controller, handover) = try await controller(in: context, opens: opens)
    return (controller, context, handover)
  }

  private func controller(in context: FakeContext?, opens: Bool) async throws -> (TestController, FakeHandover) {
    let handover = FakeHandover(opens: opens)
    let controller = TestController()
    controller.context = context
    controller.handover = handover
    controller.loadViewIfNeeded()
    for _ in 1...200 where context?.closed != 1 && controller.notice == nil { try await Task.sleep(for: .milliseconds(10)) }
    return (controller, handover)
  }

  func testOpensCrosstuneAndGoesAway() async throws {
    let (controller, context, handover) = try await controller(sharing: link, opens: true)
    XCTAssertEqual(handover.opened.map(\.absoluteString), ["crosstune://open?link=https%3A%2F%2Fwww.deezer.com%2Ftrack%2F1%3Fb%3Dc"])
    XCTAssertEqual(handover.copied, [])
    XCTAssertEqual(context.closed, 1)
    XCTAssertNil(controller.notice)
  }

  func testCopiesTheSameWhenItCannotOpen() async throws {
    let (controller, context, handover) = try await controller(sharing: "News \(link) song https://tidal.com/track/2", opens: false)
    XCTAssertEqual(controller.notice?.kind, .linkCopied)
    XCTAssertEqual(handover.copied, [link])
    XCTAssertEqual(handover.opened.compactMap(OpenLink.link), handover.copied)
    XCTAssertEqual(context.closed, 0)
    controller.notice?.close()
    XCTAssertEqual(context.closed, 1)
  }

  func testSaysWhenThereIsNoMusic() async throws {
    let (controller, context, handover) = try await controller(sharing: "Meet me at 8 https://example.com/private", opens: true)
    XCTAssertEqual(controller.notice?.kind, .notMusic)
    XCTAssertEqual(handover.opened, [])
    XCTAssertEqual(handover.copied, [])
    controller.notice?.close()
    XCTAssertEqual(context.closed, 1)
  }

  func testSaysSoWhenNothingItReadsIsShared() async throws {
    for context in [FakeContext(["text"]), nil] {
      let (controller, handover) = try await controller(in: context, opens: true)
      XCTAssertEqual(controller.notice?.kind, .notMusic)
      XCTAssertEqual(handover.opened, [])
      XCTAssertEqual(handover.copied, [])
    }
  }

  func testAsksIOSOnceHoweverOftenItComesOnScreen() {
    let once = Once()
    var asked: [Int] = []
    once.act { asked.append(1) }
    once.act { asked.append(2) }
    XCTAssertEqual(asked, [1])
  }

  func testSaysWhatToDo() {
    XCTAssertEqual(Notice.Kind.linkCopied.title?.text, "Link copied")
    XCTAssertEqual(Notice.Kind.linkCopied.says.text, "Open Crosstune")
    XCTAssertNil(Notice.Kind.notMusic.title)
    XCTAssertEqual(Notice.Kind.notMusic.says.text, "That's not a song, album, artist or playlist link.")
    for kind in [Notice.Kind.linkCopied, .notMusic] {
      XCTAssertNotNil(ImageRenderer(content: Notice(kind: kind) {}.frame(width: 320, height: 480)).uiImage)
    }
  }
}
