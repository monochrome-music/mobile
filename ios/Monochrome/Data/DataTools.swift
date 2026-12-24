import AVFoundation
import Foundation
import MonochromeCore

struct ExportRequest: Identifiable, Hashable {
    let ids: [String]
    let folders: Bool
    var id: String { (folders ? "f:" : "s:") + ids.joined(separator: ",") }
}

extension DownloadFormat {
    static let supported: [DownloadFormat] = [.original, .alac, .aac]

    var label: String {
        switch self {
        case .original: "FLAC"
        case .alac: "Apple Lossless"
        case .aac: "AAC 256kbps"
        case .opus: "Opus 256kbps"
        case .opus192: "Opus 192kbps"
        case .opus160: "Opus 160kbps"
        }
    }

    var detail: String {
        switch self {
        case .original: String(localized: "Original file · .flac")
        case .alac: String(localized: "Lossless · .m4a")
        case .aac: String(localized: "Lossy · .m4a")
        case .opus, .opus192, .opus160: String(localized: "Lossy · .opus")
        }
    }
}

let coverSizes: [Int32] = [80, 160, 320, 640, 1280]

struct DataTools: @unchecked Sendable {
    let core: MonoCore

    init?(_ data: MonoData) {
        guard let c = data as? CoreData else { return nil }
        core = c.core
    }

    func settings() -> DataSettings { core.dataSettings() }
    func setFormat(_ f: DownloadFormat) { core.setDownloadFormat(format: f) }
    func setCoverSize(_ s: Int32) { core.setCoverSize(size: s) }
    func setFolderTemplate(_ t: String) { core.setFolderTemplate(template: t) }
    func setFilenameTemplate(_ t: String) { core.setFilenameTemplate(template: t) }
    func exportExample() -> String { core.exportExample() }

    func libraryBackup() throws -> URL {
        try temporary(core.exportLibraryJson(), name: "monochrome-library-\(today()).json")
    }

    func settingsBackup() throws -> URL {
        try temporary(core.exportSettingsJson(), name: "monochrome-settings-\(today()).json")
    }

    func importLibrary(_ url: URL) throws -> LibraryImport {
        try core.importLibraryJson(json: read(url))
    }

    func importSettings(_ url: URL) throws -> Int32 {
        try core.importSettingsJson(json: read(url))
    }

    func reset() async {
        if let id = Bundle.main.bundleIdentifier { UserDefaults.standard.removePersistentDomain(forName: id) }
        await core.resetLocalData()
        await clearCaches()
    }

    func clearCaches() async {
        await ImagePipeline.shared.clear()
        URLCache.shared.removeAllCachedResponses()
        core.streams().clearCache()
        try? FileManager.default.removeItem(at: FileManager.default.temporaryDirectory.appending(path: "export", directoryHint: .isDirectory))
    }

