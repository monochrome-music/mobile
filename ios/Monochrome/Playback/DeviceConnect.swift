import Foundation
import MonochromeCore
import Observation
import UIKit

@MainActor
@Observable
final class DeviceConnect {
    private(set) var status = DeviceConnect.empty
    private(set) var casting: CastStatus?
    private(set) var enabled: Bool
    private(set) var name: String
    let deviceId: String
    let kind: String
    let finder = CastFinder()

    @ObservationIgnored private var account = DeviceConnect.empty
    @ObservationIgnored private let cast: Cast?
    @ObservationIgnored private let library: LibraryStore
    @ObservationIgnored private var resumeHere = false
    @ObservationIgnored private var wasPlaying = false
    @ObservationIgnored private var replaced: String?
    @ObservationIgnored private let connect: Connect?
    @ObservationIgnored private let player: PlayerEngine
    @ObservationIgnored private let router: Router
    @ObservationIgnored private var applying = false
    @ObservationIgnored private var heartbeat: Task<Void, Never>?

    private static let empty = ConnectStatus(connected: false, devices: [], active: nil, activeName: nil, remote: nil, remoteAtMs: 0)
    private static let idKey = "connect_device_id"
    private static let nameKey = "connect_device_name"
    private static let enabledKey = "connect_enabled"

    init(data: MonoData, library: LibraryStore, player: PlayerEngine, router: Router) {
        let d = UserDefaults.standard
        let pad = UIDevice.current.userInterfaceIdiom == .pad
        kind = pad ? "tablet" : "phone"
        if let id = d.string(forKey: Self.idKey) {
            deviceId = id
        } else {
            deviceId = "ios_" + UUID().uuidString.lowercased()
            d.set(deviceId, forKey: Self.idKey)
        }
        name = d.string(forKey: Self.nameKey) ?? (pad ? "iPad" : "iPhone")
        enabled = d.object(forKey: Self.enabledKey) as? Bool ?? true
        connect = (data as? CoreData)?.core.connect()
        cast = (data as? CoreData)?.core.cast()
        self.library = library
        self.player = player
        self.router = router
        connect?.setListener(listener: ConnectBridge(self))
        cast?.setListener(listener: CastBridge(self))
        player.caster = self
        player.connectEvent = { [weak self] in self?.local(claim: $0) }
        player.connectRoute = { [weak self] in self?.route($0) ?? false }
        if enabled { start() }
    }

    var remote: ConnectPlayback? { enabled || casting != nil ? status.remote : nil }
    var remoteTrack: Track? { remote?.track.map(Track.init) }
    var available: Bool { connect != nil }

    func setEnabled(_ on: Bool) {
        enabled = on
        UserDefaults.standard.set(on, forKey: Self.enabledKey)
        if on {
            start()
        } else {
            connect?.stop()
            heartbeat?.cancel()
            heartbeat = nil
            account = Self.empty
            refresh()
        }
    }

