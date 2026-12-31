import AVFoundation
import MediaPlayer
import MonochromeCore
import Observation
import QuartzCore
import UIKit

enum QueueSource: String, Codable, Sendable { case context, queue, auto }
enum RepeatMode: String, Codable, Sendable { case off, all, one }

struct QueueItem: Identifiable, Equatable, Sendable {
    let id = UUID()
    var track: Track
    var source: QueueSource
    var from: String?
    var seq: Int
}

@MainActor
@Observable
final class PlayerEngine {
    private(set) var items: [QueueItem] = []
    private(set) var index = 0
    private(set) var playWhenReady = false
    private(set) var isPlaying = false
    private(set) var buffering = false
    private(set) var shuffle = false
    private(set) var repeatMode: RepeatMode = .off
    private(set) var durationMs: Int64 = 0
    private(set) var bufferedMs: Int64 = 0
    private(set) var error: String?
    private(set) var radio: RadioState?
    private(set) var radioLoading = false
    private(set) var stream: StreamInfo?
    private(set) var probe: AudioProbe?
    private(set) var ended = false
    private var anchorMs: Double = 0
    private var anchorTime: CFTimeInterval = CACurrentMediaTime()
    private var anchorRate: Double = 0

    @ObservationIgnored private let data: MonoData
    @ObservationIgnored private var heard: (UUID, Bool)?
    @ObservationIgnored private let library: LibraryStore
    @ObservationIgnored private let downloads: DownloadStore
    @ObservationIgnored private var player = AVQueuePlayer()
    @ObservationIgnored private var loaded: [UUID: AVPlayerItem] = [:]
    @ObservationIgnored private var observations: [NSKeyValueObservation] = []
    @ObservationIgnored private var itemObservations: [UUID: [NSKeyValueObservation]] = [:]
    @ObservationIgnored private var loaders: [UUID: CoreAssetLoader] = [:]
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var prepareTask: Task<Void, Never>?
    @ObservationIgnored private var pending: UUID?
    @ObservationIgnored private var preloadTask: Task<Void, Never>?
    @ObservationIgnored private var autoTask: Task<Void, Never>?
    @ObservationIgnored private var autoFailedFor: String?
    @ObservationIgnored private var streams: [String: StreamInfo] = [:]
    @ObservationIgnored private var itemStreams: [UUID: StreamInfo] = [:]
    @ObservationIgnored private var retries: [String: Int] = [:]
    @ObservationIgnored private var reported: Set<String> = []
    @ObservationIgnored private var nextSeq = 1_000_000
    @ObservationIgnored private var nowPlayingArtworkURL: String?
    @ObservationIgnored private var nowPlayingArtwork: MPMediaItemArtwork?
    @ObservationIgnored weak var caster: DeviceConnect?
    @ObservationIgnored private var castAdded: [QueueItem] = []
    @ObservationIgnored var connectEvent: ((Bool) -> Void)?
    @ObservationIgnored var connectRoute: ((String) -> Bool)?
    @ObservationIgnored var partyEvent: (() -> Void)?
    @ObservationIgnored weak var party: PartyStore?
    @ObservationIgnored var connectVolume: Double = 1 { didSet { applyVolume() } }
    @ObservationIgnored private var saveTask: Task<Void, Never>?
    @ObservationIgnored private var savedAt: CFTimeInterval = 0
    let audio = PlaybackAudio()

    init(data: MonoData, library: LibraryStore, downloads: DownloadStore) {
        self.data = data
        self.library = library
        self.downloads = downloads
        player.automaticallyWaitsToMinimizeStalling = true
        player.actionAtItemEnd = .advance
        observe()
        setupAudio()
        RemoteCommands.install(self)
        restoreQueue()
    }

    var current: QueueItem? { items.indices.contains(index) ? items[index] : nil }
    var currentTrack: Track? { current?.track }
    var active: Bool { current != nil }
    var currentFrom: String? { current?.from }
    var currentSource: QueueSource { current?.source ?? .context }
    var hasNext: Bool { nextIndex != nil }
    var hasPrevious: Bool { previousIndex != nil }
    var upcoming: [(offset: Int, item: QueueItem)] {
        items.indices.contains(index + 1) ? (index + 1..<items.count).map { ($0, items[$0]) } : []
    }

    private var nextIndex: Int? {
        unblocked(from: index, step: 1, wrap: repeatMode == .all)
    }

    private var previousIndex: Int? {
        unblocked(from: index, step: -1, wrap: repeatMode == .all && items.count > 1)
    }

    var previousTrack: Track? { previousIndex.map { items[$0].track } }
    var nextTrack: Track? { nextIndex.map { items[$0].track } }

    func positionMs(at time: CFTimeInterval = CACurrentMediaTime()) -> Double {
        let p = anchorMs + (time - anchorTime) * 1000 * anchorRate
        return min(max(0, p), Double(max(durationMs, 1)))
    }

    var following: Bool { party?.following ?? false }
    var blocked: Bool { party?.blocked() ?? false }
    private var speed: Double { following ? 1 : audio.settings.speed }

    private func changed(_ claim: Bool) {
        connectEvent?(claim)
        partyEvent?()
    }

    func followChanged() {
        audioSettingsChanged()
        guard following, let cur = current else { return topUp() }
        finishCrossfade()
        autoTask?.cancel()
        autoTask = nil
        radioLoading = false
        radio = nil
        shuffle = false
        repeatMode = .off
        items = [cur]
        index = 0
        queueChanged()
    }

