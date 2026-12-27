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
    let address = "https://en.wikipedia.org/wiki/Song_(band)"
    let url = try XCTUnwrap(NSURL(string: address))
    for given in [NSItemProvider(object: url), provider(url, .url)] {
      let shared = await SharedLink.inItems([item([given])])
      XCTAssertEqual(shared, address)
    }
  }

  func testReadsATextOfAnyKindWithALink() async {
    let text = "Song - \(link)"
    let kinds: [any NSSecureCoding] = [text as NSString, NSAttributedString(string: text), Data(text.utf8) as NSData]
    for kind in kinds {
      let shared = await SharedLink.inItems([item([provider(kind, .plainText)])])
      XCTAssertEqual(shared, text, "\(type(of: kind))")
    }
  }

  func testHandsOverEveryTextOnceAndAddressesFirst() async throws {
    let url = try XCTUnwrap(NSURL(string: link))
    let shared = await SharedLink.inItems([
      item([provider("more at https://example.com/a or https://example.com/b" as NSString, .plainText)], text: "https://example.com/c"),
      item([NSItemProvider(object: url), provider("Song - \(link)" as NSString, .plainText)], text: "Song - \(link)"),
    ])
    XCTAssertEqual(shared, "\(link)\nmore at https://example.com/a or https://example.com/b\nSong - \(link)\nhttps://example.com/c")
  }

  func testSpotifysOwnAddressComesBeforeALinkInTheText() async throws {
    let own = try XCTUnwrap(NSURL(string: "spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
    let shared = await SharedLink.inItems([item([NSItemProvider(object: own)], text: "Also https://www.deezer.com/track/3135556")])
    XCTAssertEqual(shared, "spotify:track:4uLU6hMCjMI75M1A2tKUQC\nAlso https://www.deezer.com/track/3135556")
  }

  func testLeavesFilesOut() async throws {
    let file = try XCTUnwrap(NSURL(string: "file:///tmp/song.mp3"))
    let shared = await SharedLink.inItems([
      item([NSItemProvider(object: file), provider("FILE:///tmp/a.txt" as NSString, .url), provider(link as NSString, .plainText)])
    ])
    XCTAssertEqual(shared, link)
    // Words that only start like one are no file.
    let notes = await SharedLink.inItems([item([provider("File: concert notes\n\(link)" as NSString, .plainText)])])
    XCTAssertEqual(notes, "File: concert notes\n\(link)")
  }

  func testReadsTheTextAroundTheAttachments() async {
    let shared = await SharedLink.inItems([item([], text: "a song"), item([], text: "see \(link)")])
    XCTAssertEqual(shared, "a song\nsee \(link)")
  }

  func testFindsNothingInAnythingElse() async {
    let nothing = await SharedLink.inItems([])
    let picture = await SharedLink.inItems([item([provider(Data([1, 2]) as NSData, .png)])])
    let number = await SharedLink.inItems([item([provider(5 as NSNumber, .plainText)])])
    XCTAssertEqual([nothing, picture, number], [nil, nil, nil])
  }
}