    func setName(_ value: String) {
        let n = String(value.trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
        guard !n.isEmpty, n != name else { return }
        name = n
        UserDefaults.standard.set(n, forKey: Self.nameKey)
        connect?.rename(name: n)
    }

    func reconnect() {
        if enabled { connect?.reconnect() }
        if casting != nil { cast?.refresh() }
    }

    func transfer(to id: String) {
        if let c = casting {
            if id == deviceId { return stopCast(playHere: true) }
            let p = Self.now(c)
            report(p, claim: false)
            connect?.transfer(to: id, current: p)
            return leaveCast()
        }
        connect?.transfer(to: id, current: player.active ? snapshot() : nil)
    }

    func playHere() { transfer(to: deviceId) }

    func remotePosition(_ r: ConnectPlayback, at date: Date = .now) -> Double {
        let waiting = casting.map { $0.connecting || $0.buffering } ?? false
        let elapsed = r.playing && !waiting ? max(0, date.timeIntervalSince1970 * 1000 - Double(status.remoteAtMs)) / 1000 : 0
        return min(r.position + elapsed, max(r.duration, 0))
    }

    private func start() {
        connect?.start(deviceId: deviceId, name: name, kind: kind)
        heartbeat?.cancel()
        heartbeat = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(10))
                guard let self, !Task.isCancelled else { return }
                if self.casting == nil, self.player.playWhenReady, !self.applying { self.connect?.report(playback: self.snapshot(), claim: false) }
            }
        }
    }

    private func snapshot() -> ConnectPlayback {
        let tracks = player.items.map(\.track)
        let i = player.index
        let rep: Int32 = switch player.repeatMode {
        case .off: 0
        case .all: 1
        case .one: 2
        }
        return ConnectPlayback(
            track: tracks.indices.contains(i) ? MonochromeCore.Track(tracks[i]) : nil,
            queue: tracks.map(MonochromeCore.Track.init),
            index: UInt32(max(0, i)),
            position: player.positionMs() / 1000,
            duration: Double(player.durationMs) / 1000,
            playing: player.playWhenReady,
            volume: player.connectVolume,
            shuffle: player.shuffle,
            repeat: rep
        )
    }

    private func local(claim: Bool) {
        guard enabled, !applying, casting == nil, let c = connect, player.active else { return }
        c.report(playback: snapshot(), claim: claim && !c.isActive())
    }

    private func report(_ p: ConnectPlayback, claim: Bool) {
        if enabled { connect?.report(playback: p, claim: claim) }
    }

    private func route(_ action: String) -> Bool {
        if casting != nil {
            castCommand(action)
            return true
        }
        guard enabled, !applying, status.remote != nil, let c = connect else { return false }
        c.command(action: action, value: nil)
        return true
    }

    private func quietly(_ body: () -> Void) {
        applying = true
        body()
        applying = false
    }

    private func load(_ p: ConnectPlayback, play: Bool) {
        var tracks = p.queue.map(Track.init)
        var index = Int(p.index)
        if tracks.isEmpty, let t = p.track { tracks = [Track(t)]; index = 0 }
        guard !tracks.isEmpty else { return }
        let mode: RepeatMode = switch p.repeat {
        case 1: .all
        case 2: .one
        default: .off
        }
        player.load(tracks, at: index, ms: p.position * 1000, play: play, shuffle: p.shuffle, repeat: mode)
    }

    fileprivate func onStatus(_ s: ConnectStatus) {
        guard enabled else { return }
        account = s
        refresh()
    }

    fileprivate func onTakeover(_ p: ConnectPlayback, play: Bool) {
        guard enabled else { return }
        leaveCast()
        quietly {
            player.connectVolume = min(max(p.volume, 0), 1)
            if p.track?.id == player.currentTrack?.id, player.active {
                player.seek(to: p.position * 1000)
                if play { player.resume() } else { player.pause() }
            } else {
                load(p, play: play)
            }
        }
        connect?.report(playback: snapshot(), claim: false)
    }

    fileprivate func onRelease(_ by: String?) {
        guard enabled else { return }
        leaveCast()
        quietly { player.pause() }
        if let by { router.showToast(String(localized: "Playing on \(by)")) }
    }

    fileprivate func onCommand(_ action: String, _ value: Double?) {
        guard enabled else { return }
        if casting != nil { return castCommand(action, value) }
        quietly {
            switch action {
            case "play": player.resume()
            case "pause": player.pause()
            case "toggle": player.toggle()
            case "next": player.next()
            case "previous": player.previous()
            case "seek": if let v = value { player.seek(to: v * 1000) }
            case "volume": if let v = value { player.connectVolume = min(max(v, 0), 1) }
            default: break
            }
        }
        connect?.report(playback: snapshot(), claim: false)
    }
}

extension DeviceConnect {
    func castTo(_ device: CastDevice) {
        guard let cast, casting?.device.id != device.id else { return }
        let playback: ConnectPlayback? = if let c = casting {
            Self.now(c)
        } else if enabled, let r = account.remote, r.track != nil {
            Self.at(r, account.remoteAtMs)
        } else {
            player.active ? snapshot() : nil
        }
        guard let playback, playback.track != nil else {
            return router.showToast(String(localized: "Play a song first, then pick a device"))
        }
        wasPlaying = casting == nil && player.playWhenReady
        resumeHere = false
        replaced = nil
        quietly { player.enterCast() }
        let first = CastStatus(device: device, connecting: true, buffering: true, playback: playback, session: "", atMs: Self.clock)
        casting = first
        refresh()
        player.mirror(first)
        cast.start(device: device, playback: playback, quality: library.state.quality.rawValue)
        report(playback, claim: connect?.isActive() != true)
    }

    func castCommand(_ action: String, _ value: Double? = nil) {
        cast?.command(action: action, value: value)
    }

    func loadCast() {
        replaced = casting?.session
        cast?.load(playback: snapshot(), quality: library.state.quality.rawValue)
    }

