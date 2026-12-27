#if DEBUG
import Foundation

extension Tools {
  /// What the app is made with when a test that isn't in it starts it. The test says so with a folder of its own, PRETEND,
  /// where it finds what was done outside of the app, in `done`, and can put what's chosen, in `settings.json`, and what can't be
  /// reached, in `cut-off`.
  static var pretended: Tools? {
    let said = ProcessInfo.processInfo.environment
    guard let folder = said["PRETEND"].map({ URL(fileURLWithPath: $0) }) else { return nil }
    let done = folder.appending(path: "done")
    let tell = { (what: String) in
      let before = (try? String(contentsOf: done, encoding: .utf8)) ?? ""
      try? (before + what + "\n").write(to: done, atomically: true, encoding: .utf8)
    }
    let clock = SystemClock()

    let player = PretendPlayer(
      access: access(said["PRETEND_ACCESS"]), track: track(said["PRETEND_PLAYS"]), clock: clock)
    player.answer = access(said["PRETEND_ANSWER"])
    player.tell = tell

    let microphone = PretendMicrophone()
    microphone.isAllowed = said["PRETEND_MICROPHONE"] != "refused"
    if said["PRETEND_HEARS"] == "song" { microphone.hears = [PretendMicrophone.tone] }

    let hands = PretendHands()
    hands.tell = tell

    let phone = PretendPhone(clock: clock, cutOffFile: folder.appending(path: "cut-off"))
    if let language = said["PRETEND_READS"] { phone.reads(language) }

    return Tools(
      core: Crosstune(
        phone: phone, folder: folder.appending(path: "found").path(percentEncoded: false), country: "US", version: "1.0"),
      clock: clock, music: AppleMusic(player: player), microphone: Microphone(input: microphone),
      choices: Choices(shelf: FileShelf(file: folder.appending(path: "settings.json")), reader: Reader.language()), hands: hands)
  }

  private static func track(_ said: String?) -> Track? {
    switch said {
    case "nothing": nil
    case "nameless": Track(title: "Track 01", artist: "", album: "", duration: 200)
    default: .tune
    }
  }

  private static func access(_ said: String?) -> AppleMusic.Access {
    switch said {
    case "not asked": .notAsked
    case "refused": .refused
    default: .allowed
    }
  }
}

extension Pictures {
  static var pretended: Pictures? {
    ProcessInfo.processInfo.environment["PRETEND"] == nil ? nil : Pictures(load: PretendWeb.picture)
  }
}
#endif
