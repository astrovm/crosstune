import Combine
import Foundation

/// An item, and its place in a service.
@MainActor
final class Card: ObservableObject {
  let item: Resolved
  /// Whether it was named by its sound.
  let isHeard: Bool
  /// Where the song was then, when that's known.
  let heard: Place?
  /// The one it's opened in, none until one is chosen.
  @Published private(set) var service: Service?
  /// Its address there, none while it's looked for.
  @Published private(set) var opening: Opening?
  /// Whether it opens as soon as it's found.
  @Published private(set) var opens: Bool

  private let tools: Tools
  private var looking: Task<Void, Never>?

  init(item: Resolved, isHeard: Bool = false, heard: Place? = nil, opens: Bool, tools: Tools) {
    self.item = item
    self.isHeard = isHeard
    self.heard = heard
    self.opens = opens
    self.tools = tools
    service = tools.choices.now.service
    look()
  }

  var isMissing: Bool { opening?.isMissing == true }

  /// The service it's from.
  var source: Service? { item.link?.service }

  /// The address to copy: its own until a service is chosen, and then the one there, none while it's looked for.
  var link: String? {
    guard service != nil else { return item.url.isEmpty ? nil : item.url }
    return opening.map { sharedAddressOf(item: item, opening: $0, missing: missing) }
  }

  /// What was chosen for one the service doesn't have.
  private var missing: Missing {
    switch tools.choices.now.notFound {
    case .ask: .ask
    case .original: .original
    case .search: .search
    }
  }

  /// Looks for it in its service, unless that's known.
  private func look() {
    looking?.cancel()
    looking = nil
    guard let service else { return }
    let before = opening
    looking = Task {
      let found = await tools.core.opening(service: service, item: item, before: before)
      guard !Task.isCancelled else { return }
      (opening, looking) = (found, nil)
      if opens {
        opens = false
        open()
      }
    }
  }

  /// No longer opens by itself, as something else was picked.
  func stay() {
    opens = false
  }

  /// Ends all it waits for, once nobody sees it any more.
  func close() {
    looking?.cancel()
  }

  /// Another service was chosen for everything.
  func move(to service: Service?) {
    (self.service, opening) = (service, nil)
    look()
  }

  /// Opens it in a service, as soon as it's found there.
  func open(in service: Service) {
    // One that's looked for there already goes on, as another look would start over.
    let isLookedFor = self.service == service && looking != nil
    if self.service != service { (self.service, opening) = (service, nil) }
    if let opening, !opening.isUnsure { return open() }
    opens = true
    if !isLookedFor { look() }
  }

  /// Opens it where it was found, or does what was chosen for one that isn't there: the core tells what that is.
  private func open() {
    if let opening, let address = addressOf(item: item, opening: opening, missing: missing) { tools.hands.open(address) }
  }

  func openSearch() {
    if let opening { tools.hands.open(opening.url) }
  }

  func openOriginal() {
    if let original = item.link?.url { tools.hands.open(original) }
  }
}