    func enqueue(_ track: Track, next: Bool) {
        cast?.enqueue(tracks: [MonochromeCore.Track(track)], next: next)
    }

    func moveItem(from: Int, to: Int) {
        cast?.moveItem(from: UInt32(from), to: UInt32(to))
    }

    private func stopCast(playHere: Bool) {
        resumeHere = playHere
        cast?.stop()
    }

    private func leaveCast() {
        guard let c = casting else { return }
        clearCast(Self.now(c), play: false)
        cast?.stop()
    }

    private func clearCast(_ p: ConnectPlayback, play: Bool) {
        casting = nil
        resumeHere = false
        replaced = nil
        refresh()
        quietly { player.leaveCast(at: p.position * 1000, play: play) }
    }

    private func refresh() {
        guard let c = casting else { return status = account }
        status = ConnectStatus(
            connected: account.connected,
            devices: account.devices.map {
                var d = $0
                d.active = false
                return d
            },
            active: c.device.id,
            activeName: c.device.name,
            remote: c.playback,
            remoteAtMs: c.atMs
        )
    }

    fileprivate func onCast(_ s: CastStatus) {
        guard let before = casting, before.device.id == s.device.id else { return }
        if let replaced, replaced == s.session, !replaced.isEmpty { return }
        let chosen = replaced != nil
        replaced = nil
        if !chosen, !before.session.isEmpty, before.session != s.session, Self.finished(before), player.audio.sleep.consumeTrackEnd() {
            castCommand("pause")
        }
        casting = s
        refresh()
        player.mirror(s)
        let p = s.playback
        ScrobbleHook.shared.playback(p.track, session: s.session, playing: p.playing && !s.buffering && !s.connecting)
        report(p, claim: false)
    }

    fileprivate func onCastEnd(_ s: CastStatus, _ reason: CastEnd) {
        guard casting?.device.id == s.device.id else { return }
        player.mirror(s)
        clearCast(s.playback, play: resumeHere || (reason == .unreachable && wasPlaying))
        if player.active { report(snapshot(), claim: false) }
        switch reason {
        case .unreachable: router.showToast(String(localized: "Couldn't connect to \(s.device.name)"))
        case .lost: router.showToast(String(localized: "Lost the connection to \(s.device.name)"))
        case .failed: router.showToast(String(localized: "\(s.device.name) couldn't play this"))
        case .stopped, .closed: break
        }
    }

    private static var clock: Int64 { Int64(Date.now.timeIntervalSince1970 * 1000) }

    private static func at(_ p: ConnectPlayback, _ ms: Int64) -> ConnectPlayback {
        guard p.playing else { return p }
        var p = p
        p.position += Double(max(0, clock - ms)) / 1000
        if p.duration > 0 { p.position = min(p.position, p.duration) }
        return p
    }

    private static func now(_ c: CastStatus) -> ConnectPlayback {
        c.connecting || c.buffering ? c.playback : at(c.playback, c.atMs)
    }

    private static func finished(_ c: CastStatus) -> Bool {
        let p = now(c)
        return p.duration <= 0 || p.duration - p.position < 5
    }
}

private final class CastBridge: CastListener, @unchecked Sendable {
    private weak var owner: DeviceConnect?

    init(_ owner: DeviceConnect) { self.owner = owner }

    func onStatus(status: CastStatus) {
        DispatchQueue.main.async { [weak owner] in MainActor.assumeIsolated { owner?.onCast(status) } }
    }

    func onEnd(status: CastStatus, reason: CastEnd) {
        DispatchQueue.main.async { [weak owner] in MainActor.assumeIsolated { owner?.onCastEnd(status, reason) } }
    }
}

private final class ConnectBridge: ConnectListener, @unchecked Sendable {
    private weak var owner: DeviceConnect?

    init(_ owner: DeviceConnect) { self.owner = owner }

    func onStatus(status: ConnectStatus) {
        Task { @MainActor [weak owner] in owner?.onStatus(status) }
    }

    func onTakeover(playback: ConnectPlayback, play: Bool) {
        Task { @MainActor [weak owner] in owner?.onTakeover(playback, play: play) }
    }

    func onRelease(byName: String?) {
        Task { @MainActor [weak owner] in owner?.onRelease(byName) }
    }

    func onCommand(action: String, value: Double?) {
        Task { @MainActor [weak owner] in owner?.onCommand(action, value) }
    }
}
