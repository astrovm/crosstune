import UIKit

struct SystemHands: Hands {
  /// A service's app opens its own links when it's installed, and the browser does when it isn't.
  func open(_ address: String) {
    if let url = URL(string: address) { UIApplication.shared.open(url) }
  }

  func openSettings() {
    open(UIApplication.openSettingsURLString)
  }

  func copy(_ text: String) {
    UIPasteboard.general.string = text
  }
}
