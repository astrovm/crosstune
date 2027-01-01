import Foundation
import os

@testable import CrosstuneApp

extension Web {
  /// The app's web, with made-up answers in place of what's asked.
  static func madeUp(patience: TimeInterval = 20) -> Web {
    let configuration = URLSessionConfiguration.ephemeral
    configuration.protocolClasses = [MadeUpWeb.self]
    return Web(version: "1.2", configuration: configuration, patience: patience)
  }
}

/// A web of known answers. An address it doesn't have can't be reached.
final class MadeUpWeb: URLProtocol {
  struct Answer {
    var status = 200
    var headers: [String: String] = [:]
    var body = Data()
    var leadsTo: String?
    var ends = true
  }

  private struct Known {
    var answers: [String: Answer] = [:]
    var asked: [URLRequest] = []
    var posted: String?
    var stopped: Set<String> = []
  }

  private static let web = OSAllocatedUnfairLock(initialState: Known())

  static func answer(_ answers: [String: Answer]) { web.withLock { $0 = Known(answers: answers) } }
  static var asked: [URLRequest] { web.withLock { $0.asked } }
  static var posted: String? { web.withLock { $0.posted } }
  /// The addresses whose answer is waited for no longer, whole or not.
  static var stopped: Set<String> { web.withLock { $0.stopped } }

  override class func canInit(with request: URLRequest) -> Bool { ["http", "https"].contains(request.url?.scheme) }
  override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
  override func stopLoading() {
    let address = request.url?.absoluteString ?? ""
    Self.web.withLock { _ = $0.stopped.insert(address) }
  }

  override func startLoading() {
    let request = request
    let posted = request.httpBodyStream.map(Self.read)
    let answer = Self.web.withLock { web in
      web.asked.append(request)
      web.posted = posted
      return web.answers[request.url?.absoluteString ?? ""]
    }
    guard let answer, let url = request.url,
      let response = HTTPURLResponse(
        url: url, statusCode: answer.status, httpVersion: "HTTP/1.1",
        headerFields: answer.leadsTo.map { ["Location": $0] } ?? answer.headers)
    else {
      client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
      return
    }
    if let there = answer.leadsTo.flatMap(URL.init) {
      client?.urlProtocol(self, wasRedirectedTo: URLRequest(url: there), redirectResponse: response)
    }
    client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
    client?.urlProtocol(self, didLoad: answer.body)
    if answer.ends { client?.urlProtocolDidFinishLoading(self) }
  }

  private static func read(_ stream: InputStream) -> String {
    stream.open()
    defer { stream.close() }
    var bytes = [UInt8](repeating: 0, count: 100)
    let count = stream.read(&bytes, maxLength: bytes.count)
    return String(decoding: bytes.prefix(max(count, 0)), as: UTF8.self)
  }
}
