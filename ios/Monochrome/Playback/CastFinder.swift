import Foundation
import MonochromeCore
import Network
import Observation

@MainActor
@Observable
final class CastFinder {
    private(set) var devices: [CastDevice] = []
    private(set) var denied = false

    @ObservationIgnored private var found: [NWEndpoint: CastDevice] = [:]
    @ObservationIgnored private var seen: Set<NWEndpoint> = []
    @ObservationIgnored private var resolving: [NWEndpoint: Task<Void, Never>] = [:]
    @ObservationIgnored private var browser: NWBrowser?
    @ObservationIgnored private var prune: Task<Void, Never>?
    @ObservationIgnored private var users = 0

    func start() {
        users += 1
        search()
    }

    func stop() {
        users = max(0, users - 1)
        if users == 0 { end() }
    }

    private func end() {
        browser?.cancel()
        browser = nil
        prune?.cancel()
        resolving.values.forEach { $0.cancel() }
        resolving.removeAll()
        seen.removeAll()
    }

    private func search() {
        guard users > 0, browser == nil else { return }
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: "_googlecast._tcp", domain: nil), using: .tcp)
        browser = b
        b.stateUpdateHandler = { [weak self, weak b] state in
            MainActor.assumeIsolated {
                guard let self, let b, self.browser === b else { return }
                self.changed(state)
            }
        }
        b.browseResultsChangedHandler = { [weak self, weak b] results, _ in
            MainActor.assumeIsolated {
                guard let self, let b, self.browser === b else { return }
                self.update(results)
            }
        }
        b.start(queue: .main)
        prune = Task { [weak self] in
            try? await Task.sleep(for: .seconds(5))
            guard let self, !Task.isCancelled else { return }
            self.found = self.found.filter { self.seen.contains($0.key) }
            self.publish()
        }
    }

    private func changed(_ state: NWBrowser.State) {
        switch state {
        case .ready: denied = false
        case .waiting(.dns(let code)): denied = Int(code) == kDNSServiceErr_PolicyDenied
        case .failed:
            end()
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(2))
                self?.search()
            }
        default: break
        }
    }

    private func update(_ results: Set<NWBrowser.Result>) {
        let now = Set(results.map(\.endpoint))
        for gone in seen.subtracting(now) {
            resolving.removeValue(forKey: gone)?.cancel()
            found[gone] = nil
        }
        for r in results where !seen.contains(r.endpoint) {
            guard case .service(let service, _, _, _) = r.endpoint else { continue }
            var txt: NWTXTRecord?
            if case .bonjour(let t) = r.metadata { txt = t }
            let name = txt?.text("fn") ?? txt?.text("md") ?? service
            let id = "cast_" + (txt?.text("id") ?? service)
            let video = (txt?.text("ca").flatMap(Int.init) ?? 0) & 1 != 0
            resolving[r.endpoint] = Task { [weak self] in
                var address: (host: String, port: UInt16)?
                for _ in 0..<3 where address == nil && !Task.isCancelled {
                    address = await Resolver.address(r.endpoint, v4: true)
                    if address == nil, !Task.isCancelled { address = await Resolver.address(r.endpoint, v4: false) }
                }
                guard let self, !Task.isCancelled else { return }
                self.resolving[r.endpoint] = nil
                guard let address else { return }
                self.found[r.endpoint] = CastDevice(id: id, name: name, kind: video ? "tv" : "speaker", host: address.host, port: address.port)
                self.publish()
            }
        }
        seen = now
        publish()
    }

    private func publish() {
        var ids = Set<String>()
        let list = found.values
            .sorted { ($0.name.lowercased(), $0.id, $0.host) < ($1.name.lowercased(), $1.id, $1.host) }
            .filter { ids.insert($0.id).inserted }
        if list != devices { devices = list }
    }
}

private extension NWTXTRecord {
    func text(_ key: String) -> String? {
        self[key].flatMap { $0.isEmpty ? nil : $0 }
    }
}

@MainActor
private final class Resolver {
    private let connection: NWConnection
    private var waiter: CheckedContinuation<(host: String, port: UInt16)?, Never>?

    private init(_ endpoint: NWEndpoint, v4: Bool) {
        let p = NWParameters.tcp
        if v4, let ip = p.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options { ip.version = .v4 }
        connection = NWConnection(to: endpoint, using: p)
    }

    static func address(_ endpoint: NWEndpoint, v4: Bool) async -> (host: String, port: UInt16)? {
        let r = Resolver(endpoint, v4: v4)
        let timeout = Task {
            try? await Task.sleep(for: .seconds(4))
            if !Task.isCancelled { r.finish(nil) }
        }
        defer { timeout.cancel() }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { r.run($0) }
        } onCancel: {
            Task { @MainActor in r.finish(nil) }
        }
    }

    private func run(_ c: CheckedContinuation<(host: String, port: UInt16)?, Never>) {
        waiter = c
        connection.stateUpdateHandler = { [weak self] state in
            MainActor.assumeIsolated {
                switch state {
                case .ready: self?.finish(self?.remote)
                case .waiting, .failed, .cancelled: self?.finish(nil)
                default: break
                }
            }
        }
        connection.start(queue: .main)
    }

    private var remote: (host: String, port: UInt16)? {
        guard case .hostPort(let host, let port) = connection.currentPath?.remoteEndpoint else { return nil }
        switch host {
        case .ipv4(let a): return (a.rawValue.map(String.init).joined(separator: "."), port.rawValue)
        case .ipv6(let a): return ("\(a)", port.rawValue)
        case .name(let n, _): return (n, port.rawValue)
        @unknown default: return nil
        }
    }

    private func finish(_ value: (host: String, port: UInt16)?) {
        connection.stateUpdateHandler = nil
        connection.cancel()
        waiter?.resume(returning: value)
        waiter = nil
    }
}
