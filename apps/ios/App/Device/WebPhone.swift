import Foundation

/// The phone, as the core asks the web with it.
final class WebPhone: Phone {
  private let session: URLSession

  /// An address that hasn't answered whole after its `patience`, in seconds, won't.
  init(version: String, configuration: URLSessionConfiguration = .ephemeral, patience: TimeInterval = 20) {
    // No answer is told of another.
    configuration.httpCookieAcceptPolicy = .never
    configuration.httpShouldSetCookies = false
    configuration.urlCache = nil
    configuration.timeoutIntervalForResource = patience
    configuration.httpAdditionalHeaders = ["User-Agent": "Crosstune/\(version) (https://github.com/astrovm/crosstune)"]
    session = URLSession(configuration: configuration)
  }

  func send(request: WebRequest) async throws -> WebAnswer {
    guard let url = URL(string: request.url) else { throw WebError.Unreachable }
    var asked = URLRequest(url: url)
    if let body = request.body {
      asked.httpMethod = "POST"
      asked.httpBody = Data(body.utf8)
    }
    for header in request.headers { asked.addValue(header.value, forHTTPHeaderField: header.name) }
    do {
      let (bytes, answer) = try await session.bytes(for: asked, delegate: request.follows ? nil : Stay())
      guard let answer = answer as? HTTPURLResponse, let found = answer.url else { throw WebError.Unreachable }
      var body: [UInt8] = []
      for try await byte in bytes {
        body.append(byte)
        guard body.count <= request.maxBytes else { throw WebError.Unreachable }
      }
      let headers = answer.allHeaderFields.map { Header(name: "\($0.key)", value: "\($0.value)") }
      return WebAnswer(
        status: UInt16(clamping: answer.statusCode), url: found.absoluteString, headers: headers,
        body: Self.text(Data(body), encoding: answer.textEncodingName))
    } catch {
      throw WebError.Unreachable
    }
  }

  /// A page's text by the encoding it says it's in, or else as UTF-8, whatever of it can be read.
  private static func text(_ body: Data, encoding name: String?) -> String {
    let encoding = name.map { CFStringConvertIANACharSetNameToEncoding($0 as CFString) } ?? CFStringBuiltInEncodings.UTF8.rawValue
    let said = String(data: body, encoding: String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(encoding)))
    return said ?? String(decoding: body, as: UTF8.self)
  }

  func sleep(ms: UInt64) async {
    try? await Task.sleep(for: .milliseconds(ms))
  }

  func languageOf(text: String) -> Told? {
    Told(ofLanguageIn: text)
  }
}

/// Takes a redirect as the answer, rather than going where it leads.
private final class Stay: NSObject, URLSessionTaskDelegate {
  func urlSession(
    _ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest
  ) async -> URLRequest? {
    nil
  }
}
