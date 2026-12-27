import Foundation

/// The web, as all of the app asks it. It keeps nothing, so no answer is told of another, and each has only so long and so much.
final class Web: Sendable {
  let session: URLSession

  /// An address that hasn't answered whole after its `patience`, in seconds, won't.
  init(version: String, configuration: URLSessionConfiguration = .ephemeral, patience: TimeInterval = 20) {
    configuration.httpCookieAcceptPolicy = .never
    configuration.httpShouldSetCookies = false
    configuration.urlCache = nil
    configuration.timeoutIntervalForResource = patience
    configuration.httpAdditionalHeaders = [
      "User-Agent": "Crosstune/\(version) (https://github.com/astrovm/crosstune)",
      // iOS asks for pages in the phone's own language, and what they say is read in English.
      "Accept-Language": "en",
    ]
    session = URLSession(configuration: configuration)
  }

  /// The whole answer to `request`, or an error as soon as it's longer than `most` bytes. It may lead to an address that
  /// `follows` allows. To any other, that it leads there is the answer.
  func answer(
    to request: URLRequest, most: UInt64 = mostBytes(), follows: @escaping @Sendable (URL) -> Bool
  ) async throws -> (HTTPURLResponse, Data) {
    let (bytes, answer) = try await session.bytes(for: request, delegate: Leads(follows: follows))
    // iOS 26 leaves what nobody reads any more by itself, but nothing says that others do.
    defer { bytes.task.cancel() }
    guard let answer = answer as? HTTPURLResponse else { throw URLError(.badServerResponse) }
    var body: [UInt8] = []
    for try await byte in bytes {
      guard body.count < most else { throw URLError(.dataLengthExceedsMaximum) }
      body.append(byte)
    }
    return (answer, Data(body))
  }

  /// A picture's bytes. Its address comes from a page, so it could be anything: only "https" ones are asked, on the way too.
  func picture(at address: URL) async throws -> Data {
    let isSafe = { @Sendable (address: URL) in address.scheme?.lowercased() == "https" }
    guard isSafe(address) else { throw URLError(.unsupportedURL) }
    let (answer, picture) = try await self.answer(to: URLRequest(url: address), follows: isSafe)
    guard answer.statusCode == 200 else { throw URLError(.badServerResponse) }
    return picture
  }
}

/// Says where an address may lead.
private final class Leads: NSObject, URLSessionTaskDelegate {
  private let follows: @Sendable (URL) -> Bool

  init(follows: @escaping @Sendable (URL) -> Bool) { self.follows = follows }

  func urlSession(
    _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
  ) async -> URLRequest? {
    request.url.map(follows) == true ? request : nil
  }
}
