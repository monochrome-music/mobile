import ImageIO
import os
import SwiftUI
import UIKit

actor ImagePipeline {
    static let shared = ImagePipeline()
    static let offlineCopy = OSAllocatedUnfairLock<@Sendable (String) -> String?>(initialState: { _ in nil })

    private let cache = NSCache<NSString, UIImage>()
    private var tasks: [String: Task<UIImage?, Never>] = [:]
    private let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.urlCache = URLCache(memoryCapacity: 16 << 20, diskCapacity: 256 << 20)
        config.requestCachePolicy = .returnCacheDataElseLoad
        config.timeoutIntervalForRequest = 15
        return URLSession(configuration: config)
    }()

    @MainActor static func cached(_ url: String, pixels: Int) -> UIImage? {
        MemoryCache.shared.get("\(url)|\(bucket(pixels))")
    }

    static func bucket(_ pixels: Int) -> Int {
        [64, 160, 320, 640, 1200].first { $0 >= pixels } ?? 1200
    }

    var diskUsage: Int { session.configuration.urlCache?.currentDiskUsage ?? 0 }

    func clear() async {
        session.configuration.urlCache?.removeAllCachedResponses()
        cache.removeAllObjects()
    }

    func image(_ url: String, pixels: Int) async -> UIImage? {
        let size = Self.bucket(pixels)
        let key = "\(url)|\(size)"
        if let hit = cache.object(forKey: key as NSString) { return hit }
        if let t = tasks[key] { return await t.value }
        let task = Task<UIImage?, Never> { [session] in
            if url.hasPrefix("file:") {
                return URL(string: url).flatMap { try? Data(contentsOf: $0) }.flatMap { Self.downsample($0, pixels: size) }
            }
            if let path = Self.offlineCopy.withLock({ $0 })(url), let data = try? Data(contentsOf: URL(filePath: path)), let img = Self.downsample(data, pixels: size) {
                return img
            }
            guard let u = URL(string: url), let data = await Self.load(u, session: session) else { return nil }
            return Self.downsample(data, pixels: size)
        }
        tasks[key] = task
        let img = await task.value
        tasks[key] = nil
        if let img {
            cache.setObject(img, forKey: key as NSString)
            await MainActor.run { MemoryCache.shared.set(key, img) }
        }
        return img
    }

    private static let retryDelays: [UInt64] = [1, 3]

    private static func load(_ url: URL, session: URLSession) async -> Data? {
        for attempt in 0...retryDelays.count {
            switch await loadOnce(url, session: session) {
            case .done(let data): return data
            case .gone: return nil
            case .retry:
                guard attempt < retryDelays.count, !Task.isCancelled else { return nil }
                try? await Task.sleep(nanoseconds: retryDelays[attempt] * 1_000_000_000)
            }
        }
        return nil
    }

    private enum Outcome { case done(Data), gone, retry }

    private static func retryable(_ status: Int) -> Bool { status >= 500 || status == 429 || status == 408 }

    private static func loadOnce(_ url: URL, session: URLSession) async -> Outcome {
        let req = URLRequest(url: url)
        let cache = session.configuration.urlCache
        if Net.fallback {
            if let hit = cache?.cachedResponse(for: req) { return .done(hit.data) }
        } else {
            do {
                let (data, resp) = try await session.data(for: req)
                let status = (resp as? HTTPURLResponse)?.statusCode ?? 200
                if (200..<300).contains(status) { return .done(data) }
                return retryable(status) ? .retry : .gone
            } catch {
                if (error as? URLError)?.code == .cancelled { return .gone }
                guard Net.isTransport(error) else { return .gone }
                guard await Net.confirm(url) else { return .retry }
            }
        }
        guard let r = try? await Net.fetch(url) else { return .retry }
        guard (200..<300).contains(r.status) else { return retryable(r.status) ? .retry : .gone }
        if let resp = HTTPURLResponse(url: url, statusCode: r.status, httpVersion: "HTTP/1.1", headerFields: r.contentType.map { ["Content-Type": $0] }) {
            cache?.storeCachedResponse(CachedURLResponse(response: resp, data: r.body), for: req)
        }
        return .done(r.body)
    }

    private static func downsample(_ data: Data, pixels: Int) -> UIImage? {
        guard let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceShouldCacheImmediately: true,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        return UIImage(cgImage: cg)
    }
}

@MainActor
final class MemoryCache {
    static let shared = MemoryCache()
    private let cache = NSCache<NSString, UIImage>()
    func get(_ key: String) -> UIImage? { cache.object(forKey: key as NSString) }
    func set(_ key: String, _ image: UIImage) { cache.setObject(image, forKey: key as NSString) }
}

struct Artwork: View {
    let url: String?
    var radius: CGFloat = 6
    var circle = false
    var pixels: Int = 320
    var fallback: String?

    @State private var image: UIImage?
    @State private var wake = 0

    init(url: String?, radius: CGFloat = 6, circle: Bool = false, pixels: Int = 320, fallback: String? = nil) {
        let url = CoverStore.shared.display(url)
        self.url = url
        self.radius = radius
        self.circle = circle
        self.pixels = pixels
        self.fallback = fallback
        _image = State(initialValue: url.flatMap { ImagePipeline.cached($0, pixels: pixels) })
    }

    var body: some View {
        ZStack {
            Rectangle().fill(Mono.raised)
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .transition(.opacity.animation(.easeOut(duration: 0.22)))
            } else {
                GeometryReader { g in
                    Image(systemName: circle ? "person.fill" : "music.note")
                        .font(.system(size: g.size.width * 0.4))
                        .foregroundStyle(Mono.faint)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            }
        }
        .clipShape(ThemeLook.coverShape(circle: circle, radius: radius))
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            if image == nil, url != nil { wake += 1 }
        }
        .task(id: "\(url ?? "")#\(wake)") {
            guard let url else { image = nil; return }
            if let hit = ImagePipeline.cached(url, pixels: pixels) {
                image = hit
                return
            }
            if image != nil { image = nil }
            var img = await ImagePipeline.shared.image(url, pixels: pixels)
            if img == nil, let fallback, fallback != url, !Task.isCancelled {
                img = await ImagePipeline.shared.image(fallback, pixels: pixels)
            }
            image = img
        }
    }
}
