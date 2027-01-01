import XCTest

@testable import CrosstuneApp

/// What the core asks of the web, as iOS asks it. The web is made up, but not the asking.
final class WebPhoneTests: XCTestCase {
  private let page = "https://example.com/page"

  private func phone(patience: TimeInterval = 20) -> WebPhone {
    WebPhone(web: .madeUp(patience: patience))
  }

  private func request(
    _ url: String, headers: [Header] = [], body: String? = nil, follows: Bool = true, maxBytes: UInt64 = 1_000
  ) -> WebRequest {
    WebRequest(url: url, headers: headers, body: body, follows: follows, maxBytes: maxBytes)
  }

  private func assertUnreachable(_ phone: WebPhone, _ request: WebRequest, line: UInt = #line) async {
    do {
      let answer = try await phone.send(request: request)
      XCTFail("answered \(answer)", line: line)
    } catch {
      XCTAssertEqual(error as? WebError, .Unreachable, line: line)
    }
  }

  func testAPageIsAskedForByTheAppsName() async throws {
    MadeUpWeb.answer([page: .init(status: 404, headers: ["X-Said": "yes"], body: Data("ñandú".utf8))])
    let answer = try await phone().send(request: request(page, headers: [Header(name: "Accept", value: "text/html")]))
    XCTAssertEqual(answer.status, 404)
    XCTAssertEqual(answer.url, page)
    XCTAssertEqual(answer.body, "ñandú")
    XCTAssertEqual(answer.headers.first { $0.name.lowercased() == "x-said" }?.value, "yes")
    let asked = try XCTUnwrap(MadeUpWeb.asked.first)
    XCTAssertEqual(asked.httpMethod, "GET")
    XCTAssertEqual(asked.value(forHTTPHeaderField: "Accept"), "text/html")
    XCTAssertEqual(asked.value(forHTTPHeaderField: "User-Agent"), "Crosstune/1.2 (https://github.com/astrovm/crosstune)")
  }

  func testAPageIsAskedForInEnglishUnlessItsWantedInAnother() async throws {
    MadeUpWeb.answer([page: .init(body: Data("a".utf8))])
    _ = try await phone().send(request: request(page))
    _ = try await phone().send(request: request(page, headers: [Header(name: "Accept-Language", value: "ja")]))
    XCTAssertEqual(MadeUpWeb.asked.map { $0.value(forHTTPHeaderField: "Accept-Language") }, ["en", "ja"])
  }

  func testABodyIsPosted() async throws {
    MadeUpWeb.answer([page: .init(body: Data("{}".utf8))])
    _ = try await phone().send(request: request(page, body: "q=ñ"))
    XCTAssertEqual(MadeUpWeb.asked.map(\.httpMethod), ["POST"])
    XCTAssertEqual(MadeUpWeb.posted, "q=ñ")
  }

  func testARedirectIsFollowedOnlyWhenAsked() async throws {
    let there = "https://example.com/there"
    let answers = [page: MadeUpWeb.Answer(status: 302, leadsTo: there), there: .init(body: Data("there".utf8))]
    MadeUpWeb.answer(answers)
    let followed = try await phone().send(request: request(page))
    XCTAssertEqual([followed.url, followed.body], [there, "there"])
    MadeUpWeb.answer(answers)
    let stayed = try await phone().send(request: request(page, follows: false))
    XCTAssertEqual(stayed.url, page)
    XCTAssertEqual(stayed.status, 302)
    XCTAssertEqual(stayed.headers.first { $0.name.lowercased() == "location" }?.value, there)
    XCTAssertEqual(MadeUpWeb.asked.count, 1)
  }

  func testAPageIsReadByTheEncodingItSays() async throws {
    // "é" in Latin-1, which isn't UTF-8.
    let latin = Data([0xE9])
    MadeUpWeb.answer([page: .init(headers: ["Content-Type": "text/html; charset=ISO-8859-1"], body: latin)])
    let said = try await phone().send(request: request(page))
    XCTAssertEqual(said.body, "é")
    // Whatever of it can be read, when it isn't in what it says.
    MadeUpWeb.answer([page: .init(headers: ["Content-Type": "text/html; charset=utf-8"], body: Data("a".utf8) + latin)])
    let unsaid = try await phone().send(request: request(page))
    XCTAssertEqual(unsaid.body, "a\u{FFFD}")
  }

  func testMoreThanWhatsAskedForIsNoAnswer() async throws {
    MadeUpWeb.answer([page: .init(body: Data(count: 10))])
    let whole = try await phone().send(request: request(page, maxBytes: 10))
    XCTAssertEqual(whole.body.utf8.count, 10)
    await assertUnreachable(phone(), request(page, maxBytes: 9))
  }

  func testWhatDoesntAnswerIsUnreachable() async {
    MadeUpWeb.answer([:])
    await assertUnreachable(phone(), request(page))
    await assertUnreachable(phone(), request(""))
    // Something that isn't the web has no status.
    await assertUnreachable(phone(), request("data:text/plain,a"))
  }

  func testAnAnswerThatNeverEndsIsLeft() async {
    MadeUpWeb.answer([page: .init(ends: false)])
    let start = ContinuousClock.now
    await assertUnreachable(phone(patience: 0.3), request(page))
    XCTAssertLessThan(start.duration(to: .now), .seconds(10))
  }

  func testItSleepsAndNamesALanguage() async {
    let start = ContinuousClock.now
    await phone().sleep(ms: 30)
    XCTAssertGreaterThanOrEqual(start.duration(to: .now), .milliseconds(30))
    XCTAssertEqual(phone().languageOf(text: "Esta es una canción que canto en mi casa por la mañana")?.tag, "es")
  }
}
