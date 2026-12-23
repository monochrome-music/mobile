import Foundation
import MonochromeCore

struct UnreleasedArtist: Hashable, Identifiable, Sendable {
    var id: String
    var name: String
    var image: String?
}

struct UnreleasedEra: Hashable, Identifiable, Sendable {
    var name: String
    var timeline: String?
    var description: String?
    var cover: String?
    var trackCount: Int
    var availableCount: Int

    var id: String { name }

    @MainActor func artwork(_ sheetId: String) -> String? { CoverStore.shared.display(cover, album: "\(sheetId)/\(name)") }
}

struct UnreleasedArtistPage: Sendable {
    var artist: UnreleasedArtist
    var eras: [UnreleasedEra]
}

struct UnreleasedProject: Sendable {
    var artist: UnreleasedArtist
    var era: UnreleasedEra
    var tracks: [Track]
    var others: [UnreleasedEra]
}

protocol UnreleasedData: AnyObject, Sendable {
    func unreleasedArtists() async throws -> [UnreleasedArtist]
    func findUnreleasedArtist(_ name: String) async throws -> UnreleasedArtist?
    func unreleasedArtist(_ sheetId: String) async throws -> UnreleasedArtistPage
    func unreleasedProject(_ sheetId: String, era: String) async throws -> UnreleasedProject
    func searchUnreleased(_ sheetId: String, query: String) async throws -> [Track]
    func shuffleUnreleased(_ sheetId: String) async throws -> [Track]
}

func isUnreleasedTrackId(_ id: String) -> Bool { MonochromeCore.isUnreleasedTrack(id: id) }

func unreleasedAlbum(_ id: String) -> (sheetId: String, era: String)? {
    MonochromeCore.unreleasedRef(albumId: id).map { ($0.sheetId, $0.era) }
}

func unique<T: Identifiable>(_ items: [T]) -> [T] {
    var seen = Set<T.ID>()
    return items.filter { seen.insert($0.id).inserted }
}

extension CoreData: UnreleasedData {
    func unreleasedArtists() async throws -> [UnreleasedArtist] {
        unique(try await mapped { try await self.core.unreleased().artists() }.map(UnreleasedArtist.init))
    }

    func findUnreleasedArtist(_ name: String) async throws -> UnreleasedArtist? {
        try await mapped { try await self.core.unreleased().findArtist(name: name) }.map(UnreleasedArtist.init)
    }

    func unreleasedArtist(_ sheetId: String) async throws -> UnreleasedArtistPage {
        let p = try await mapped { try await self.core.unreleased().artist(sheetId: sheetId) }
        return UnreleasedArtistPage(artist: UnreleasedArtist(p.artist), eras: unique(p.eras.map(UnreleasedEra.init)))
    }

    func unreleasedProject(_ sheetId: String, era: String) async throws -> UnreleasedProject {
        let p = try await mapped { try await self.core.unreleased().project(sheetId: sheetId, era: era) }
        return UnreleasedProject(artist: UnreleasedArtist(p.artist), era: UnreleasedEra(p.era), tracks: unique(p.tracks.map(Track.init)), others: unique(p.others.map(UnreleasedEra.init)))
    }

    func searchUnreleased(_ sheetId: String, query: String) async throws -> [Track] {
        unique(try await mapped { try await self.core.unreleased().search(sheetId: sheetId, query: query) }.map(Track.init))
    }

    func shuffleUnreleased(_ sheetId: String) async throws -> [Track] {
        try await mapped { try await self.core.unreleased().shuffle(sheetId: sheetId) }.map(Track.init)
    }
}

extension UnreleasedArtist {
    init(_ a: MonochromeCore.UnreleasedArtist) { self.init(id: a.sheetId, name: a.name, image: a.image) }
}

extension UnreleasedEra {
    init(_ e: MonochromeCore.UnreleasedEra) {
        self.init(name: e.name, timeline: e.timeline, description: e.description, cover: e.cover, trackCount: Int(e.trackCount), availableCount: Int(e.availableCount))
    }
}

extension AppModel {
    var unreleased: UnreleasedData? { data as? UnreleasedData }
}
