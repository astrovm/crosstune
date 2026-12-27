import UniformTypeIdentifiers
import XCTest

@MainActor
final class SharedItemsTests: XCTestCase {
  private let link = "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"

  private func item(_ attachments: [NSItemProvider], text: String? = nil) -> NSExtensionItem {
    let item = NSExtensionItem()
    item.attachments = attachments
    item.attributedContentText = text.map { NSAttributedString(string: $0) }
    return item
  }

  private func provider(_ value: any NSSecureCoding, _ type: UTType) -> NSItemProvider {
    NSItemProvider(item: value, typeIdentifier: type.identifier)
  }

  func testReadsAnAddress() async throws {
    let url = try XCTUnwrap(NSURL(string: link))
    for given in [NSItemProvider(object: url), provider(url, .url)] {
      let shared = await SharedLink.inItems([item([given])])
      XCTAssertEqual(shared, link)
    }
  }

  func testReadsATextOfAnyKindWithALink() async {
    let text = "Song - \(link)"
    let kinds: [any NSSecureCoding] = [text as NSString, NSAttributedString(string: text), Data(text.utf8) as NSData]
    for kind in kinds {
      let shared = await SharedLink.inItems([item([provider(kind, .plainText)])])
      XCTAssertEqual(shared, link, "\(type(of: kind))")
    }
    let book = Data((text + String(repeating: " ", count: SharedLink.mostRead)).utf8)
    let long = await SharedLink.inItems([item([provider(book as NSData, .plainText)])])
    XCTAssertNil(long)
  }

  func testAddressesComeFirstThenTextsThenWhatsAroundThem() async throws {
    let own = "spotify:track:4uLU6hMCjMI75M1A2tKUQC"
    let around = item([provider("Song - deezer.com/track/2" as NSString, .plainText)], text: "deezer.com/track/3")
    let page = NSItemProvider(object: try XCTUnwrap(NSURL(string: "https://example.com/a")))
    let address = NSItemProvider(object: try XCTUnwrap(NSURL(string: own)))
    let shared = await SharedLink.inItems([around, item([page, address])])
    XCTAssertEqual(shared, own)
    // An address with no music doesn't hide the text beside it.
    let text = await SharedLink.inItems([item([page], text: "deezer.com/track/4"), around])
    XCTAssertEqual(text, "deezer.com/track/2")
  }

  func testLeavesFilesOut() async throws {
    let file = try XCTUnwrap(NSURL(string: "file:///tmp/song.mp3"))
    let shared = await SharedLink.inItems([
      item([NSItemProvider(object: file), provider("FILE:///tmp/a.txt" as NSString, .url), provider(link as NSString, .plainText)])
    ])
    XCTAssertEqual(shared, link)
    // Words that only start like one are no file.
    let notes = await SharedLink.inItems([item([provider("File: concert notes\n\(link)" as NSString, .plainText)])])
    XCTAssertEqual(notes, link)
  }

  func testReadsTheTextAroundTheAttachments() async {
    let shared = await SharedLink.inItems([item([], text: "a song"), item([], text: "see \(link)")])
    XCTAssertEqual(shared, link)
  }

  func testFindsNothingInAnythingElse() async {
    let nothing = await SharedLink.inItems([])
    let picture = await SharedLink.inItems([item([provider(Data([1, 2]) as NSData, .png)])])
    let number = await SharedLink.inItems([item([provider(5 as NSNumber, .plainText)])])
    XCTAssertEqual([nothing, picture, number], [nil, nil, nil])
  }
}