    private func setAnchor(_ ms: Double, rate: Double) {
        anchorMs = ms
        anchorTime = CACurrentMediaTime()
        anchorRate = rate
    }

    private func seq() -> Int {
        nextSeq += 1
        return nextSeq
    }

    func startRadio(_ seeds: [Track], name: String) {
        if blocked { return }
        let playable = seeds.filter(downloads.canPlay)
        guard let first = playable.first else { return }
        let state = RadioState(name: name, seeds: playable)
        guard !casting, let cur = current, cur.track.id == first.id, error == nil else {
            return play(Array(playable.prefix(5)), from: name, radio: state)
        }
        let queued = upcoming.map(\.item).filter { $0.source == .queue }
        let rest = playable.prefix(5).dropFirst().map { QueueItem(track: $0, source: .context, from: name, seq: seq()) }
        items = [cur] + queued + rest
        index = 0
        shuffle = false
        autoFailedFor = nil
        autoTask?.cancel()
        autoTask = nil
        radioLoading = false
        radio = state
        if !playWhenReady { toggle() }
        queueChanged()
    }

    func play(_ tracks: [Track], start: Int = 0, shuffle: Bool = false, from: String? = nil, radio: RadioState? = nil) {
        if blocked { return }
        let playable = tracks.filter(downloads.canPlay)
        guard !playable.isEmpty else { return }
        let startId = tracks.indices.contains(start) ? tracks[start].id : nil
        let queued = upcoming.map(\.item).filter { $0.source == .queue }
        var list = playable.enumerated().map { QueueItem(track: $0.element, source: .context, from: from, seq: $0.offset) }
        var startIndex = max(0, list.firstIndex { $0.track.id == startId } ?? 0)
        if shuffle {
            startIndex = Int.random(in: list.indices)
            let first = list.remove(at: startIndex)
            list = [first] + list.shuffled()
            startIndex = 0
        }
        list.insert(contentsOf: queued, at: startIndex + 1)
        self.shuffle = shuffle
        items = list
        index = startIndex
        autoFailedFor = nil
        autoTask?.cancel()
        autoTask = nil
        radioLoading = false
        self.radio = radio
        startCurrent(at: 0, play: true)
        topUp()
    }

    func playNext(_ track: Track) {
        if blocked { return }
        guard active else { return play([track]) }
        if casting { return castAdd(track, next: true) }
        items.insert(QueueItem(track: track, source: .queue, from: nil, seq: seq()), at: index + 1)
        queueChanged()
    }

    func addToQueue(_ track: Track) { addToQueue([track]) }

    func addToQueue(_ tracks: [Track]) {
        if blocked { return }
        guard active else { return play(tracks) }
        if casting { return tracks.forEach { castAdd($0, next: false) } }
        var at = index + 1
        while at < items.count, items[at].source == .queue { at += 1 }
        items.insert(contentsOf: tracks.map { QueueItem(track: $0, source: .queue, from: nil, seq: seq()) }, at: at)
        queueChanged()
    }

    func clearQueue() {
        if blocked { return }
        if casting { return castDrop { $0.source == .queue } }
        let cur = current?.id
        items = items.enumerated().filter { $0.offset <= index || $0.element.source != .queue }.map(\.element)
        index = items.firstIndex { $0.id == cur } ?? 0
        queueChanged()
    }

    func setAutoplay(_ on: Bool) {
        library.setAutoplay(on)
        autoFailedFor = nil
        if !on, radio == nil {
            if casting { return castDrop { $0.source == .auto } }
            let cur = current?.id
            items = items.enumerated().filter { $0.offset <= index || $0.element.source != .auto }.map(\.element)
            index = items.firstIndex { $0.id == cur } ?? 0
            queueChanged()
        } else {
            topUp()
        }
    }

    func toggle() {
        if connectRoute?("toggle") == true { return }
        guard active else { return }
        if following {
            if playWhenReady { return pause() }
            if party?.waiting() == true { return }
            return error == nil ? resume() : startCurrent(at: positionMs(), play: true)
        }
        if error != nil {
            error = nil
            startCurrent(at: positionMs(), play: true)
        } else if playWhenReady {
            pause()
        } else {
            if ended { seek(to: 0) }
            resume()
        }
    }

    func resume() {
        guard active else { return }
        if let caster, casting { return caster.castCommand("play") }
        ended = false
        playWhenReady = true
        Audio.activate()
        if player.currentItem != nil {
            player.play()
        } else if pending != nil {
            buffering = true
        } else {
            startCurrent(at: positionMs(), play: true)
        }
        updateNowPlaying()
        changed(true)
    }

    func pause() {
        if let caster, casting { return caster.castCommand("pause") }
        finishCrossfade()
        playWhenReady = false
        player.pause()
        setAnchor(positionMs(), rate: 0)
        updateNowPlaying()
        changed(false)
    }

    func next() {
        if blocked { return }
        if connectRoute?("next") == true { return }
        guard let n = nextIndex else { return }
        jump(to: n)
    }

    func previous() {
        if blocked { return }
        if connectRoute?("previous") == true { return }
        if positionMs() > 3000 || previousIndex == nil { seek(to: 0) } else { jump(to: previousIndex!) }
    }

    func skipNextItem() { if !blocked, let n = nextIndex { jump(to: n) } }
    func skipPreviousItem() { if !blocked, let p = previousIndex { jump(to: p) } }

