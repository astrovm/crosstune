import XCTest

@testable import CrosstuneApp

final class OpenLinkTests: XCTestCase {
  func testALinkComesOutAsItWentIn() throws {
    let link = "https://example.com/a b?q=1+1&r=é#x=%20"
    let address = try XCTUnwrap(OpenLink.address(for: link))
    XCTAssertEqual(address.absoluteString, "crosstune://open?link=https%3A%2F%2Fexample.com%2Fa%20b%3Fq%3D1%2B1%26r%3D%C3%A9%23x%3D%2520")
    XCTAssertEqual(OpenLink.link(in: address), link)
  }

  func testOtherAddressesHaveNoneInside() throws {
    for address in ["https://open?link=a", "crosstune://open", "crosstune://open?url=a", "crosstune://other?link=a", "crosstune:open?link=a"] {
      XCTAssertNil(OpenLink.link(in: try XCTUnwrap(URL(string: address))), address)
    }
    XCTAssertEqual(OpenLink.link(in: try XCTUnwrap(URL(string: "Crosstune://open?a=b&link=c"))), "c")
    XCTAssertEqual(OpenLink.link(in: try XCTUnwrap(URL(string: "crosstune://open?link=a&link=b"))), "a")
  }
}
