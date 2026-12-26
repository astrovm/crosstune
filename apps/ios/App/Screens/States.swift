import SwiftUI

/// One thing said where there's nothing else to show, with what can be done about it.
struct StateView<Buttons: View>: View {
  let icon: String
  var title: String?
  let says: String
  @ViewBuilder var buttons: Buttons

  var body: some View {
    Middle(says: [title, says].compactMap { $0 }.joined(separator: ". ")) {
      Image(systemName: icon).font(.system(size: 40)).foregroundColor(Shade.dim.color).accessibilityHidden(true)
      if let title { Text(title).font(.title2.bold()) }
      Text(says).accessibilityIdentifier("state")
      buttons
    }
  }
}

extension StateView where Buttons == EmptyView {
  init(icon: String, says: String) {
    self.init(icon: icon, says: says) { EmptyView() }
  }
}

/// Something that takes a moment.
struct Waiting: View {
  let says: String

  var body: some View {
    Middle(says: says) {
      ProgressView().controlSize(.large)
      Text(says).foregroundColor(Shade.dim.color).accessibilityIdentifier("state")
    }
  }
}

/// The microphone is open.
struct ListeningView: View {
  let stop: () -> Void
  @Environment(\.tone) private var tone
  @Environment(\.accessibilityReduceMotion) private var isStill
  @State private var isWide = false

  var body: some View {
    Middle(says: Phrase.listeningText.text) {
      Image(systemName: "waveform")
        .font(.system(size: 52, weight: .medium))
        .foregroundColor(tone.onShade.color)
        .frame(width: 132, height: 132)
        .background(tone.shade.color, in: Circle())
        .background(tone.shade.color.opacity(0.25), in: Circle().scale(isWide ? 1.35 : 1))
        .padding(28)
        .accessibilityHidden(true)
        .onAppear {
          if isStill { return }
          withAnimation(.easeInOut(duration: 0.9).repeatForever()) { isWide = true }
        }
      Text(Phrase.listeningText.text).font(.title2.bold()).accessibilityIdentifier("state")
      Button(Phrase.lyricsStopListening.text, action: stop).buttonStyle(OtherButton()).accessibilityIdentifier("stop")
    }
  }
}

/// The middle of the screen, that scrolls only when large letters need more than there is.
private struct Middle<Content: View>: View {
  /// What a screen reader is told as it comes.
  let says: String
  @ViewBuilder let content: Content

  var body: some View {
    ViewThatFits(in: .vertical) {
      column
      ScrollView { column }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .onAppear { UIAccessibility.post(notification: .announcement, argument: says) }
  }

  private var column: some View {
    VStack(spacing: 16) { content }
      .multilineTextAlignment(.center)
      .frame(maxWidth: 420)
      .padding(24)
      .frame(maxWidth: .infinity)
  }
}