    func skipTo(_ i: Int) {
        if blocked { return }
        guard items.indices.contains(i) else { return }
        playWhenReady = true
        jump(to: i)
    }

    private func jump(to i: Int) {
        if let caster, casting { return caster.castCommand("jump", Double(i)) }
        index = i
        ended = false
        startCurrent(at: 0, play: playWhenReady)
        topUp()
    }

    func seek(to ms: Double) {
        guard active, !blocked else { return }
        let target = min(max(0, ms), Double(durationMs))
        if let caster, casting {
            setAnchor(target, rate: anchorRate)
            return caster.castCommand("seek", target / 1000)
        }
        finishCrossfade()
        setAnchor(target, rate: anchorRate)
        ended = false
        if let item = current, let info = stream, Self.needsCut(info),
           player.currentItem.map({ target > 0 || offset(of: $0) > 0 }) ?? (pending != nil) {
            reload(item, info, at: target)
            return
        }
        player.seek(to: CMTime(seconds: target / 1000, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in self?.syncTime() }
        }
        updateNowPlaying()
        changed(false)
    }

    func load(_ tracks: [Track], at i: Int, ms: Double, play: Bool, shuffle: Bool, repeat r: RepeatMode) {
        guard !tracks.isEmpty else { return }
        items = tracks.enumerated().map { QueueItem(track: $0.element, source: .context, from: nil, seq: $0.offset) }
        index = min(max(0, i), items.count - 1)
        self.shuffle = shuffle
        repeatMode = r
        autoFailedFor = nil
        autoTask?.cancel()
        autoTask = nil
        radioLoading = false
        radio = nil
        startCurrent(at: ms, play: play)
        topUp()
    }

    func remove(_ i: Int) {
        if blocked { return }
        guard items.indices.contains(i), i != index else { return }
        let cur = current?.id
        items.remove(at: i)
        index = items.firstIndex { $0.id == cur } ?? 0
        if let caster, casting { return caster.castCommand("remove", Double(i)) }
        queueChanged()
    }

    func move(from: Int, to: Int) {
        if blocked { return }
        guard items.indices.contains(from), from != index else { return }
        let cur = current?.id
        let item = items.remove(at: from)
        let at = min(max(index + 1, to), items.count)
        items.insert(item, at: at)
        index = items.firstIndex { $0.id == cur } ?? 0
        if let caster, casting { return caster.moveItem(from: from, to: at) }
        queueChanged()
    }

    func toggleShuffle() {
        if blocked { return }
        if let caster, casting { return caster.castCommand("shuffle") }
        shuffle.toggle()
        guard let cur = current else { return }
        let before = Array(items[..<index])
        let after = Array(items[(index + 1)...])
        let queued = after.filter { $0.source == .queue }
        let auto = after.filter { $0.source == .auto }
        let rest = after.filter { $0.source == .context }
        if shuffle {
            items = before + [cur] + queued + rest.shuffled() + auto
        } else {
            let context = (before + rest).filter { $0.source == .context }.sorted { $0.seq < $1.seq }
            let earlier = context.filter { $0.seq < cur.seq }
            let later = context.filter { $0.seq > cur.seq }
            let oldAuto = before.filter { $0.source != .context }
            items = oldAuto + earlier + [cur] + queued + later + auto
        }
        index = items.firstIndex { $0.id == cur.id } ?? 0
        queueChanged()
    }

    func cycleRepeat() {
        if blocked { return }
        if let caster, casting { return caster.castCommand("repeat") }
        repeatMode = switch repeatMode {
        case .off: .all
        case .all: .one
        case .one: .off
        }
        queueChanged()
        topUp()
    }

    func setQuality(_ q: StreamQuality) {
        library.setQuality(q)
        streams.removeAll()
        guard active else { return }
        startCurrent(at: positionMs(), play: playWhenReady)
    }

    func setSource(_ track: Track, _ choice: SourceChoice) {
        data.setSourceChoice(choice, for: track)
        streams = streams.filter { !$0.key.hasPrefix(track.id + "|") }
        retries[track.id] = nil
        reported.remove(track.id)
        guard active, data.localFile(trackId: track.id) == nil else { return }
        if currentTrack?.id == track.id {
            startCurrent(at: positionMs(), play: playWhenReady)
        } else {
            preloadNext()
        }
    }

    private func streamKey(_ id: String) -> String { "\(id)|\(library.state.quality.rawValue)|\(data.sourceChoice(trackId: id).rawValue)" }

    private func queueChanged() {
        scheduleSave()
        preloadNext()
        topUp()
    }

    private func startCurrent(at ms: Double, play: Bool) {
        pending = nil
        guard let item = current else { return stop() }
        if casting { return castCurrent(item, at: ms, play: play) }
        finishCrossfade()
        prepareTask?.cancel()
        preloadTask?.cancel()
        player.removeAllItems()
        loaded.removeAll()
        itemObservations.removeAll()
        loaders.removeAll()
        error = nil
        ended = false
        stream = nil
        probe = nil
        bufferedMs = 0
        durationMs = item.track.durationMs
        playWhenReady = play
        buffering = play
        setAnchor(ms, rate: 0)
        library.recordPlay(item.track)
        updateNowPlaying()
        if play { Audio.activate() }
        changed(play)
        prepareTask = Task { [weak self] in
            guard let self else { return }
            do {
                let info = try await self.resolve(item.track)
                guard !Task.isCancelled, self.current?.id == item.id else { return }
                try await self.insert(info, for: item, at: ms > 500 ? ms : 0)
                guard !info.isLocal else { return }
                let probe = await self.data.probe(info, trackId: item.track.id)
                if self.current?.id == item.id { self.probe = probe }
            } catch is CancellationError {
            } catch {
                guard !Task.isCancelled, self.current?.id == item.id else { return }
                await self.handleFailure(error, item: item)
            }
        }
    }