    func export(_ request: ExportRequest, progress: @escaping @MainActor (Double) -> Void) async throws -> [URL] {
        let plan = await core.exportPlan(trackIds: request.ids, folders: request.folders, supported: DownloadFormat.supported)
        guard !plan.isEmpty else { throw CocoaError(.fileNoSuchFile) }
        let fm = FileManager.default
        let root = fm.temporaryDirectory.appending(path: "export/\(UUID().uuidString)", directoryHint: .isDirectory)
        try fm.createDirectory(at: root, withIntermediateDirectories: true)
        for (i, f) in plan.enumerated() {
            let dir = f.folder.isEmpty ? root : root.appending(path: f.folder, directoryHint: .isDirectory)
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            let src = URL(filePath: f.source)
            var out = dir.appending(path: f.name)
            if f.format == .original {
                try fm.copyItem(at: src, to: out)
            } else {
                let target = out
                let format = f.format
                do {
                    try await Task.detached(priority: .userInitiated) { try Transcoder.convert(src, to: target, format: format) }.value
                } catch {
                    try? fm.removeItem(at: target)
                    out = target.deletingPathExtension().appendingPathExtension(src.pathExtension)
                    try fm.copyItem(at: src, to: out)
                }
            }
            _ = try? await core.tagExport(path: out.path, trackId: f.trackId)
            await progress(Double(i + 1) / Double(plan.count))
        }
        return try fm.contentsOfDirectory(at: root, includingPropertiesForKeys: nil).sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    private func read(_ url: URL) throws -> String {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        return try String(contentsOf: url, encoding: .utf8)
    }

    private func temporary(_ text: String, name: String) throws -> URL {
        let dir = FileManager.default.temporaryDirectory.appending(path: "export/\(UUID().uuidString)", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let url = dir.appending(path: name)
        try Data(text.utf8).write(to: url, options: .atomic)
        return url
    }

    private func today() -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        return f.string(from: .now)
    }
}

enum Transcoder {
    static func convert(_ src: URL, to dst: URL, format: DownloadFormat) throws {
        let input = try AVAudioFile(forReading: src)
        let inFormat = input.processingFormat
        let rate = format == .aac ? min(inFormat.sampleRate, 48000) : inFormat.sampleRate
        var settings: [String: Any] = [
            AVFormatIDKey: format == .alac ? kAudioFormatAppleLossless : kAudioFormatMPEG4AAC,
            AVSampleRateKey: rate,
            AVNumberOfChannelsKey: inFormat.channelCount,
        ]
        if format == .alac {
            settings[AVEncoderBitDepthHintKey] = bitDepth(input)
        } else {
            settings[AVEncoderBitRateKey] = 256_000
        }
        let output = try AVAudioFile(forWriting: dst, settings: settings, commonFormat: .pcmFormatFloat32, interleaved: false)
        let outFormat = output.processingFormat
        let frames: AVAudioFrameCount = 32768
        guard let buffer = AVAudioPCMBuffer(pcmFormat: inFormat, frameCapacity: frames) else { throw CocoaError(.fileReadUnknown) }
        if inFormat == outFormat {
            while input.framePosition < input.length {
                try input.read(into: buffer, frameCount: frames)
                if buffer.frameLength == 0 { break }
                try output.write(from: buffer)
            }
            return
        }
        guard let converter = AVAudioConverter(from: inFormat, to: outFormat),
              let converted = AVAudioPCMBuffer(pcmFormat: outFormat, frameCapacity: AVAudioFrameCount(Double(frames) * outFormat.sampleRate / inFormat.sampleRate) + 1024)
        else { throw CocoaError(.fileWriteUnknown) }
        let feed = Feed(input: input, buffer: buffer, frames: frames)
        while true {
            var error: NSError?
            let status = converter.convert(to: converted, error: &error) { _, outStatus in feed.next(outStatus) }
            if let error { throw error }
            if converted.frameLength > 0 { try output.write(from: converted) }
            if status == .endOfStream || status == .error || (status == .inputRanDry && feed.done) { break }
        }
    }

    private static func bitDepth(_ file: AVAudioFile) -> Int {
        switch file.fileFormat.streamDescription.pointee.mFormatFlags {
        case 2: 20
        case 3: 24
        case 4: 32
        default: 16
        }
    }

    private final class Feed: @unchecked Sendable {
        let input: AVAudioFile
        let buffer: AVAudioPCMBuffer
        let frames: AVAudioFrameCount
        var done = false

        init(input: AVAudioFile, buffer: AVAudioPCMBuffer, frames: AVAudioFrameCount) {
            self.input = input
            self.buffer = buffer
            self.frames = frames
        }

        func next(_ status: UnsafeMutablePointer<AVAudioConverterInputStatus>) -> AVAudioBuffer? {
            if done || input.framePosition >= input.length {
                done = true
                status.pointee = .endOfStream
                return nil
            }
            do { try input.read(into: buffer, frameCount: frames) } catch {
                done = true
                status.pointee = .endOfStream
                return nil
            }
            if buffer.frameLength == 0 {
                done = true
                status.pointee = .endOfStream
                return nil
            }
            status.pointee = .haveData
            return buffer
        }
    }
}

extension DownloadStore {
    func offlineAlbum(_ id: String) -> AlbumPage? {
        let tracks = done.map(\.track).filter { $0.albumId == id }
            .sorted { ($0.discNumber ?? 1, $0.trackNumber ?? 0) < ($1.discNumber ?? 1, $1.trackNumber ?? 0) }
        guard let first = tracks.first else { return nil }
        return AlbumPage(album: Album(id: id, title: first.albumTitle ?? String(localized: "Album"), artists: first.artists, artwork: first.artwork), tracks: tracks, copyright: nil)
    }
}
