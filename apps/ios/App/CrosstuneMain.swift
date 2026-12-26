import SwiftUI

@main
struct CrosstuneMain: App {
  @StateObject private var app = AppModel(tools: .asked)

  var body: some Scene {
    WindowGroup { Home(app: app) }
  }
}

extension Tools {
  /// The phone's own, or made-up ones for the tests that ask for them.
  fileprivate static var asked: Tools {
    #if DEBUG
      if let pretended { return pretended }
    #endif
    let files = URL.applicationSupportDirectory.appending(path: "Crosstune")
    let version = Bundle.main.version
    return Tools(
      core: Crosstune(phone: WebPhone(version: version), folder: files.path(percentEncoded: false), country: Reader.country(), version: version),
      clock: SystemClock(), music: AppleMusic(player: SystemMusicPlayer()), microphone: Microphone(input: DeviceMicrophone()),
      choices: Choices(shelf: FileShelf(file: files.appending(path: "settings.json")), reader: Reader.language()), hands: SystemHands())
  }
}

extension Bundle {
  /// The app's version, "1.0".
  var version: String { object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" }
}
