import Foundation
import UniformTypeIdentifiers

extension SharedLink {
  /// What was shared that can have a link: Safari and Spotify share an address, YouTube Music and others a text with one in it.
  @MainActor
  static func inItems(_ items: [NSExtensionItem]) async -> String? {
    let attachments = items.flatMap { $0.attachments ?? [] }
    var parts: [String] = []
    // Addresses first, as the text beside one can have others.
    for type in [UTType.url, .plainText] {
      for attachment in attachments where attachment.hasItemConformingToTypeIdentifier(type.identifier) {
        // A file has no song Crosstune knows. Its address has a "/", as words that start with "File:" don't.
        guard let text = await text(of: attachment, as: type), text.prefix(6).lowercased() != "file:/" else { continue }
        parts += inText(text)
      }
    }
    parts += items.compactMap { $0.attributedContentText?.string }.flatMap(inText)
    return together(parts)
  }

  @MainActor
  private static func text(of attachment: NSItemProvider, as type: UTType) async -> String? {
    await withCheckedContinuation { read in
      // It's read on a thread of its own, where code of the main actor's ends the extension.
      attachment.loadItem(forTypeIdentifier: type.identifier) { @Sendable item, _ in
        // Each app gives its own kind of thing for the same type.
        let text: String? =
          switch item {
          case let url as URL: url.absoluteString
          case let text as String: text
          case let text as NSAttributedString: text.string
          // What an address turns into on its way here isn't its text.
          case let data as Data where type == .url:
            (try? NSURL.object(withItemProviderData: data, typeIdentifier: type.identifier))?.absoluteString
          case let data as Data: String(data: data, encoding: .utf8)
          default: nil
          }
        read.resume(returning: text)
      }
    }
  }
}
