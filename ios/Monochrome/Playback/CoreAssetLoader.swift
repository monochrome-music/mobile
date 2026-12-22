import AVFoundation
import UniformTypeIdentifiers

final class CoreAssetLoader: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    static let scheme = "mono-core"
    private static let chunk: Int64 = 512 * 1024

    let queue = DispatchQueue(label: "st.monochrome.core-asset-loader")
    let assetURL: URL
    let base: Double
    private let source: URL
    private let cut: FlacCut?
    private var tasks: [ObjectIdentifier: Task<Void, Never>] = [:]

    init?(source: URL, cut: FlacCut? = nil) {
        guard var c = URLComponents(url: source, resolvingAgainstBaseURL: false), c.scheme == "https" else { return nil }
        c.scheme = Self.scheme
        guard let u = c.url else { return nil }
        self.source = source
        self.cut = cut
        self.base = cut?.seconds ?? 0
        self.assetURL = u
    }

    deinit {
        tasks.values.forEach { $0.cancel() }
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource loadingRequest: AVAssetResourceLoadingRequest) -> Bool {
        let key = ObjectIdentifier(loadingRequest)
        nonisolated(unsafe) let request = loadingRequest
        tasks[key] = Task { [weak self, source, cut] in
            await Self.serve(request, source: source, cut: cut)
            self?.queue.async { self?.tasks[key] = nil }
        }
        return true
    }

    func resourceLoader(_ resourceLoader: AVAssetResourceLoader, didCancel loadingRequest: AVAssetResourceLoadingRequest) {
        tasks.removeValue(forKey: ObjectIdentifier(loadingRequest))?.cancel()
    }

    private static func serve(_ request: AVAssetResourceLoadingRequest, source: URL, cut: FlacCut?) async {
        do {
            if let cut, let info = request.contentInformationRequest {
                info.contentType = UTType(mimeType: "audio/flac")?.identifier ?? UTType.audio.identifier
                info.contentLength = Int64(cut.head.count) + cut.total - cut.start
                info.isByteRangeAccessSupported = true
            } else if let info = request.contentInformationRequest {
                let r = try await Net.fetch(source, range: "bytes=0-1")
                guard (200..<300).contains(r.status) else { throw URLError(.badServerResponse) }
                let mime = r.contentType?.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) }
                info.contentType = mime.flatMap { UTType(mimeType: $0)?.identifier } ?? UTType.audio.identifier
                info.contentLength = total(r) ?? 0
                info.isByteRangeAccessSupported = r.status == 206
            }
            if let data = request.dataRequest {
                var offset = data.currentOffset != 0 ? data.currentOffset : data.requestedOffset
                var end: Int64? = data.requestsAllDataToEndOfResource ? nil : data.requestedOffset + Int64(data.requestedLength)
                if let cut {
                    let head = Int64(cut.head.count)
                    if offset < head {
                        let to = min(end ?? head, head)
                        data.respond(with: cut.head.subdata(in: Int(offset)..<Int(to)))
                        offset = to
                    }
                    offset += cut.start - head
                    end = end.map { $0 + cut.start - head }
                }
                while end.map({ offset < $0 }) ?? true {
                    try Task.checkCancellation()
                    let last = min(offset + chunk, end ?? .max) - 1
                    let r = try await Net.fetch(source, range: "bytes=\(offset)-\(last)")
                    guard (200..<300).contains(r.status) else {
                        if r.status == 416 { break }
                        throw URLError(.badServerResponse)
                    }
                    try Task.checkCancellation()
                    if r.body.isEmpty { break }
                    data.respond(with: r.body)
                    offset += Int64(r.body.count)
                    if r.status == 200 || total(r).map({ offset >= $0 }) == true { break }
                }
            }
            request.finishLoading()
        } catch is CancellationError {
        } catch {
            request.finishLoading(with: error)
        }
    }

    static func total(_ r: NetResponse) -> Int64? {
        if let range = r.contentRange, let slash = range.lastIndex(of: "/") {
            return Int64(range[range.index(after: slash)...])
        }
        return r.contentLength
    }
}

struct FlacCut: Sendable {
    let head: Data
    let start: Int64
    let total: Int64
    let seconds: Double

    private static let window: Int64 = 192 * 1024

