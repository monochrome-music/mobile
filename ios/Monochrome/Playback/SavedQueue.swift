import Foundation

struct SavedQueue: Codable, Sendable {
    struct Item: Codable, Sendable {
        var track: Track
        var source: QueueSource
        var from: String?
        var seq: Int
    }

    var items: [Item]
    var index: Int
    var positionMs: Double
    var shuffle: Bool
    var repeatMode: RepeatMode

    private static let before = 50
    private static let after = 150
    private static let writer = DispatchQueue(label: "st.monochrome.queue")
    private static var file: URL { URL.applicationSupportDirectory.appending(path: "queue.json") }

    init(items: [QueueItem], index: Int, positionMs: Double, shuffle: Bool, repeatMode: RepeatMode) {
        let from = max(0, index - Self.before)
        let to = min(items.count, index + Self.after)
        self.items = items[from..<to].map { Item(track: $0.track, source: $0.source, from: $0.from, seq: $0.seq) }
        self.index = index - from
        self.positionMs = positionMs
        self.shuffle = shuffle
        self.repeatMode = repeatMode
    }

    static func load() -> SavedQueue? {
        guard let data = try? Data(contentsOf: file),
              let saved = try? JSONDecoder().decode(SavedQueue.self, from: data),
              saved.items.indices.contains(saved.index)
        else { return nil }
        return saved
    }

    func save() {
        Self.writer.async {
            guard let data = try? JSONEncoder().encode(self) else { return }
            let file = Self.file
            try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? data.write(to: file, options: .atomic)
        }
    }
}
