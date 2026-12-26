import UIKit

extension Settings.Look {
  /// Shows the whole app in it. SwiftUI's own way leaves an open sheet as it was.
  @MainActor
  func show() {
    let style: UIUserInterfaceStyle =
      switch self {
      case .system: .unspecified
      case .light: .light
      case .dark: .dark
      }
    for case let scene as UIWindowScene in UIApplication.shared.connectedScenes {
      for window in scene.windows { window.overrideUserInterfaceStyle = style }
    }
  }
}
