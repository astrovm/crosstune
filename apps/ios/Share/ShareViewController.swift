import SwiftUI
import UIKit

/// The share extension's screen. It opens Crosstune on what was shared and goes away, so it's only read when it can't.
@objc(ShareViewController)
class ShareViewController: UIViewController {
  var handover: any Handover = SystemHandover()

  override func viewDidLoad() {
    super.viewDidLoad()
    view.backgroundColor = .systemBackground
    Task { await handOver() }
  }

  private func handOver() async {
    guard let items = extensionContext?.inputItems as? [NSExtensionItem], let shared = await SharedLink.inItems(items)
    else { return show(.notMusic) }
    if let url = OpenLink.address(for: shared), await handover.open(url, from: self) { return close() }
    // iOS or its owner refused. The app reads what's copied too, and words with no link in them would be a song's name there.
    guard SharedLink.hasLink(shared) else { return show(.notMusic) }
    handover.copy(shared)
    show(.linkCopied)
  }

  private func show(_ notice: Notice.Kind) {
    show(Notice(kind: notice) { [weak self] in self?.close() })
  }

  private func close() {
    extensionContext?.completeRequest(returningItems: nil)
  }
}

extension UIViewController {
  /// Fills the screen with `content`, over what it had.
  func show(_ content: some View) {
    let child = UIHostingController(rootView: content)
    addChild(child)
    child.view.frame = view.bounds
    child.view.autoresizingMask = [.flexibleWidth, .flexibleHeight]
    view.addSubview(child.view)
    child.didMove(toParent: self)
  }
}

/// Why Crosstune didn't open, and what to do about it.
struct Notice: View {
  enum Kind {
    case linkCopied, notMusic

    var title: Phrase? { self == .linkCopied ? .linkCopiedToClipboard : nil }
    var says: Phrase { self == .linkCopied ? .floatingOpen : .errorInvalidUrl }
  }

  let kind: Kind
  let close: () -> Void

  var body: some View {
    ScrollView {
      VStack(spacing: 16) {
        if let title = kind.title { Text(title.text).font(.title2.bold()) }
        Text(kind.says.text)
        Button(action: close) { Text(Phrase.setupDone.text).frame(maxWidth: .infinity) }
          .buttonStyle(.borderedProminent)
          .controlSize(.large)
          .padding(.top, 8)
      }
      .multilineTextAlignment(.center)
      .frame(maxWidth: 420)
      .padding(24)
      .frame(maxWidth: .infinity)
    }
  }
}
