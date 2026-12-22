import Foundation
import MonochromeCore

extension CoreData {
    func translatedLyrics(for track: Track) async -> Lyrics {
        Lyrics(await core.lyrics().translate(track: .init(track)))
    }

    func romanizedLyrics(for track: Track) async -> Lyrics {
        Lyrics(await core.lyrics().romanize(track: .init(track)))
    }

    func lyricsOffset(trackId: String) -> Int64 {
        core.lyrics().offset(trackId: trackId)
    }

    func setLyricsOffset(_ ms: Int64, trackId: String) {
        core.lyrics().setOffset(trackId: trackId, offsetMs: ms)
    }

    func exportLyrics(for track: Track, as file: LyricsFile) -> (filename: String, content: String)? {
        let format: LyricsFormat = switch file {
        case .ttml: .ttml
        case .lrc: .lrc
        case .plain: .plain
        }
        return core.lyrics().export(track: .init(track), format: format).map { ($0.filename, $0.content) }
    }
}

extension Lyrics {
    init(_ l: MonochromeCore.Lyrics) {
        let word = { (w: MonochromeCore.LyricWord) in LyricWord(startMs: w.startMs, endMs: w.endMs, text: w.text) }
        let line = { (l: MonochromeCore.LyricLine) in
            LyricLine(timeMs: l.timeMs, text: l.text, endMs: l.endMs, words: l.words.map(word), background: l.background.map(word), alignEnd: l.alignEnd, translation: l.translation, romanized: l.romanized)
        }
        self.init(synced: l.synced?.map(line), plain: l.plain, instrumental: l.instrumental, plainLines: l.plainLines.map(line), source: l.source)
    }
}

extension CoreData {
    func lyricsProviders() -> [LyricsSourcePref] {
        core.lyrics().providers().map { LyricsSourcePref(id: $0.id, name: $0.name, enabled: $0.enabled) }
    }

    func setLyricsProviders(_ providers: [LyricsSourcePref]) {
        core.lyrics().setProviders(providers: providers.map { LyricsProvider(id: $0.id, name: $0.name, enabled: $0.enabled) })
    }
}

struct LyricsSourcePref: Identifiable, Hashable, Sendable {
    let id: String
    let name: String
    var enabled: Bool
}