    static func find(_ url: URL, at target: Double) async throws -> FlacCut? {
        let first = try await Net.fetch(url, range: "bytes=0-65535")
        guard first.status == 206, let total = CoreAssetLoader.total(first), let info = Info([UInt8](first.body)) else { return nil }
        var pos = Int64(4), last = false
        while !last {
            var h = [UInt8](first.body.dropFirst(Int(min(pos, Int64(first.body.count)))).prefix(4))
            if h.count < 4 { h = [UInt8](try await bytes(url, pos, 4)) }
            guard h.count == 4 else { return nil }
            last = h[0] & 0x80 != 0
            pos += 4 + Int64(h[1]) << 16 + Int64(h[2]) << 8 + Int64(h[3])
            guard pos < total else { return nil }
        }
        let want = Int64(target * Double(info.rate))
        guard want > 0, want < info.samples else { return nil }
        var lo = (pos, Int64(0)), hi = (total, info.samples)
        for step in 0..<20 {
            let share = step < 3 || step % 2 == 0 ? Double(want - lo.1) / Double(max(hi.1 - lo.1, 1)) : 0.5
            let guess = lo.0 + Int64(Double(hi.0 - lo.0) * share) - window / 2
            let from = max(lo.0, min(guess, hi.0 - window))
            let frames = info.frames(in: [UInt8](try await bytes(url, from, window)), from: from, within: lo.1...hi.1)
            guard let a = frames.first, let b = frames.last else { return nil }
            if a.sample > want {
                if a.offset >= hi.0 { return nil }
                hi = (a.offset, a.sample)
            } else if b.sample + b.size <= want, from + window < total {
                if b.offset <= lo.0 { return nil }
                lo = (b.offset, b.sample)
            } else if let f = frames.last(where: { $0.sample <= want }) {
                return FlacCut(head: info.head(from: f.sample), start: f.offset, total: total, seconds: Double(f.sample) / Double(info.rate))
            }
        }
        return nil
    }

    private static func bytes(_ url: URL, _ from: Int64, _ count: Int64) async throws -> Data {
        try Task.checkCancellation()
        let r = try await Net.fetch(url, range: "bytes=\(from)-\(from + count - 1)")
        guard r.status == 206 else { throw URLError(.badServerResponse) }
        return r.body
    }

    private struct Frame {
        let offset: Int64
        let sample: Int64
        let size: Int64
    }

    private struct Info {
        let raw: [UInt8]
        let rate: Int
        let samples: Int64
        let block: Int64

        init?(_ b: [UInt8]) {
            guard b.count >= 42, Array(b[0..<4]) == Array("fLaC".utf8), b[4] & 0x7F == 0 else { return nil }
            raw = Array(b[8..<42])
            block = Int64(raw[2]) << 8 | Int64(raw[3])
            rate = Int(raw[10]) << 12 | Int(raw[11]) << 4 | Int(raw[12]) >> 4
            samples = raw[14..<18].reduce(Int64(raw[13] & 0x0F)) { $0 << 8 | Int64($1) }
            guard rate > 0, samples > 0 else { return nil }
        }

        func head(from sample: Int64) -> Data {
            var s = raw
            let left = samples - sample
            s[13] = s[13] & 0xF0 | UInt8(left >> 32 & 0x0F)
            for i in 0..<4 { s[14 + i] = UInt8(left >> (24 - 8 * Int64(i)) & 0xFF) }
            for i in 18..<34 { s[i] = 0 }
            return Data(Array("fLaC".utf8) + [0x80, 0, 0, 34] + s)
        }

        func frames(in d: [UInt8], from: Int64, within: ClosedRange<Int64>) -> [Frame] {
            var all: [Frame] = []
            var i = 0
            while i + 16 < d.count {
                if d[i] == 0xFF, d[i + 1] & 0xFE == 0xF8, let (sample, size) = header(d, i), within.contains(sample) {
                    all.append(Frame(offset: from + Int64(i), sample: sample, size: size))
                }
                i += 1
            }
            let starts = Set(all.map(\.sample)), ends = Set(all.map { $0.sample + $0.size })
            return all.filter { starts.contains($0.sample + $0.size) || ends.contains($0.sample) }
        }

        private func header(_ d: [UInt8], _ p: Int) -> (Int64, Int64)? {
            let sizeCode = d[p + 2] >> 4, rateCode = d[p + 2] & 0x0F
            guard sizeCode != 0, rateCode != 15, d[p + 3] >> 4 < 11, d[p + 3] & 1 == 0 else { return nil }
            var q = p + 4
            let lead = d[q]
            var n = Int64(lead)
            if lead >= 0x80 {
                let more = (~lead).leadingZeroBitCount - 1
                guard (1...6).contains(more) else { return nil }
                n = Int64(lead) & ((Int64(1) << (6 - more)) - 1)
                for k in 1...more {
                    guard d[q + k] & 0xC0 == 0x80 else { return nil }
                    n = n << 6 | Int64(d[q + k] & 0x3F)
                }
                q += more
            }
            q += 1
            let size: Int64
            switch sizeCode {
            case 1: size = 192
            case 2...5: size = 576 << Int64(sizeCode - 2)
            case 6:
                size = Int64(d[q]) + 1
                q += 1
            case 7:
                size = Int64(d[q]) << 8 + Int64(d[q + 1]) + 1
                q += 2
            default: size = 256 << Int64(sizeCode - 8)
            }
            q += rateCode == 12 ? 1 : rateCode > 12 ? 2 : 0
            var crc: UInt8 = 0
            for x in d[p..<q] {
                crc ^= x
                for _ in 0..<8 { crc = crc & 0x80 != 0 ? crc << 1 ^ 7 : crc << 1 }
            }
            guard crc == d[q] else { return nil }
            return (d[p + 1] & 1 == 1 ? n : n * block, size)
        }
    }
}
