import MapLibre
import Shared

/// MapLibre loads squares by itself. Here they follow the rule of the driver too, and stand in the list of what was sent
final class MapGate: URLProtocol {
    private static var installed = false
    private static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil
        c.httpCookieStorage = nil
        c.httpMaximumConnectionsPerHost = 20
        return URLSession(configuration: c)
    }()
    private var loads: URLSessionTask?, thread: Thread?, mode = RunLoop.Mode.default
    private var answer: (data: Data?, response: URLResponse?, error: Error?)

    static func install() {
        guard !installed else { return }
        installed = true
        let net = URLSessionConfiguration.ephemeral
        net.protocolClasses = [MapGate.self]
        MLNNetworkConfiguration.sharedManager.sessionConfiguration = net
        MLNOfflineStorage.shared.setMaximumAmbientCacheSize(500 << 20) { _ in } // what was seen once stays
    }

    override class func canInit(with ask: URLRequest) -> Bool { true }
    override class func canonicalRequest(for ask: URLRequest) -> URLRequest { ask }

    override func startLoading() {
        guard Internet.shared.allowsMap, let url = request.url else { client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet)); return }
        thread = Thread.current
        mode = RunLoop.current.currentMode ?? .default
        Internet.shared.note(to: url.host ?? "", why: "Map squares on the screen", what: Internet.shared.place(path: url.path))
        var ask = request
        ask.setValue(Internet.shared.AGENT, forHTTPHeaderField: "User-Agent")
        loads = Self.session.dataTask(with: ask) { [weak self] in
            guard let self, let thread = self.thread else { return }
            self.answer = ($0, $1, $2)
            self.perform(#selector(Self.finish), on: thread, with: nil, waitUntilDone: false, modes: [self.mode.rawValue])
        }
        loads?.resume()
    }

    override func stopLoading() { loads?.cancel() }

    @objc private func finish() {
        if let error = answer.error { client?.urlProtocol(self, didFailWithError: error); return }
        if let r = answer.response { client?.urlProtocol(self, didReceive: r, cacheStoragePolicy: .notAllowed) }
        if let d = answer.data { client?.urlProtocol(self, didLoad: d) }
        client?.urlProtocolDidFinishLoading(self)
    }
}
