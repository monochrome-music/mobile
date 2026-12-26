import Foundation
import Observation
import UIKit

struct AppRelease: Equatable, Sendable {
    let version: String
    let ipa: URL
    let page: URL
    let size: Int64?
}

enum AppInstaller: String, CaseIterable, Identifiable {
    case altstore, sidestore, feather

    var id: String { rawValue }

    var name: String {
        switch self {
        case .altstore: "AltStore"
        case .sidestore: "SideStore"
        case .feather: "Feather"
        }
    }

    @MainActor var installed: Bool {
        URL(string: "\(rawValue)://").map(UIApplication.shared.canOpenURL) ?? false
    }

    func link(_ ipa: URL) -> URL? {
        if self == .feather { return URL(string: "feather://install/\(ipa.absoluteString)") }
        var c = URLComponents()
        c.scheme = rawValue
        c.host = "install"
        c.queryItems = [URLQueryItem(name: "url", value: ipa.absoluteString)]
        return c.url
    }
}

struct SharedUpdate: Identifiable {
    let url: URL
    var id: URL { url }
}

private final class Transfer: @unchecked Sendable {
    private let lock = NSLock()
    private var task: URLSessionDownloadTask?
    private var watch: NSKeyValueObservation?
    private var cancelled = false

    func run(_ url: URL, progress: @escaping @Sendable (Double) -> Void) async throws -> URL {
        try await withCheckedThrowingContinuation { done in
            let task = URLSession.shared.downloadTask(with: url) { file, response, error in
                done.resume(with: Result {
                    guard let file, (response as? HTTPURLResponse)?.statusCode == 200 else { throw error ?? URLError(.badServerResponse) }
                    let kept = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
                    try FileManager.default.moveItem(at: file, to: kept)
                    return kept
                })
            }
            lock.withLock {
                self.task = task
                watch = task.progress.observe(\.fractionCompleted) { p, _ in progress(p.fractionCompleted) }
                task.resume()
                if cancelled { task.cancel() }
            }
        }
    }

    func cancel() {
        lock.withLock {
            cancelled = true
            task?.cancel()
        }
    }
}

@MainActor
@Observable
final class Updater {
    enum State: Equatable {
        case idle, checking, upToDate, failed
        case available(AppRelease)
    }

    static let shared = Updater()
    static let current = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0"

    private(set) var state: State = .idle
    private(set) var prompt = false
    private(set) var installers: [AppInstaller] = []
    private(set) var progress: Double?
    private(set) var downloadFailed = false
    var shared: SharedUpdate?
    private var download: Task<Void, Never>?
    var auto: Bool {
        didSet { UserDefaults.standard.set(auto, forKey: Self.autoKey) }
    }

    private static let autoKey = "updates.auto"
    private static let checkedKey = "updates.checked"
    private static let skippedKey = "updates.skipped"
    private static let interval: TimeInterval = 6 * 3600
    private nonisolated static let repo = "monochrome-music/mobile"
    private nonisolated static let site = "https://github.com"
    private nonisolated static let repoKey = "updates.repo"
    private nonisolated static let repoFromKey = "updates.repoFrom"

    private init() {
        auto = UserDefaults.standard.object(forKey: Self.autoKey) as? Bool ?? true
    }

    var release: AppRelease? {
        if case .available(let r) = state { r } else { nil }
    }

    func checkIfDue() {
        let now = Date().timeIntervalSince1970
        let last = UserDefaults.standard.double(forKey: Self.checkedKey)
        guard auto, state != .checking, last > now || now - last >= Self.interval else { return }
        Task { await check(manual: false) }
    }

