import XCTest

@testable import CrosstuneApp

final class ReadOverTests: XCTestCase {
  func testALineIsCutWhereTheSongIs() {
    let plain = { (text: String) in Ruby(text: text, reading: nil) }
    let units = [[Ruby(text: "明日", reading: "あした")], [plain("は")], [plain("「"), Ruby(text: "君", reading: "きみ"), plain("」 ")]]
    let parts = { (sung: Int?) in ReadOver.parts(of: units, sung: sung).map { $0.map { [$0.sung, $0.left] } } }
    XCTAssertEqual(parts(nil), [[["明日", ""]], [["は", ""]], [["「", ""], ["君", ""], ["」\u{A0}", ""]]])
    XCTAssertEqual(parts(1), [[["明", "日"]], [["", "は"]], [["", "「"], ["", "君"], ["", "」\u{A0}"]]])
    XCTAssertEqual(parts(4), [[["明日", ""]], [["は", ""]], [["「", ""], ["", "君"], ["", "」\u{A0}"]]])
    XCTAssertEqual(ReadOver.parts(of: units, sung: 0).joined().map(\.reading), ["あした", nil, nil, "きみ", nil])
  }

  func testThoseThatDontFitGoOnTheNextRow() {
    let sizes = [(40.0, 20.0), (30, 32), (30, 20), (100, 20), (10, 32)].map { CGSize(width: $0.0, height: $0.1) }
    let (places, size) = Rows.placed(sizes, in: 70)
    // Each on the foot of its row, which is as high as its highest, and one wider than a row has one of its own.
    XCTAssertEqual(places, [(0.0, 12.0), (40, 0), (0, 32), (0, 52), (0, 72)].map { CGPoint(x: $0.0, y: $0.1) })
    XCTAssertEqual(size, CGSize(width: 100, height: 104))
    XCTAssertEqual(Rows.placed(sizes, in: nil).size, CGSize(width: 210, height: 32))
    XCTAssertEqual(Rows.placed([], in: 70).size, .zero)
  }

  @MainActor
  func testOneIsDrawnAgainOnlyForWhatItShows() {
    let units = [[Ruby(text: "君", reading: "きみ")]]
    let shown = ReadOver(units: units, sung: 1, shade: .text, letters: 24)
    XCTAssertEqual(shown, ReadOver(units: units, sung: 1, shade: .text, letters: 24))
    for other in [
      ReadOver(units: [], sung: 1, shade: .text, letters: 24), ReadOver(units: units, sung: nil, shade: .text, letters: 24),
      ReadOver(units: units, sung: 1, shade: .dim, letters: 24), ReadOver(units: units, sung: 1, shade: .text, letters: 30),
    ] { XCTAssertNotEqual(shown, other) }
  }
}