    private static func needsCut(_ info: StreamInfo) -> Bool {
        !info.isLocal && info.format.localizedCaseInsensitiveContains("flac")
    }

    private func offset(of av: AVPlayerItem?) -> Double {
        ((av?.asset as? AVURLAsset)?.resourceLoader.delegate as? CoreAssetLoader)?.base ?? 0
    }

    private func clock() -> Double {
        player.currentTime().seconds + offset(of: player.currentItem)
    }

    private func insert(_ info: StreamInfo, for item: QueueItem, at ms: Double) async throws {
        let token = pending ?? UUID()
        pending = token
        defer { if pending == token { pending = nil } }
        stream = info
        let cut = ms > 0 && Self.needsCut(info) ? try? await FlacCut.find(info.url, at: ms / 1000) : nil
        try Task.checkCancellation()
        guard current?.id == item.id else { return }
        let av = makeItem(info, for: item, cut: cut)
        player.insert(av, after: nil)
        refreshGain()
        if ms > 0, cut == nil {
            await av.seek(to: CMTime(seconds: ms / 1000, preferredTimescale: 1000), toleranceBefore: .zero, toleranceAfter: .zero)
            try Task.checkCancellation()
        }
        if playWhenReady { player.play() }
        preloadNext()
    }

    private func reload(_ item: QueueItem, _ info: StreamInfo, at ms: Double) {
        prepareTask?.cancel()
        preloadTask?.cancel()
        player.removeAllItems()
        loaded.removeAll()
        itemObservations.removeAll()
        loaders.removeAll()
        pending = UUID()
        bufferedMs = 0
        buffering = playWhenReady
        setAnchor(ms, rate: 0)
        updateNowPlaying()
        changed(false)
        prepareTask = Task { [weak self] in try? await self?.insert(info, for: item, at: ms) }
    }

    private func stop() {
        finishCrossfade()
        player.removeAllItems()
        playWhenReady = false
        isPlaying = false
        buffering = false
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        countPlay()
    }

    private func resolve(_ track: Track) async throws -> StreamInfo {
        if data.localFile(trackId: track.id) != nil {
            return try await data.resolveStream(trackId: track.id, quality: library.state.quality)
        }
        if downloads.offline { throw MonoError.offline }
        let q = library.state.quality
        let key = streamKey(track.id)
        if let s = streams[key] { return s }
        let info = try await data.resolveStream(trackId: track.id, quality: q)
        streams[key] = info
        return info
    }

    private func makeItem(_ info: StreamInfo, for item: QueueItem, cut: FlacCut? = nil) -> AVPlayerItem {
        let asset: AVURLAsset
        if cut != nil || Net.fallback, let loader = CoreAssetLoader(source: info.url, cut: cut) {
            asset = AVURLAsset(url: loader.assetURL)
            asset.resourceLoader.setDelegate(loader, queue: loader.queue)
            loaders[item.id] = loader
        } else {
            asset = AVURLAsset(url: info.url, options: info.isLocal ? [AVURLAssetPreferPreciseDurationAndTimingKey: true] : nil)
        }
        let av = AVPlayerItem(asset: asset)
        av.preferredForwardBufferDuration = 30
        av.audioTimePitchAlgorithm = audio.settings.pitchAlgorithm
        AudioEffects.shared.attach(av)
        loaded[item.id] = av
        itemStreams = itemStreams.filter { k, _ in k == current?.id }
        itemStreams[item.id] = info
        let id = item.id
        itemObservations[id] = [
            av.observe(\.status, options: [.new]) { [weak self] obj, _ in
                let failed = obj.status == .failed
                let err = obj.error.map { ($0 as NSError).code }
                let transport = obj.error.map(Net.isTransport) ?? false
                let secs = obj.duration.seconds
                Task { @MainActor in self?.itemStatusChanged(id: id, failed: failed, code: err, transport: transport, duration: secs) }
            },
            av.observe(\.loadedTimeRanges, options: [.new]) { [weak self] obj, _ in
                let end = obj.loadedTimeRanges.last.map { CMTimeRangeGetEnd($0.timeRangeValue).seconds } ?? 0
                Task { @MainActor in
                    guard let self, self.current?.id == id else { return }
                    self.bufferedMs = Int64((end + (cut?.seconds ?? 0)) * 1000)
                }
            },
        ]
        return av
    }

    private func itemStatusChanged(id: UUID, failed: Bool, code: Int?, transport: Bool, duration: Double) {
        guard let item = items.first(where: { $0.id == id }) else { return }
        if failed {
            if current?.id == id {
                if transport, !Net.fallback, let url = itemStreams[id]?.url, !url.isFileURL {
                    Task {
                        if await Net.confirm(url) {
                            guard self.current?.id == id else { return }
                            self.startCurrent(at: self.positionMs(), play: self.playWhenReady)
                        } else {
                            await self.handleFailure(MonoError.server(String(localized: "Couldn't load this track")), item: item)
                        }
                    }
                    return
                }
                Task { await handleFailure(MonoError.server(String(localized: "Couldn't load this track")), item: item) }
            } else {
                loaded[id] = nil
            }
            return
        }
        if current?.id == id {
            if duration.isFinite, duration > 0 { durationMs = Int64((duration + offset(of: loaded[id])) * 1000) }
            retries[item.track.id] = nil
            if reported.insert(item.track.id).inserted {
                let tid = item.track.id
                data.reportStream(trackId: tid, ok: true)
            }
            updateNowPlaying()
        }
    }

