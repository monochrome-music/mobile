import Foundation
import ImageIO
import MonochromeCore
import Observation
import UIKit

struct CustomCoverMap: Sendable {
    var tracks: [String: String] = [:]
    var albums: [String: String] = [:]
    var urls: [String: String] = [:]
}

extension CustomCoverMap {
    init(_ s: CustomCoversState) {
        let link = { (path: String) in URL(filePath: path).absoluteString }
        self.init(tracks: s.tracks.mapValues(link), albums: s.albums.mapValues(link), urls: s.urls.mapValues(link))
    }
}

struct CoverTarget: Hashable {
    let kind: CoverKind
    let id: String
    let original: String?
}

@MainActor
@Observable
final class CoverStore {
    static let shared = CoverStore()

    private var map = CustomCoverMap()
    @ObservationIgnored private var core: MonoCore?

    func attach(_ data: MonoData) {
        core = (data as? CoreData)?.core
        if let core { apply(CustomCoverMap(core.customCovers().state())) }
    }

    func apply(_ next: CustomCoverMap) { map = next }

    func display(_ url: String?, track: String? = nil, album: String? = nil) -> String? {
        if let track, let hit = map.tracks[track] { return hit }
        if let album, let hit = map.albums[album] { return hit }
        guard let url, !map.urls.isEmpty else { return url }
        return map.urls[coverKey(url: url)] ?? url
    }

    func isCustom(_ target: CoverTarget) -> Bool {
        (target.kind == .track ? map.tracks : map.albums)[target.id] != nil
    }

    func save(_ data: Data, for target: CoverTarget) async -> Bool {
        guard let covers = core?.customCovers() else { return false }
        return await Task.detached(priority: .userInitiated) {
            guard let jpeg = Self.shrink(data) else { return false }
            return (try? covers.set(kind: target.kind, id: target.id, original: target.original, image: jpeg)) != nil
        }.value
    }

    func reset(_ target: CoverTarget) {
        _ = core?.customCovers().reset(kind: target.kind, id: target.id)
    }

    nonisolated private static func shrink(_ data: Data) -> Data? {
        guard let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary) else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: 2400,
            kCGImageSourceCreateThumbnailWithTransform: true,
        ]
        guard let full = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        let side = min(full.width, full.height)
        let square = CGRect(x: (full.width - side) / 2, y: (full.height - side) / 2, width: side, height: side)
        guard side > 0, let crop = full.cropping(to: square) else { return nil }
        let out = CGFloat(min(side, 1200))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: out, height: out), format: format).jpegData(withCompressionQuality: 0.88) { _ in
            UIImage(cgImage: crop).draw(in: CGRect(x: 0, y: 0, width: out, height: out))
        }
    }
}

@MainActor
extension Track {
    var cover: String? { CoverStore.shared.display(artwork, track: id, album: albumId) }
}

@MainActor
extension PodcastShow {
    var cover: String? { CoverStore.shared.display(image, album: id) }
}

@MainActor
extension Album {
    var cover: String? { CoverStore.shared.display(artwork, album: id) }
}
