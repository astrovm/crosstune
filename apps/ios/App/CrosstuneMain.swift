import SwiftUI

@main
struct CrosstuneMain: App {
  @StateObject private var app = AppModel(tools: .asked)
  private let pictures = Pictures.asked

  var body: some Scene {
    WindowGroup { Home(app: app).environment(\.pictures, pictures) }
  }
}

extension Tools {
  /// The phone's own, or made-up ones for the tests that ask for them.
  fileprivate static var asked: Tools {
    #if DEBUG
      if let pretended { return pretended }
    #endif
    let files = URL.applicationSupportDirectory.appending(path: "Crosstune")
    return Tools(
      core: Crosstune(
        phone: WebPhone(web: .own), folder: files.path(percentEncoded: false), country: Reader.country(), version: Bundle.main.version),
      clock: SystemClock(), music: AppleMusic(player: SystemMusicPlayer()), microphone: Microphone(input: DeviceMicrophone()),
      choices: Choices(shelf: FileShelf(file: files.appending(path: "settings.json")), reader: Reader.language()), hands: SystemHands())
  }
}

extension Pictures {
  /// The web's, or made-up ones for the tests that ask for them.
  fileprivate static var asked: Pictures {
    #if DEBUG
      if let pretended { return pretended }
    #endif
    return Pictures(load: Web.own.picture)
  }
}

extension Web {
  fileprivate static let own = Web(version: Bundle.main.version)
}

extension Bundle {
  /// The app's version, "1.0".
  var version: String { object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" }
}