    private func handleFailure(_ err: Error, item: QueueItem) async {
        let tid = item.track.id
        streams = streams.filter { !$0.key.hasPrefix(tid + "|") }
        if case MonoError.session = err {
            setError(err)
            return
        }
        if case MonoError.offline = err {
            if let n = nextPlayable(after: index) {
                index = n
                startCurrent(at: 0, play: true)
            } else {
                setError(err)
            }
            return
        }
        data.reportStream(trackId: tid, ok: false)
        let attempt = retries[tid, default: 0]
        if attempt < 2 {
            retries[tid] = attempt + 1
            try? await Task.sleep(for: .milliseconds(600 * (attempt + 1)))
            guard current?.id == item.id else { return }
            startCurrent(at: positionMs(), play: playWhenReady)
        } else if let n = nextIndex, n != index {
            retries[tid] = nil
            index = n
            startCurrent(at: 0, play: true)
        } else {
            setError(err)
        }
    }

    private func setError(_ err: Error) {
        buffering = false
        isPlaying = false
        playWhenReady = false
        player.pause()
        error = switch err {
        case let e as URLError where [.notConnectedToInternet, .networkConnectionLost, .timedOut, .cannotFindHost].contains(e.code): String(localized: "Connection problem")
        case MonoError.unavailable, MonoError.notFound: String(localized: "Stream unavailable")
        case MonoError.network: String(localized: "Connection problem")
        case MonoError.server: String(localized: "Couldn't load this track")
        case MonoError.session: String(localized: "Verification didn't complete", comment: "Player error: the stream could not be verified (playback session check failed).")
        case MonoError.offline: String(localized: "Not downloaded")
        case let e as URLError where e.code == .fileDoesNotExist: String(localized: "Download missing", comment: "Player error: a downloaded file is missing from the device.")
        default: String(localized: "Playback error", comment: "Player error for any other playback failure.")
        }
        updateNowPlaying()
    }

    private func preloadNext() {
        preloadTask?.cancel()
        let queued = player.items()
        for extra in queued.dropFirst() { player.remove(extra) }
        loaded = loaded.filter { k, _ in k == current?.id }
        loaders = loaders.filter { loaded[$0.key] != nil }
        guard repeatMode != .one, audio.preloading, let n = nextIndex, n != index, player.currentItem != nil else { return }
        let target = items[n]
        preloadTask = Task { [weak self] in
            guard let self else { return }
            guard let info = try? await self.resolve(target.track), !Task.isCancelled else { return }
            guard self.nextIndex.map({ self.items[$0].id }) == target.id, let cur = self.player.currentItem else { return }
            let av = self.makeItem(info, for: target)
            if self.player.canInsert(av, after: cur) { self.player.insert(av, after: cur) }
        }
    }

