import CrosstuneApp

/// What the share extension calls of the core. The extension has its own, and its code in these tests calls the app's.
func linkIn(text: String) -> String? { CrosstuneApp.linkIn(text: text) }
