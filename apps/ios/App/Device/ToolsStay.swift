import SwiftUI

/// Leaves the buttons at the top while the field is used. Where iOS hides them, an iPad has no other way back to them.
struct ToolsStay: ViewModifier {
  func body(content: Content) -> some View {
    if #available(iOS 17.1, *) {
      content.searchPresentationToolbarBehavior(.avoidHidingContent)
    } else {
      content
    }
  }
}