    private func bindPlayer() {
        observations.append(player.observe(\.timeControlStatus, options: [.new]) { [weak self] p, _ in
            let status = p.timeControlStatus
            let rate = Double(p.rate)
            Task { @MainActor in self?.statusChanged(status, rate: rate) }
        })
        observations.append(player.observe(\.currentItem, options: [.new]) { [weak self] p, _ in
            let item = p.currentItem.map(ObjectIdentifier.init)
            Task { @MainActor in self?.currentItemChanged(item) }
        })
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(value: 1, timescale: 4), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.syncTime()
                self?.crossfadeTick()
                self?.saveTick()
            }
        }
    }

    private func observe() {
        bindPlayer()
        let nc = NotificationCenter.default
        nc.addObserver(forName: Net.didFallBack, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self, self.current != nil, let av = self.player.currentItem, av.status != .readyToPlay, self.stream?.isLocal != true else { return }
                self.startCurrent(at: self.positionMs(), play: self.playWhenReady)
            }
        }
        nc.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            let obj = (note.object as? AVPlayerItem).map(ObjectIdentifier.init)
            MainActor.assumeIsolated { self?.itemEnded(obj) }
        }
        nc.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            let opts = (note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt).map(AVAudioSession.InterruptionOptions.init)
            MainActor.assumeIsolated {
                guard let self else { return }
                if type == .began, self.playWhenReady, !self.casting { self.pause(); self.resumeAfterInterruption = true }
                if type == .ended, opts?.contains(.shouldResume) == true, self.resumeAfterInterruption { self.resume() }
                if type == .ended { self.resumeAfterInterruption = false }
            }
        }
        nc.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            MainActor.assumeIsolated { if reason == .oldDeviceUnavailable, self?.casting == false { self?.pause() } }
        }
    }

    @ObservationIgnored private var resumeAfterInterruption = false

    private func statusChanged(_ status: AVPlayer.TimeControlStatus, rate: Double) {
        guard !casting else { return }
        isPlaying = status == .playing
        buffering = playWhenReady && (status == .waitingToPlayAtSpecifiedRate || player.currentItem == nil) && error == nil
        if let item = player.currentItem {
            let seconds = clock()
            if item.status != .readyToPlay {
                setAnchor(positionMs(), rate: 0)
            } else if seconds.isFinite {
                setAnchor(seconds * 1000, rate: status == .playing ? rate : 0)
            }
        }
        updateNowPlaying()
    }

    private func syncTime() {
        guard player.currentItem?.status == .readyToPlay else { return }
        let secs = clock()
        guard secs.isFinite else { return }
        setAnchor(secs * 1000, rate: player.timeControlStatus == .playing ? Double(player.rate) : 0)
    }

    private func currentItemChanged(_ id: ObjectIdentifier?) {
        guard let id, let uid = loaded.first(where: { ObjectIdentifier($0.value) == id })?.key,
              uid != current?.id, let i = items.firstIndex(where: { $0.id == uid })
        else { return }
        data.playbackEnded()
        index = i
        let item = items[i]
        stream = itemStreams[uid] ?? streams[streamKey(item.track.id)]
        probe = nil
        durationMs = item.track.durationMs
        bufferedMs = 0
        setAnchor(0, rate: Double(player.rate))
        loaded = loaded.filter { $0.key == uid }
        loaders = loaders.filter { loaded[$0.key] != nil }
        library.recordPlay(item.track)
        refreshGain()
        updateNowPlaying()
        changed(false)
        if let info = stream, !info.isLocal {
            Task {
                let p = await data.probe(info, trackId: item.track.id)
                if current?.id == uid { probe = p }
            }
        }
        preloadNext()
        topUp()
    }

    private func itemEnded(_ id: ObjectIdentifier?) {
        guard let id, let cur = current, let av = loaded[cur.id], ObjectIdentifier(av) == id else { return }
        data.playbackEnded()
        if consumeSleepAtEnd() { return }
        if repeatMode == .one {
            heard = nil
            countPlay()
            if offset(of: av) > 0 { return seek(to: 0) }
            av.seek(to: .zero, completionHandler: nil)
            player.play()
            return
        }
        if player.items().count > 1 { return }
        if let n = nextIndex, n != index {
            index = n
            startCurrent(at: 0, play: true)
            topUp()
        } else {
            ended = true
            playWhenReady = false
            player.pause()
            setAnchor(Double(durationMs), rate: 0)
            updateNowPlaying()
            partyEvent?()
        }
    }

    private func nextPlayable(after i: Int) -> Int? {
        let order = Array(items.indices.dropFirst(i + 1)) + (repeatMode == .all ? Array(items.indices.prefix(i)) : [])
        return order.first { downloads.isDownloaded(items[$0].track.id) }
    }

    private func remaining() -> Int { min(5, max(0, items.count - index - 1)) }

    func topUp() {
        guard !casting, !following else { return }
        if let radio { return radioTopUp(radio) }
        guard library.state.autoplay, !downloads.offline, !items.isEmpty, repeatMode == .off, autoTask == nil, remaining() <= 4,
              let cur = current?.track, autoFailedFor != cur.id
        else { return }
        let seeds = [cur] + items[..<index].reversed().prefix(4).map(\.track)
        let exclude = Set(items.map(\.track.id)).union(library.state.history.prefix(40).map(\.value.id))
        autoTask = Task { [weak self, data] in
            let recs = await data.similar(to: seeds, excluding: exclude, limit: 10)
            guard !Task.isCancelled, let self else { return }
            self.autoTask = nil
            if recs.isEmpty { self.autoFailedFor = cur.id; return }
            guard self.library.state.autoplay, !self.items.isEmpty else { return }
            self.items += recs.map { QueueItem(track: $0, source: .auto, from: "Autoplay", seq: self.seq()) }
            self.preloadNext()
        }
    }

    private func radioTopUp(_ radio: RadioState) {
        guard !downloads.offline, !items.isEmpty, autoTask == nil, items.count - index - 1 <= 2 else { return }
        radioLoading = true
        let queue = items.map(\.track.id)
        autoTask = Task { [weak self, data] in
            let recs = await data.radioBatch(seeds: radio.seeds, queue: queue, limit: 5)
            guard !Task.isCancelled, let self, self.radio == radio else { return }
            self.autoTask = nil
            self.radioLoading = false
            guard !recs.isEmpty else { return }
            self.items += recs.map { QueueItem(track: $0, source: .auto, from: radio.name, seq: self.seq()) }
            self.preloadNext()
        }
    }

    private func countPlay() {
        guard let cur = current else {
            if heard != nil { data.playback(nil, session: "", playing: false) }
            heard = nil
            return
        }
        if let heard, heard.0 == cur.id, heard.1 == isPlaying { return }
        heard = (cur.id, isPlaying)
        data.playback(cur.track, session: cur.id.uuidString, playing: isPlaying)
    }

    private func restoreQueue() {
        guard let saved = SavedQueue.load() else { return }
        items = saved.items.map { QueueItem(track: $0.track, source: $0.source, from: $0.from, seq: $0.seq) }
        index = saved.index
        shuffle = saved.shuffle
        repeatMode = saved.repeatMode
        durationMs = items[index].track.durationMs
        nextSeq = max(nextSeq, items.map(\.seq).max() ?? 0)
        setAnchor(saved.positionMs, rate: 0)
    }

    private func scheduleSave() {
        guard saveTask == nil else { return }
        saveTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            self?.saveQueue()
        }
    }

    private func saveTick() {
        if isPlaying, CACurrentMediaTime() - savedAt > 10 { saveQueue() }
    }

    func saveQueue() {
        saveTask?.cancel()
        saveTask = nil
        guard !casting, active else { return }
        savedAt = CACurrentMediaTime()
        SavedQueue(items: items, index: index, positionMs: ended ? 0 : positionMs(), shuffle: shuffle, repeatMode: repeatMode).save()
    }

    func updateNowPlaying() {
        scheduleSave()
        if !casting {
            countPlay()
            ScrobbleHook.shared.update(current, playing: isPlaying)
        }
        guard let t = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        let cover = t.cover
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: t.title,
            MPMediaItemPropertyArtist: t.artistLine,
            MPMediaItemPropertyPlaybackDuration: Double(durationMs) / 1000,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: positionMs() / 1000,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? speed : 0.0,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPMediaItemPropertyIsExplicit: t.explicit,
        ]
        if let a = t.albumTitle { info[MPMediaItemPropertyAlbumTitle] = a }
        if cover == nowPlayingArtworkURL, let art = nowPlayingArtwork { info[MPMediaItemPropertyArtwork] = art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = playWhenReady ? .playing : .paused
        RemoteCommands.refresh(self)
        if let url = cover, url != nowPlayingArtworkURL {
            nowPlayingArtworkURL = url
            nowPlayingArtwork = nil
            Task {
                guard let img = await ImagePipeline.shared.image(url, pixels: 640), self.currentTrack?.cover == url else { return }
                self.nowPlayingArtwork = .make(img)
                self.updateNowPlaying()
            }
        }
    }
}

