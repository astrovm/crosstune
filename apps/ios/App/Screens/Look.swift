import SwiftUI

/// A color by day and by night, the same tones as the Android app's.
struct Shade: Equatable {
  let day: UInt32
  let night: UInt32

  static let ground = Shade(day: 0xFBFAFF, night: 0x0E0D13)
  static let high = Shade(day: 0xE9E6F2, night: 0x22212B)
  static let text = Shade(day: 0x1B1A22, night: 0xEDEAF4)
  static let dim = Shade(day: 0x5D596C, night: 0xA7A3B6)

  var color: Color {
    let (day, night) = (Self.color(day), Self.color(night))
    return Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? night : day })
  }

  private static func color(_ code: UInt32) -> UIColor {
    let part = { (shift: UInt32) in CGFloat(code >> shift & 0xFF) / 255 }
    return UIColor(red: part(16), green: part(8), blue: part(0), alpha: 1)
  }
}

extension Settings.Tone {
  var shade: Shade {
    switch self {
    case .violet: Shade(day: 0x5132DB, night: 0xBBAAFF)
    case .ocean: Shade(day: 0x0061A4, night: 0x9CCAFF)
    case .forest: Shade(day: 0x006D35, night: 0x7FDB9B)
    case .sunset: Shade(day: 0x9A4600, night: 0xFFB68B)
    case .rose: Shade(day: 0xA0365F, night: 0xFFB0CB)
    }
  }

  /// What's written on it.
  var onShade: Shade {
    switch self {
    case .violet: Shade(day: 0xFFFFFF, night: 0x1F0F66)
    case .ocean: Shade(day: 0xFFFFFF, night: 0x003258)
    case .forest: Shade(day: 0xFFFFFF, night: 0x003919)
    case .sunset: Shade(day: 0xFFFFFF, night: 0x522300)
    case .rose: Shade(day: 0xFFFFFF, night: 0x5E1135)
    }
  }
}

private struct ToneKey: EnvironmentKey {
  static let defaultValue = Settings.Tone.violet
}

extension EnvironmentValues {
  /// The color the app is in.
  var tone: Settings.Tone {
    get { self[ToneKey.self] }
    set { self[ToneKey.self] = newValue }
  }
}

/// The button for what a screen is for.
struct MainButton: ButtonStyle {
  @Environment(\.tone) private var tone

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .font(.headline)
      .multilineTextAlignment(.center)
      .padding(.horizontal, 24)
      .padding(.vertical, 14)
      .frame(minHeight: 50)
      .foregroundColor(tone.onShade.color)
      .background(tone.shade.color, in: Capsule())
      .opacity(configuration.isPressed ? 0.7 : 1)
      .contentShape(Capsule())
  }
}

extension Label where Title == Text, Icon == Image {
  /// What more than one screen's main button says.
  static var retry: Self { Self(Phrase.retryButton.text, systemImage: "arrow.clockwise") }
  static var openSettings: Self { Self(Phrase.openSettingsButton.text, systemImage: "gearshape") }
}

/// A button for something else there is to do.
struct OtherButton: ButtonStyle {
  @Environment(\.isEnabled) private var isEnabled

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .font(.subheadline.weight(.medium))
      .multilineTextAlignment(.center)
      .padding(.horizontal, 16)
      .padding(.vertical, 10)
      .frame(maxWidth: .infinity, minHeight: 44)
      .foregroundColor(Shade.text.color)
      .background(Shade.high.color, in: Capsule())
      .opacity(!isEnabled ? 0.4 : configuration.isPressed ? 0.7 : 1)
      .contentShape(Capsule())
  }
}

/// A button's icon, with room for a finger. It's as large as in iOS's own bars and no more, and shows larger while it's held.
struct Icon: View {
  let says: Phrase
  let name: String
  /// Whether its name is what's shown, and not a picture of iOS's own.
  var isLetter = false

  var body: some View {
    shape
      .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
      .frame(width: 44, height: 44)
      .contentShape(Rectangle())
      .accessibilityLabel(says.text)
      .accessibilityShowsLargeContentViewer { Label { Text(says.text) } icon: { shape } }
  }

  @ViewBuilder private var shape: some View {
    if isLetter { Text(name).fontWeight(.medium) } else { Image(systemName: name) }
  }
}

extension View {
  /// On the app's own ground.
  func onGround() -> some View {
    frame(maxWidth: .infinity, maxHeight: .infinity)
      .background(Shade.ground.color.ignoresSafeArea())
      .foregroundColor(Shade.text.color)
  }
}
