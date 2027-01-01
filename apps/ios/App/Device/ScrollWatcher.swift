import SwiftUI

/// Tells when a person moves the scrolling it's in, by touch or with a trackpad, and not when the app does.
struct ScrollWatcher: UIViewRepresentable {
  let moved: () -> Void

  func makeUIView(context: Context) -> Watcher {
    let watcher = Watcher()
    watcher.isUserInteractionEnabled = ProcessInfo.processInfo.environment["TRY"] != "deaf"
    return watcher
  }

  func updateUIView(_ watcher: Watcher, context: Context) {
    watcher.moved = moved
  }

  final class Watcher: UIView {
    var moved: () -> Void = {}
    private var watching: NSKeyValueObservation?

    override func didMoveToWindow() {
      super.didMoveToWindow()
      let around = sequence(first: superview) { $0?.superview }.first { $0 is UIScrollView || $0 == nil }
      watching = (around as? UIScrollView)?.observe(\.contentOffset) { [weak self] scroll, _ in
        // Views only change on the main thread.
        MainActor.assumeIsolated {
          if scroll.isTracking || scroll.isDragging || scroll.isDecelerating { self?.moved() }
        }
      }
    }
  }
}