    func check(manual: Bool = true) async {
        guard state != .checking else { return }
        let before = state
        state = .checking
        guard let found = try? await Self.fetch() else {
            state = manual ? .failed : before
            return
        }
        UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: Self.checkedKey)
        guard Self.isNewer(found.version, than: Self.current) else {
            state = manual ? .upToDate : .idle
            prompt = false
            return
        }
        downloadFailed = false
        installers = AppInstaller.allCases.filter(\.installed)
        state = .available(found)
        prompt = manual || UserDefaults.standard.string(forKey: Self.skippedKey) != found.version
    }

    func later() { prompt = false }

    func skip(_ release: AppRelease) {
        UserDefaults.standard.set(release.version, forKey: Self.skippedKey)
        prompt = false
    }

    func update(_ release: AppRelease, with installer: AppInstaller?) async {
        if let link = installer?.link(release.ipa), await UIApplication.shared.open(link) {
            prompt = false
        } else if await UIApplication.shared.open(release.page) {
            prompt = false
        }
    }

    func share(_ release: AppRelease) {
        guard download == nil else { return }
        downloadFailed = false
        progress = 0
        download = Task {
            let file = try? await Self.save(release) { [weak self] p in
                Task { @MainActor in
                    if let self, self.progress != nil { self.progress = p }
                }
            }
            let cancelled = Task.isCancelled
            download = nil
            progress = nil
            if let file, !cancelled { shared = SharedUpdate(url: file) } else { downloadFailed = !cancelled }
        }
    }

    func cancelShare() { download?.cancel() }

    private nonisolated static func save(_ release: AppRelease, progress: @escaping @Sendable (Double) -> Void) async throws -> URL {
        let files = FileManager.default
        let folder = files.temporaryDirectory.appending(path: "Update", directoryHint: .isDirectory)
        let file = folder.appending(path: "Monochrome-\(release.version).ipa")
        if let size = release.size, bytes(file) == size { return file }
        let transfer = Transfer()
        let part = try await withTaskCancellationHandler {
            try await transfer.run(release.ipa, progress: progress)
        } onCancel: {
            transfer.cancel()
        }
        defer { try? files.removeItem(at: part) }
        try Task.checkCancellation()
        if let size = release.size, bytes(part) != size { throw URLError(.cannotDecodeContentData) }
        try? files.removeItem(at: folder)
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        try files.moveItem(at: part, to: file)
        return file
    }

    private nonisolated static func bytes(_ file: URL) -> Int64? {
        (try? FileManager.default.attributesOfItem(atPath: file.path)[.size] as? NSNumber)?.int64Value
    }

    nonisolated static func isNewer(_ candidate: String, than current: String) -> Bool {
        func parts(_ s: String) -> [Int]? {
            let p = s.split(separator: ".").map { Int($0) }
            return p.isEmpty || p.contains(nil) ? nil : p.compactMap(\.self)
        }
        guard let a = parts(candidate), let b = parts(current) else { return false }
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0, y = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        return false
    }

    private struct Source: Decodable {
        struct App: Decodable { let versions: [Version] }
        struct Version: Decodable {
            let version: String
            let downloadURL: URL
            let size: Int64?
        }

        let repository: String?
        let apps: [App]
    }

    private nonisolated static func isRepo(_ name: String) -> Bool {
        name.wholeMatch(of: /[A-Za-z0-9-]{1,39}\/(?!\.{1,2}$)[A-Za-z0-9._-]{1,100}/) != nil
    }

    private nonisolated static func savedRepo() -> String {
        let store = UserDefaults.standard
        guard store.string(forKey: repoFromKey) == repo, let saved = store.string(forKey: repoKey), isRepo(saved) else { return repo }
        return saved
    }

    private nonisolated static func same(_ a: String, _ b: String?) -> Bool {
        a.lowercased() == b?.lowercased()
    }

    private nonisolated static func fetch() async throws -> AppRelease {
        var current = savedRepo()
        var source = try await self.source(of: current)
        if let next = source.repository, isRepo(next), !same(next, current),
           let moved = try? await self.source(of: next), same(next, moved.repository) {
            UserDefaults.standard.set(next, forKey: repoKey)
            UserDefaults.standard.set(repo, forKey: repoFromKey)
            current = next
            source = moved
        }
        guard let latest = source.apps.first?.versions.first,
              let page = URL(string: "\(site)/\(current)/releases/tag/v\(latest.version)") else { throw URLError(.cannotParseResponse) }
        return AppRelease(version: latest.version, ipa: latest.downloadURL, page: page, size: latest.size)
    }

    private nonisolated static func source(of repo: String) async throws -> Source {
        let url = URL(string: "\(site)/\(repo)/releases/latest/download/source.json")!
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        return try JSONDecoder().decode(Source.self, from: data)
    }
}
