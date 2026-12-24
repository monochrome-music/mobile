import Foundation
import Observation
import UIKit

struct AppRelease: Equatable, Sendable {
    let version: String
    let ipa: URL
    let page: URL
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
    var auto: Bool {
        didSet { UserDefaults.standard.set(auto, forKey: Self.autoKey) }
    }

    private static let autoKey = "updates.auto"
    private static let checkedKey = "updates.checked"
    private static let skippedKey = "updates.skipped"
    private static let interval: TimeInterval = 6 * 3600
    private nonisolated static let repo = "monochrome-music/mobile"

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
        }

        let apps: [App]
    }

    private nonisolated static func fetch() async throws -> AppRelease {
        let url = URL(string: "https://github.com/\(repo)/releases/latest/download/source.json")!
        let (data, response) = try await URLSession.shared.data(for: URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15))
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
        let source = try JSONDecoder().decode(Source.self, from: data)
        guard let latest = source.apps.first?.versions.first,
              let page = URL(string: "https://github.com/\(repo)/releases/tag/v\(latest.version)") else { throw URLError(.cannotParseResponse) }
        return AppRelease(version: latest.version, ipa: latest.downloadURL, page: page)
    }
}
