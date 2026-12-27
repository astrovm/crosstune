import Combine
import Foundation

/// What the app shows, and what each of its buttons does.
@MainActor
final class AppModel: ObservableObject {
  /// How long a passing word stays, as that a link was copied.
  static let saidForMs: UInt64 = 3_000
  /// How long a song that was heard is taken to go on for, unless its length is known.
  static let longestHeardMs: Int64 = 600_000

  /// What's on the first screen, over the words of what plays.
  enum Finding: Equatable {
    case nothing
    case looking(isLink: Bool)
    /// The songs named like what was typed.
    case songs(typed: String, [Song])
    case listening
    case problem(Phrase, WayOut?)
  }

  /// What can be done about a problem.
  enum WayOut: Equatable {
    case find(String, fromOutside: Bool)
    case listen
    case openSettings
  }

  /// A screen over the first one.
  enum Page: Hashable {
    case card(Card)
    case words(SongWords)

    static func == (one: Self, other: Self) -> Bool { one.id == other.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    private var id: ObjectIdentifier {
      switch self {
      case .card(let card): ObjectIdentifier(card)
      case .words(let words): ObjectIdentifier(words)
      }
    }

    @MainActor
    fileprivate func close() {
      switch self {
      case .card(let card): card.close()
      case .words(let words): words.close()
      }
    }
  }

  /// What's in the field.
  @Published var typed = "" {
    didSet { if typed.isEmpty, !oldValue.isEmpty { showNothing() } }
  }
  @Published private(set) var finding = Finding.nothing
  @Published var pages: [Page] = [] {
    didSet { for page in oldValue where !pages.contains(page) { page.close() } }
  }
  @Published var isInSettings = false
  @Published private(set) var said: Phrase?

  let player: Player
  let choices: Choices
  private let tools: Tools
  private var looking: Task<Void, Never>?
  /// The newest listen, still there once it's over or told to stop.
  private(set) var listening: Task<Void, Never>?
  private var saying: Task<Void, Never>?

  init(tools: Tools) {
    self.tools = tools
    choices = tools.choices
    player = Player(tools: tools)
    player.moved = { [weak self] in self?.followShown() }
  }

  // MARK: Finding

  /// Looks for what a text says. One `fromOutside` is a link opened with the app, which does with it what was chosen.
  func find(_ text: String, fromOutside: Bool = false) {
    let typed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !typed.isEmpty else { return }
    showNothing()
    let isLink = isLink(text: typed)
    let before = self.typed
    // What's handed over with no music in it names no song.
    if fromOutside, !isLink { return cannotFind(typed, .errorInvalidUrl, nil, typedBefore: before) }
    finding = .looking(isLink: isLink)
    looking = Task {
      // A video that isn't music isn't the app's to open elsewhere.
      if fromOutside, let video = await tools.core.otherVideo(text: typed) {
        guard !Task.isCancelled else { return }
        finding = .nothing
        return tools.hands.open(video)
      }
      let found = await tools.core.find(text: typed)
      guard !Task.isCancelled else { return }
      switch found {
      case .item(let item):
        finding = .nothing
        show(item, opens: fromOutside && choices.now.linkOpens == .inService)
      case .songs(let songs):
        finding = .songs(typed: typed, songs)
      case .problem(let failure):
        cannotFind(typed, failure.said, failure.canChange ? .find(typed, fromOutside: fromOutside) : nil, typedBefore: before)
      }
    }
  }

  /// Says why nothing came of a text, which is there to change, or to clear and go back to what plays. What was typed while it was
  /// looked for stays.
  private func cannotFind(_ text: String, _ why: Phrase, _ way: WayOut?, typedBefore: String) {
    if typed == typedBefore { typed = text }
    finding = .problem(why, way)
  }

  /// Does what an address the app was opened with asks for.
  func open(_ address: URL) {
    guard let link = OpenLink.link(in: address) else { return }
    typed = ""
    find(link, fromOutside: true)
  }

  func paste(_ text: String) {
    typed = text
    find(text)
  }

  func openPage(_ address: String) {
    tools.hands.open(address)
  }

  func openSettings() {
    tools.hands.openSettings()
  }

  /// Goes back to the words of what plays, with nothing left in the field.
  func dismiss() {
    typed = ""
    showNothing()
  }

  /// Leaves only the words of what plays.
  func showNothing() {
    looking?.cancel()
    listening?.cancel()
    finding = .nothing
    pages = []
    isInSettings = false
  }

  func leave(by way: WayOut) {
    switch way {
    case .find(let typed, let fromOutside): find(typed, fromOutside: fromOutside)
    case .listen: listen()
    case .openSettings: openSettings()
    }
  }

  // MARK: Cards

  private func show(_ item: Resolved, isHeard: Bool = false, heard: Place? = nil, opens: Bool = false) {
    if case .card(let under) = pages.last { under.stay() }
    pages.append(.card(Card(item: item, isHeard: isHeard, heard: heard, opens: opens, tools: tools)))
  }

  func show(_ song: Song) {
    show(itemOf(song: song))
  }

  /// Shows the song that plays, in place of what's shown.
  func showPlaying() {
    guard let playing = player.playing, playing.isASong else { return }
    var song = playing.songNow
    song.artwork = player.cover
    typed = ""
    showNothing()
    show(song)
  }