extension PlayerEngine {
    var queueTracks: [Track] {
        var seen = Set<String>()
        return items.map(\.track).filter { seen.insert($0.id).inserted }
    }

    func clearAll() {
        guard !blocked, let cur = current else { return }
        if casting { return castDrop { _ in true } }
        items = [cur]
        index = 0
        queueChanged()
    }

    var casting: Bool { caster?.casting != nil }

    func enterCast() {
        finishCrossfade()
        prepareTask?.cancel()
        preloadTask?.cancel()
        autoTask?.cancel()
        autoTask = nil
        radioLoading = false
        pending = nil
        resumeAfterInterruption = false
        player.pause()
        player.removeAllItems()
        loaded.removeAll()
        itemObservations.removeAll()
        loaders.removeAll()
        stream = nil
        probe = nil
        bufferedMs = 0
        error = nil
        ended = false
        if heard != nil { data.playback(nil, session: "", playing: false) }
        heard = nil
    }

    func mirror(_ s: CastStatus) {
        let p = s.playback
        let waiting = s.connecting || s.buffering
        adopt(p.queue.isEmpty ? p.track.map { [$0] } ?? [] : p.queue)
        index = min(Int(p.index), max(0, items.count - 1))
        shuffle = p.shuffle
        repeatMode = switch p.repeat {
        case 1: .all
        case 2: .one
        default: .off
        }
        durationMs = p.duration > 0 ? Int64(p.duration * 1000) : currentTrack?.durationMs ?? 0
        playWhenReady = p.playing
        isPlaying = p.playing && !waiting
        buffering = p.playing && waiting
        let elapsed = isPlaying ? max(0, Date.now.timeIntervalSince1970 * 1000 - Double(s.atMs)) : 0
        setAnchor(p.position * 1000 + elapsed, rate: isPlaying ? 1 : 0)
        updateNowPlaying()
    }

    func leaveCast(at ms: Double, play: Bool) {
        castAdded.removeAll()
        playWhenReady = false
        isPlaying = false
        buffering = false
        setAnchor(ms, rate: 0)
        ended = durationMs > 0 && ms >= Double(durationMs) - 500
        if play {
            if ended { setAnchor(0, rate: 0) }
            resume()
        } else {
            updateNowPlaying()
        }
    }

    private func adopt(_ queue: [MonochromeCore.Track]) {
        guard !queue.elementsEqual(items, by: { $0.id == $1.track.id }) else { return }
        var pool = Dictionary(grouping: items + castAdded, by: \.track.id)
        let kept: [QueueItem?] = queue.map { t in
            guard let first = pool[t.id]?.first else { return nil }
            pool[t.id]?.removeFirst()
            return first
        }
        let last = kept.lastIndex { $0 != nil } ?? queue.count
        items = zip(queue, kept).enumerated().map { i, pair in
            pair.1 ?? QueueItem(track: Track(pair.0), source: i > last ? .auto : .context, from: i > last ? "Autoplay" : nil, seq: seq())
        }
        let ids = Set(items.map(\.id))
        castAdded.removeAll { ids.contains($0.id) }
    }

    private func castAdd(_ track: Track, next: Bool) {
        castAdded.append(QueueItem(track: track, source: .queue, from: nil, seq: seq()))
        caster?.enqueue(track, next: next)
    }

    private func castDrop(_ match: (QueueItem) -> Bool) {
        for (i, item) in upcoming.reversed() where match(item) { remove(i) }
    }

    private func castCurrent(_ item: QueueItem, at ms: Double, play: Bool) {
        durationMs = item.track.durationMs
        playWhenReady = play
        isPlaying = false
        buffering = play
        setAnchor(ms, rate: 0)
        library.recordPlay(item.track)
        updateNowPlaying()
        caster?.loadCast()
    }

    private func setupAudio() {
        audio.settings.changed = { [weak self] in self?.audioSettingsChanged() }
        audio.sleep.changed = { [weak self] in self?.sleepChanged() }
        audio.sleep.expired = { [weak self] in self?.pause() }
        configure(player)
    }

