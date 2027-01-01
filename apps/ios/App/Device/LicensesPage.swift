import SwiftUI
import WebKit

/// The licenses of all that's in the app, a page cargo-about writes.
struct LicensesPage: UIViewRepresentable {
  static let page = Bundle.main.url(forResource: "licenses", withExtension: "html")

  /// Opens an address outside of the app.
  let open: (String) -> Void

  func makeCoordinator() -> Outside { Outside(open) }

  func makeUIView(context: Context) -> WKWebView {
    let view = WKWebView()
    view.navigationDelegate = context.coordinator
    view.isOpaque = false
    if let page = Self.page { view.loadFileURL(page, allowingReadAccessTo: page) }
    return view
  }

  func updateUIView(_ view: WKWebView, context: Context) {}

  /// Its links open outside of the app.
  final class Outside: NSObject, WKNavigationDelegate {
    private let open: (String) -> Void

    init(_ open: @escaping (String) -> Void) { self.open = open }

    func webView(_ view: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
      guard action.navigationType == .linkActivated, let url = action.request.url else { return .allow }
      open(url.absoluteString)
      return .cancel
    }
  }
}