  /// Shows the words of a card's song, those already there when it's the player's. A player that hasn't said how long its song is may
  /// yet have another recording, and then the card's own stay.
  func showWords(of card: Card) {
    // To read them is to stay here.
    card.stay()
    let isSure = card.item.song.lengthMs == nil || player.playing?.songNow.lengthMs != nil
    if isPlaying(card), isSure { return showNothing() }
    let words = SongWords(song: card.item.song, tools: tools, following: following(card)) { [weak player] in player?.seek(toMs: $0, in: $1) }
    pages.append(.words(words))
  }

  /// Whether it's a card's song that the player plays. One heard while the player is paused plays on something else.
  private func isPlaying(_ card: Card) -> Bool {
    guard let playing = player.playing, playing.plays(card.item.song) else { return false }
    return !card.isHeard || playing.session.isPlaying
  }

  /// What a card's words follow: the player once it plays their song, and until then where the song was heard. What that plays on
  /// can't be moved from here, nor does it say when the song is over.
  private func following(_ card: Card) -> SongWords.Following? {
    if isPlaying(card) { return player.following }
    guard var place = card.heard else { return nil }
    // A made-up length or place can be the last a number holds.
    let endMs = Int64(clamping: card.item.song.lengthMs ?? UInt64(place.positionMs) + UInt64(Self.longestHeardMs))
    // It can be told to go faster than any number of milliseconds holds.
    let positionMs = Double(place.positionMs) + Double(tools.clock.nowMs - place.atMs) * place.speed
    if positionMs >= Double(endMs) { place = Place(positionMs: endMs, atMs: place.atMs, speed: place.speed, playing: false) }
    return SongWords.Following(place: place, canSeek: false)
  }

  private func followShown() {
    guard case .words(let words) = pages.last, case .card(let card) = pages.dropLast().last else { return }
    // It's as long as the player says, which has the recording that's heard.
    if isPlaying(card) { words.lasts(player.playing?.session.lengthMs) }
    words.follow(following(card))
  }

  func copyLink(of card: Card) {
    guard let link = card.link else { return }
    tools.hands.copy(link)
    say(.linkCopiedToClipboard)
  }

  /// Says something for a moment.
  private func say(_ text: Phrase) {
    said = text
    saying?.cancel()
    saying = Task {
      await tools.clock.sleep(ms: Self.saidForMs)
      if !Task.isCancelled { said = nil }
    }
  }

  // MARK: Listening

  /// Names the song the microphone hears, or stops when it's listening.
  func listen() {
    let wasListening = finding == .listening
    typed = ""
    showNothing()
    if wasListening { return }
    finding = .listening
    listening = Task {
      let named = await name()
      guard !Task.isCancelled else { return }
      switch named {
      case .song(let song, let place):
        finding = .nothing
        show(itemOf(song: song), isHeard: true, heard: place)
      case .none(let why, let way):
        finding = .problem(why, way)
      }
    }
  }

  private enum Named {
    case song(Song, at: Place?)
    case none(Phrase, WayOut)
  }

  /// The song the microphone hears, or why there's none. Once it's told to stop, what was heard goes nowhere.
  private func name() async -> Named {
    let listening = tools.core.listening()
    return await withTaskCancellationHandler {
      await name(by: listening)
    } onCancel: {
      listening.stop()
    }
  }

  /// It's asked about along the way, as a song named before the end needs no more of the microphone.
  private func name(by listening: Listening) async -> Named {
    var heard = Data()
    var startedMs: Int64 = 0
    var naming: Naming?
    do {
      for try await sound in tools.microphone.listen(seconds: secondsToHear()) {
        if heard.isEmpty { startedMs = tools.clock.nowMs - Recording.lastsMs(sound) }
        heard = sound
        naming = await listening.hear(sound: sound, isOver: false)
        if naming != nil { break }
      }
    } catch Microphone.Trouble.refused {
      return .none(.errorMicrophone, .openSettings)
    } catch {
      return .none(.errorRecognitionUnavailable, .listen)
    }
    // The microphone is closed by now, however long the rest takes.
    if naming == nil { naming = await listening.hear(sound: heard, isOver: true) }
    return await named(naming, startedMs: startedMs)
  }

  private func named(_ naming: Naming?, startedMs: Int64) async -> Named {
    switch naming {
    case .named(let heard):
      var song = heard.song
      song.artwork = await tools.core.cover(song: song)
      let place = heard.offsetMs.map { Place(positionMs: Int64($0), atMs: startedMs, speed: Double(heard.speed), playing: true) }
      return .song(song, at: place)
    case .nothing, nil: return .none(.errorNoMatch, .listen)
    case .offline: return .none(.errorNetwork, .listen)
    case .unavailable: return .none(.errorRecognitionUnavailable, .listen)
    }
  }

  // MARK: Choosing

  /// Changes what's chosen, and what's shown by it.
  func choose(_ change: (inout Settings) -> Void) {
    let service = choices.now.service
    choices.change(change)
    player.words?.readAsChosen()
    for page in pages {
      switch page {
      case .card(let card): if choices.now.service != service { card.move(to: choices.now.service) }
      case .words(let words): words.readAsChosen()
      }
    }
  }
}

extension Failure {
  var said: Phrase {
    switch self {
    case .invalidUrl: .errorInvalidUrl
    case .notFound: .errorNotFound
    case .rateLimited: .errorRateLimited
    case .serviceUnavailable: .errorServiceUnavailable
    case .network: .errorNetwork
    case .metadataUnavailable: .errorMetadataUnavailable
    }
  }

  /// Whether asking again may get another answer.
  var canChange: Bool { self != .invalidUrl && self != .notFound }
}