    private func configure(_ p: AVQueuePlayer) {
        p.automaticallyWaitsToMinimizeStalling = true
        p.actionAtItemEnd = audio.sleep.atTrackEnd ? .pause : .advance
        p.defaultRate = Float(speed)
    }

    private func audioSettingsChanged() {
        let s = audio.settings
        player.defaultRate = Float(speed)
        if player.rate != 0 { player.rate = Float(speed) }
        loaded.values.forEach { $0.audioTimePitchAlgorithm = s.pitchAlgorithm }
        if !s.crossfade { finishCrossfade() }
        refreshGain()
        let preload = s.gapless || s.crossfade
        if preload != audio.preloading {
            audio.preloading = preload
            preloadNext()
        }
        syncTime()
        updateNowPlaying()
    }

    private func sleepChanged() {
        player.actionAtItemEnd = audio.sleep.atTrackEnd ? .pause : .advance
        if audio.sleep.atTrackEnd { finishCrossfade() }
        applyVolume()
    }

    private func consumeSleepAtEnd() -> Bool {
        guard audio.sleep.consumeTrackEnd() else { return false }
        if let n = nextIndex, n != index {
            index = n
            startCurrent(at: 0, play: false)
            topUp()
        } else {
            ended = true
            playWhenReady = false
            player.pause()
            setAnchor(Double(durationMs), rate: 0)
            updateNowPlaying()
            partyEvent?()
        }
        return true
    }

    private func refreshGain() {
        let s = audio.settings
        audio.gain = current.map { ReplayGain.scale(trackId: $0.track.id, mode: s.replayGain, preamp: s.preamp) } ?? 1
        applyVolume()
    }

    @discardableResult private func applyVolume() -> Double {
        let sleep = audio.sleep.fade
        guard let f = audio.fade else {
            player.volume = Float(min(1, audio.gain * sleep * connectVolume))
            return 1
        }
        let t = f.progress
        player.volume = Float(min(1, audio.gain * sleep * connectVolume * sin(t * .pi / 2)))
        f.old.volume = Float(min(1, f.gain * sleep * cos(t * .pi / 2)))
        return t
    }

    private func unbindPlayer() {
        observations.forEach { $0.invalidate() }
        observations.removeAll()
        if let t = timeObserver { player.removeTimeObserver(t) }
        timeObserver = nil
    }

    private func crossfadeTick() {
        let s = audio.settings
        guard s.crossfade, audio.fade == nil, !audio.sleep.atTrackEnd, playWhenReady, isPlaying, repeatMode != .one,
              let cur = current, let av = loaded[cur.id], player.currentItem === av,
              let next = player.items().dropFirst().first, next.status == .readyToPlay
        else { return }
        let dur = av.duration.seconds, pos = av.currentTime().seconds, secs = Double(s.crossfadeSeconds)
        guard dur.isFinite, pos.isFinite, dur > secs * 2 else { return }
        let left = (dur - pos) / max(Double(player.rate), 0.01)
        guard left <= secs, left > 0.3 else { return }
        startCrossfade(next, seconds: left)
    }

    private func startCrossfade(_ next: AVPlayerItem, seconds: Double) {
        let old = player
        let fade = Crossfade(old: old, loader: current.flatMap { loaders[$0.id] }, gain: audio.gain, seconds: seconds)
        old.remove(next)
        unbindPlayer()
        let fresh = AVQueuePlayer()
        configure(fresh)
        fresh.volume = 0
        player = fresh
        audio.fade = fade
        bindPlayer()
        player.insert(next, after: nil)
        player.play()
        fade.task = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(40))
                guard let self, !Task.isCancelled else { return }
                if self.applyVolume() >= 1 { return self.finishCrossfade() }
            }
        }
    }

    private func finishCrossfade() {
        guard let f = audio.fade else { return }
        audio.fade = nil
        f.task?.cancel()
        f.old.pause()
        f.old.removeAllItems()
        applyVolume()
    }
}

enum Audio {
    static func configure() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, policy: .longFormAudio)
    }

    static func activate() {
        try? AVAudioSession.sharedInstance().setActive(true)
    }
}

@MainActor
enum RemoteCommands {
    static func install(_ engine: PlayerEngine) {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak engine] _ in
            MainActor.assumeIsolated { engine?.resume() }
            return .success
        }
        c.pauseCommand.addTarget { [weak engine] _ in
            MainActor.assumeIsolated { engine?.pause() }
            return .success
        }
        c.togglePlayPauseCommand.addTarget { [weak engine] _ in
            MainActor.assumeIsolated { engine?.toggle() }
            return .success
        }
        c.nextTrackCommand.addTarget { [weak engine] _ in
            MainActor.assumeIsolated { engine?.next() }
            return .success
        }
        c.previousTrackCommand.addTarget { [weak engine] _ in
            MainActor.assumeIsolated { engine?.previous() }
            return .success
        }
        c.changePlaybackPositionCommand.addTarget { [weak engine] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            MainActor.assumeIsolated { engine?.seek(to: t * 1000) }
            return .success
        }
    }

    static func refresh(_ engine: PlayerEngine) {
        let c = MPRemoteCommandCenter.shared()
        c.nextTrackCommand.isEnabled = engine.hasNext
        c.previousTrackCommand.isEnabled = engine.active
    }
}

extension MPMediaItemArtwork {
    nonisolated static func make(_ image: UIImage) -> MPMediaItemArtwork {
        MPMediaItemArtwork(boundsSize: image.size) { @Sendable _ in image }
    }
}
