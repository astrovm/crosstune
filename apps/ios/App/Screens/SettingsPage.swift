import SwiftUI

struct SettingsPage: View {
  private static let privacy = "https://crosstune.cc/privacy/"
  private static let code = "https://github.com/astrovm/crosstune"

  @ObservedObject var app: AppModel
  @ObservedObject var choices: Choices

  var body: some View {
    NavigationStack {
      Form {
        Section { opening }
        Section { look }
        Section { words }
        Section(Phrase.settingsAboutTitle.text) { about }
      }
      .modifier(WholeChoices())
      .navigationTitle(Phrase.settingsTitle.text)
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button(Phrase.setupDone.text) { app.isInSettings = false }.accessibilityIdentifier("done")
        }
      }
    }
  }

  private func binding<Value>(_ setting: WritableKeyPath<Settings, Value>) -> Binding<Value> {
    Binding(get: { choices.now[keyPath: setting] }, set: { value in app.choose { $0[keyPath: setting] = value } })
  }

  @ViewBuilder
  private var opening: some View {
    Picker(Phrase.settingsDefaultLabel.text, selection: binding(\.service)) {
      if choices.now.service == nil { Text(Phrase.chooseAppButton.text).tag(Service?.none) }
      ForEach(services(), id: \.self) { Text(serviceLabel(service: $0)).tag(Optional($0)) }
    }
    .modifier(Choice(name: "service"))
    if let service = choices.now.service {
      Picker(Phrase.settingLinkOpens.text, selection: binding(\.linkOpens)) {
        Text(Phrase.linkPlaysIn.text(serviceLabel(service: service))).tag(Settings.LinkOpens.inService)
        Text(Phrase.linkShows.text).tag(Settings.LinkOpens.here)
      }
      .modifier(Choice(name: "link-opens"))
    }
    Picker(Phrase.settingNotFound.text, selection: binding(\.notFound)) {
      Text(Phrase.notFoundAsk.text).tag(Settings.NotFound.ask)
      Text(Phrase.notFoundOriginal.text).tag(Settings.NotFound.original)
      Text(Phrase.notFoundSearch.text).tag(Settings.NotFound.search)
    }
    .modifier(Choice(name: "not-found"))
  }

  @ViewBuilder
  private var look: some View {
    Picker(Phrase.settingTheme.text, selection: binding(\.look)) {
      Text(Phrase.languageSystemDefault.text).tag(Settings.Look.system)
      Text(Phrase.themeLight.text).tag(Settings.Look.light)
      Text(Phrase.themeDark.text).tag(Settings.Look.dark)
    }
    .modifier(Choice(name: "look"))
    Picker(Phrase.settingColor.text, selection: binding(\.tone)) {
      Text(Phrase.paletteViolet.text).tag(Settings.Tone.violet)
      Text(Phrase.paletteOcean.text).tag(Settings.Tone.ocean)
      Text(Phrase.paletteForest.text).tag(Settings.Tone.forest)
      Text(Phrase.paletteSunset.text).tag(Settings.Tone.sunset)
      Text(Phrase.paletteRose.text).tag(Settings.Tone.rose)
    }
    .modifier(Choice(name: "color"))
    // iOS has a language for each app, in the phone's settings.
    Button(action: app.openSettings) {
      HStack {
        Text(Phrase.settingLanguage.text).foregroundColor(.primary)
        Spacer()
        Text(Reader.name(of: Reader.language())).foregroundColor(.secondary)
        Image(systemName: "arrow.up.forward").font(.footnote).foregroundColor(.secondary).accessibilityHidden(true)
      }
    }
    .accessibilityIdentifier("language")
  }

  @ViewBuilder
  private var words: some View {
    Picker(Phrase.settingTranslateInto.text, selection: binding(\.translateInto)) {
      Text(Phrase.translateIntoAppLanguage.text).tag(String?.none)
      ForEach(translatedInto(), id: \.self) { Text(Reader.name(of: $0)).tag(Optional($0)) }
    }
    .modifier(Choice(name: "translate-into"))
    WordsSizes(size: binding(\.wordsScale)).modifier(Choice(name: "words-size"))
  }

  @ViewBuilder
  private var about: some View {
    LabeledContent(Phrase.settingsVersion.text, value: Bundle.main.version).accessibilityIdentifier("version")
    leads(to: Self.privacy, Phrase.privacyPolicy.text).accessibilityIdentifier("privacy")
    NavigationLink(Phrase.settingsLicenses.text) {
      LicensesPage(open: app.openPage).ignoresSafeArea(edges: .bottom).navigationTitle(Phrase.settingsLicenses.text)
    }
    .accessibilityIdentifier("licenses")
    leads(to: Self.code, "GitHub").accessibilityIdentifier("code")
  }

  private func leads(to address: String, _ says: String) -> some View {
    Button { app.openPage(address) } label: {
      HStack {
        Text(says).foregroundColor(.primary)
        Spacer()
        Image(systemName: "arrow.up.forward").font(.footnote).foregroundColor(.secondary).accessibilityHidden(true)
      }
    }
  }
}

/// One thing to choose. Its menu keeps the color it was made with, so it's made again with each.
private struct Choice: ViewModifier {
  let name: String
  @Environment(\.tone) private var tone

  func body(content: Content) -> some View {
    content.id("\(name) \(tone)").accessibilityIdentifier(name)
  }
}

/// Menus cut what's chosen to a line, which the largest letters don't fit in, so with those each has a screen of its own.
private struct WholeChoices: ViewModifier {
  @Environment(\.dynamicTypeSize) private var letters

  func body(content: Content) -> some View {
    if letters.isAccessibilitySize { content.pickerStyle(.navigationLink) } else { content }
  }
}
