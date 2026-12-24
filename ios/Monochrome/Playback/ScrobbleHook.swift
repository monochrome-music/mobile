import Foundation
import MonochromeCore
import Observation

@MainActor
@Observable
final class ScrobbleHook {
    static let shared = ScrobbleHook()

    @ObservationIgnored let core: Scrobbler
    private(set) var state: ScrobbleState
    @ObservationIgnored private var last: (String, Bool)?

    private init() {
        let dir = URL.applicationSupportDirectory.appending(path: "core", directoryHint: .isDirectory)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0"
        core = Scrobbler(dataDir: dir.path, userAgent: "Monochrome-iOS/\(version)", storage: ScrobbleKeychain())
        state = core.state()
    }

    func refresh() { state = core.state() }

    func update(_ item: QueueItem?, playing: Bool) {
        playback(item.map { MonochromeCore.Track($0.track) }, session: item?.id.uuidString ?? "", playing: playing)
    }

    func playback(_ track: MonochromeCore.Track?, session: String, playing: Bool) {
        guard let track else {
            if last != nil { core.playback(track: nil, session: "", playing: false) }
            last = nil
            return
        }
        if let last, last.0 == session, last.1 == playing { return }
        last = (session, playing)
        core.playback(track: track, session: session, playing: playing)
    }

    func liked(_ track: Track, _ liked: Bool) {
        core.love(track: MonochromeCore.Track(track), loved: liked)
    }
}

private final class ScrobbleKeychain: SecureStorage, @unchecked Sendable {
    func read(key: String) -> String? { Keychain.get(String.self, for: "scrobble." + key) }
    func write(key: String, value: String?) { Keychain.set(value, for: "scrobble." + key) }
}
