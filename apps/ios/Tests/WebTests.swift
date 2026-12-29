import XCTest

@testable import CrosstuneApp

/// How far the app goes for an answer. The web is made up, but not the asking.
@MainActor
final class WebTests: XCTestCase {
  private let page = "https://example.com/picture"

  private func fails(_ picture: String, line: UInt = #line) async throws {
    let address = try XCTUnwrap(URL(string: picture), line: line)
    do {
      let data = try await Web.madeUp().picture(at: address)
      XCTFail("answered \(data)", line: line)
    } catch {}
  }

  func testNoAnswerIsKeptOrToldOfAnother() {
    let asks = Web.madeUp().session.configuration
    XCTAssertEqual(asks.httpCookieAcceptPolicy, .never)
    XCTAssertFalse(asks.httpShouldSetCookies)
    XCTAssertNil(asks.urlCache)
    XCTAssertEqual(Web(version: "1.2").session.configuration.timeoutIntervalForResource, 20)
  }

  func testAPictureIsAskedForByTheAppsName() async throws {
    MadeUpWeb.answer([page: .init(body: Data([1, 2, 3]))])
    let picture = try await Web.madeUp().picture(at: XCTUnwrap(URL(string: page)))
    XCTAssertEqual(picture, Data([1, 2, 3]))
    XCTAssertEqual(
      MadeUpWeb.asked.map { $0.value(forHTTPHeaderField: "User-Agent") }, ["Crosstune/1.2 (https://github.com/astrovm/crosstune)"])
  }

  func testAPictureIsAskedForOnlySafely() async throws {
    let unsafe = "http://example.com/picture"
    let there = "https://example.com/there"
    MadeUpWeb.answer([unsafe: .init(body: Data([1]))])
    for address in [unsafe, "data:image/png;base64,AAAA", "file:///etc/hosts", "picture"] { try await fails(address) }
    XCTAssertEqual(MadeUpWeb.asked, [])
    MadeUpWeb.answer([page: .init(status: 302, leadsTo: unsafe), unsafe: .init(body: Data([1]))])
    try await fails(page)
    XCTAssertEqual(MadeUpWeb.asked.count, 1)
    MadeUpWeb.answer([page: .init(status: 302, leadsTo: there), there: .init(body: Data([2]))])
    let moved = try await Web.madeUp().picture(at: XCTUnwrap(URL(string: page)))
    XCTAssertEqual(moved, Data([2]))
  }

  func testAPageThatSaysThereIsNoneIsNoPicture() async throws {
    MadeUpWeb.answer([page: .init(status: 404, body: Data([1, 2, 3]))])
    try await fails(page)
  }

  func testAPictureHasNoMoreBytesThanTheCoresAnswers() async throws {
    let most = Int(mostBytes())
    XCTAssertEqual(most, 8 * 1024 * 1024)
    MadeUpWeb.answer([page: .init(body: Data(count: most))])
    let whole = try await Web.madeUp().picture(at: XCTUnwrap(URL(string: page)))
    XCTAssertEqual(whole.count, most)
    MadeUpWeb.answer([page: .init(body: Data(count: most + 1))])
    try await fails(page)
  }

  func testAnAnswerIsLeftAsSoonAsItsTooLong() async throws {
    let endless = "https://example.com/endless"
    // Kept to the end, as the app's is: one that's gone would leave its answers too.
    let web = Web.madeUp()
    defer { withExtendedLifetime(web) {} }
    MadeUpWeb.answer([endless: .init(body: Data(count: 100_000), ends: false)])
    let start = ContinuousClock.now
    do {
      let (_, body) = try await web.answer(to: URLRequest(url: XCTUnwrap(URL(string: endless))), most: 1_000) { _ in true }
      XCTFail("answered \(body)")
    } catch {
      XCTAssertEqual((error as? URLError)?.code, .dataLengthExceedsMaximum)
    }
    XCTAssertLessThan(start.duration(to: .now), .seconds(10))
    await until("the rest is waited for no longer") { MadeUpWeb.stopped.contains(endless) }
  }
}
