#if os(iOS)
import SwiftUI
import UIKit

/// The two ways a link gets from the share extension to the app. ShareViewController picks one, and tests have their own.
@MainActor
protocol Handover {
  /// Opens the app that takes a link, and says if one did.
  func open(_ url: URL, from screen: UIViewController) async -> Bool
  func copy(_ link: String)
}

struct SystemHandover: Handover {
  /// Through SwiftUI, as iOS always refuses a share extension's own NSExtensionContext.open. It asks before it opens the
  /// app, so this is also false when the answer is no.
  func open(_ url: URL, from screen: UIViewController) async -> Bool {
    await withCheckedContinuation { answer in
      screen.show(Opener(url: url) { answer.resume(returning: $0) })
    }
  }

  func copy(_ link: String) {
    UIPasteboard.general.string = link
  }
}

/// Opens its address once it's on the screen, where SwiftUI's way of opening one works.
private struct Opener: View {
  let url: URL
  let opened: (Bool) -> Void
  @Environment(\.openURL) private var openURL
  @State private var asked = false

  var body: some View {
    Color.clear.onAppear {
      guard !asked else { return }
      asked = true
      openURL(url, completion: opened)
    }
  }
}
#endif
