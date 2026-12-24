import SwiftUI

private let dim = Color.white.opacity(0.34)
private let gapMs: Int64 = 5_500

@MainActor
enum LyricsCache {
    static var store: [String: Lyrics] = [:]
}

private enum Entry: Identifiable {
    case line(Int, LyricLine, start: Int64, end: Int64)
    case gap(start: Int64, end: Int64)

    var id: String {
        switch self {
        case let .line(i, _, s, _): "l\(i)-\(s)"
        case let .gap(s, _): "g\(s)"
        }
    }
    var start: Int64 {
        switch self {
        case let .line(_, _, s, _), let .gap(s, _): s
        }
    }
    var end: Int64 {
        switch self {
        case let .line(_, _, _, e), let .gap(_, e): e
        }
    }
    var isGap: Bool { if case .gap = self { true } else { false } }

    static func build(_ lines: [LyricLine]) -> [Entry] {
        var out: [Entry] = []
        if let first = lines.first, first.timeMs >= gapMs { out.append(.gap(start: 0, end: first.timeMs)) }
        var sung: Int64 = 0
        for (i, line) in lines.enumerated() {
            let next = i + 1 < lines.count ? lines[i + 1].timeMs : .max
            let end = line.endMs > line.timeMs ? line.endMs : next
            out.append(.line(i, line, start: line.timeMs, end: end))
            sung = max(sung, line.endMs)
            if line.endMs > 0, next != .max, next - sung >= gapMs { out.append(.gap(start: sung, end: next)) }
        }
        return out
    }
}

private struct Live: Equatable {
    var active = -1
    var focus = -1
    var lines: Set<Int> = []
    var background: Set<Int> = []

    init() {}

    init(_ entries: [Entry], at pos: Int64) {
        let p = pos + 120
        for (i, e) in entries.enumerated() {
            guard e.start <= p else { break }
            if e.isGap && p >= e.end { continue }
            active = i
        }
        focus = active
        guard active >= 0 else { return }
        if !entries[active].isGap { lines.insert(active) }
        for i in max(0, active - 12)..<active {
            guard case let .line(_, line, _, end) = entries[i] else { continue }
            if line.words.map(\.endMs).max().map({ $0 > pos }) ?? (end > p) {
                lines.insert(i)
                if i >= active - 3 { focus = min(focus, i) }
            } else if let end = line.background.map(\.endMs).max(), end > pos {
                background.insert(i)
            }
        }
    }

    func distance(_ i: Int) -> Int {
        active < 0 ? i + 1 : lines.reduce(abs(i - active)) { min($0, abs(i - $1)) }
    }
}

struct LyricsPanel: View {
    let track: Track
    @Environment(AppModel.self) private var model
    @State private var loaded: (id: String, lyrics: Lyrics)?
    @State private var offset: Int64 = 0
    @State private var shared: SharedLyrics?
    @State private var options = false
    @State private var pendingShare: LyricsFile?
    @AppStorage("lyrics-romanize") private var romanize = false
    @AppStorage("lyrics-translate") private var translate = false
    @AppStorage("lyricsRomajiMode") private var romaji = false

    private var lyrics: Lyrics? { loaded?.id == track.id ? loaded?.lyrics : nil }

    private var hasJapanese: Bool {
        guard let lyrics else { return false }
        return Romaji.hasJapanese(track.title) || Romaji.hasJapanese(track.artistLine) || (lyrics.synced ?? lyrics.plainLines).contains { Romaji.hasJapanese($0.text) }
    }

    var body: some View {
        ZStack(alignment: .top) {
            if let lyrics {
                if let synced = lyrics.synced, !synced.isEmpty {
                    SyncedLyrics(lines: display(synced), source: lyrics.source ?? "lrc.red", offset: offset, romanize: romanize, translate: translate)
                        .id(track.id)
                } else if lyrics.plain != nil {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            if lyrics.plainLines.isEmpty {
                                Text(lyrics.plain ?? "")
                                    .font(.system(size: 22, weight: .semibold))
                                    .lineSpacing(10)
                                    .foregroundStyle(.white.opacity(0.85))
                            } else {
                                ForEach(Array(display(lyrics.plainLines).enumerated()), id: \.offset) { _, line in
                                    VStack(alignment: .leading, spacing: 4) {
                                        Text(line.text)
                                            .font(.system(size: 22, weight: .semibold))
                                            .foregroundStyle(.white.opacity(0.85))
                                        Sublines(line: line, romanize: romanize, translate: translate)
                                    }
                                }
                            }
                            if let source = lyrics.source {
                                Text("Lyrics from \(source)")
                                    .mono(.labelMedium)
                                    .foregroundStyle(.white.opacity(0.4))
                                    .padding(.top, 14)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 28)
                        .padding(.top, 56)
                        .padding(.bottom, 24)
                    }
                    .scrollIndicators(.hidden)
                } else if lyrics.instrumental {
                    MessageState(icon: "music.note", title: String(localized: "Instrumental"), message: String(localized: "Sit back and enjoy."))
                } else {
                    MessageState(icon: "quote.bubble", title: String(localized: "No lyrics for this song"), message: String(localized: "lrc.red and LRCLIB don't have this one yet."))
                }
                if lyrics.synced?.isEmpty == false || lyrics.plain != nil {
                    controls(lyrics)
                }
            } else {
                LoadingState()
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .sheet(item: $shared) { ShareSheet(items: [$0.url]).presentationDetents([.medium, .large]) }
        .sheet(isPresented: $options, onDismiss: closedOptions) {
            LyricsOptionsSheet(
                track: track,
                onPick: use,
                synced: lyrics?.synced?.isEmpty == false,
                japanese: hasJapanese,
                offset: offset,
                romaji: $romaji,
                setOffset: setOffset,
                share: { kind in
                    pendingShare = kind
                    options = false
                }
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .task(id: track.id) {
            let id = track.id
            offset = model.data.lyricsOffset(trackId: id)
            if let cached = LyricsCache.store[id] {
                loaded = (id, cached)
            } else {
                loaded = nil
                let l = await model.data.lyrics(for: track)
                guard !Task.isCancelled, id == track.id else { return }
                if l.synced != nil || l.plain != nil || l.instrumental { LyricsCache.store[id] = l }
                loaded = (id, l)
            }
            await augment()
        }
        .onChange(of: romanize) { _, on in if on { Task { await augment() } } }
        .onChange(of: translate) { _, on in if on { Task { await augment() } } }
    }

    private func controls(_ lyrics: Lyrics) -> some View {
        HStack(spacing: 8) {
            Spacer()
            LyricsChip(title: "Romanization", on: romanize) { romanize.toggle() }
            LyricsChip(title: "Translate to English", on: translate) { translate.toggle() }
            Button { options = true } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 15, weight: .bold))
                    .foregroundStyle(.white.opacity(0.85))
                    .frame(width: 34, height: 34)
                    .background(.white.opacity(0.12), in: Circle())
                    .padding(8)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(-8)
            .accessibilityLabel("Lyrics options")
        }
        .padding(.horizontal, 20)
        .padding(.top, 4)
    }

    private func display(_ lines: [LyricLine]) -> [LyricLine] {
        guard romaji else { return lines }
        return lines.map { line in
            guard Romaji.hasJapanese(line.text) || line.background.contains(where: { Romaji.hasJapanese($0.text) }) else { return line }
            var l = line
            let text = Romaji.convert(line.text)
            if !line.words.isEmpty, text != line.text {
                l.words = [LyricWord(startMs: line.words[0].startMs, endMs: line.words.last?.endMs ?? line.endMs, text: text)]
            }
            l.text = text
            l.background = line.background.map { w in
                var w = w
                let trail = w.text.hasSuffix(" ") ? " " : ""
                w.text = Romaji.convert(w.text) + trail
                return w
            }
            return l
        }
    }

    private func augment() async {
        guard let current = lyrics, current.synced != nil || current.plain != nil else { return }
        let id = track.id
        let lines = current.synced ?? current.plainLines
        var l = current
        if romanize, lines.contains(where: { $0.romanized == nil && !isLatin($0.text) }) {
            l = await model.data.romanizedLyrics(for: track)
        }
        if translate, lines.contains(where: { $0.translation == nil }) {
            l = await model.data.translatedLyrics(for: track)
        }
        guard !Task.isCancelled, id == track.id, l.synced != nil || l.plain != nil else { return }
        LyricsCache.store[id] = l
        loaded = (id, l)
    }

    private func isLatin(_ s: String) -> Bool {
        s.unicodeScalars.allSatisfy { $0.value <= 0x024F }
    }

    private func use(_ l: Lyrics) {
        LyricsCache.store[track.id] = l
        loaded = (track.id, l)
        Task { await augment() }
    }

    private func closedOptions() {
        let kind = pendingShare
        pendingShare = nil
        guard LyricsCache.store[track.id] == nil, lyrics != nil else {
            if let kind { share(kind) }
            return
        }
        let id = track.id
        Task {
            let l = await model.data.lyrics(for: track)
            guard id == track.id else { return }
            if l.synced != nil || l.plain != nil || l.instrumental { LyricsCache.store[id] = l }
            loaded = (id, l)
            if let kind { share(kind) }
            await augment()
        }
    }

    private func setOffset(_ ms: Int64) {
        offset = ms
        model.data.setLyricsOffset(ms, trackId: track.id)
    }

    private func share(_ kind: LyricsFile) {
        guard let file = model.data.exportLyrics(for: track, as: kind) else { return }
        let url = FileManager.default.temporaryDirectory.appending(path: file.filename)
        guard (try? file.content.write(to: url, atomically: true, encoding: .utf8)) != nil else { return }
        shared = SharedLyrics(url: url)
    }
}

private struct SharedLyrics: Identifiable {
    let id = UUID()
    let url: URL
}

private struct LyricsChip: View {
    let title: LocalizedStringKey
    let on: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(on ? .black : .white.opacity(0.85))
                .padding(.horizontal, 12)
                .frame(height: 34)
                .glassChip(selected: on, on: .white, off: .white.opacity(0.12))
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

private struct Sublines: View {
    let line: LyricLine
    let romanize: Bool
    let translate: Bool
    var alignEnd = false

    var body: some View {
        if romanize, let r = line.romanized, r != line.text {
            Text(r)
                .font(.system(size: 17, weight: .medium))
                .foregroundStyle(.white.opacity(0.6))
                .multilineTextAlignment(alignEnd ? .trailing : .leading)
        }
        if translate, let t = line.translation, t != line.text {
            Text(t)
                .font(.system(size: 17, weight: .medium))
                .italic()
                .foregroundStyle(.white.opacity(0.5))
                .multilineTextAlignment(alignEnd ? .trailing : .leading)
        }
    }
}

private struct SyncedLyrics: View {
    let lines: [LyricLine]
    let source: String
    let offset: Int64
    let romanize: Bool
    let translate: Bool
    @Environment(PlayerEngine.self) private var player
    @State private var entries: [Entry] = []
    @State private var live = Live()
    @State private var lastDrag: Date = .distantPast
    @State private var dragging = false
    @State private var settled = false

    private var wordSynced: Bool { lines.contains { !$0.words.isEmpty } }

    var body: some View {
        let userScrolling = dragging || Date.now.timeIntervalSince(lastDrag) < 3
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(entries.enumerated()), id: \.element.id) { i, entry in
                        switch entry {
                        case let .line(_, line, start, _):
                            LineItem(line: line, isActive: live.lines.contains(i), bgLive: live.background.contains(i), distance: userScrolling ? 0 : live.distance(i), wordSynced: wordSynced, offset: offset, romanize: romanize, translate: translate) {
                                lastDrag = .distantPast
                                player.seek(to: Double(max(start + offset, 0)))
                            }
                            .padding(.horizontal, 12)
                            .id(entry.id)
                        case let .gap(start, end):
                            GapDots(start: start, end: end, active: i == live.active, offset: offset)
                                .padding(.horizontal, 12)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .id(entry.id)
                        }
                    }
                    Text("Lyrics from \(source)")
                        .mono(.labelMedium)
                        .foregroundStyle(.white.opacity(0.4))
                        .padding(.horizontal, 24)
                        .padding(.vertical, 28)
                }
                .padding(.top, 56)
                .padding(.bottom, 360)
            }
            .scrollIndicators(.hidden)
            .mask(LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.06), .init(color: .black, location: 0.9), .init(color: .clear, location: 1)], startPoint: .top, endPoint: .bottom))
            .modifier(ScrollDragTracker(dragging: $dragging, lastDrag: $lastDrag))
            .background {
                TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !player.isPlaying)) { _ in
                    let pos = player.positionMs()
                    Color.clear
                        .onChange(of: Live(entries, at: Int64(pos) - offset), initial: true) { _, l in
                            withAnimation(.spring(ratio: 0.85, stiffness: 200)) { live = l }
                        }
                }
            }
            .onChange(of: live.focus) { _, i in scroll(proxy, to: i) }
            .onChange(of: dragging) { _, d in
                guard !d else { return }
                Task {
                    try? await Task.sleep(for: .seconds(3.05))
                    if !dragging { scroll(proxy, to: live.focus) }
                }
            }
        }
        .onAppear { if entries.isEmpty { entries = Entry.build(lines) } }
        .onChange(of: lines) { _, l in entries = Entry.build(l) }
    }

    private func scroll(_ proxy: ScrollViewProxy, to index: Int) {
        guard index >= 0, index < entries.count, !dragging, Date.now.timeIntervalSince(lastDrag) >= 3 else { return }
        let id = entries[index].id
        if !settled {
            settled = true
            proxy.scrollTo(id, anchor: UnitPoint(x: 0.5, y: 0.24))
        } else {
            withAnimation(.spring(ratio: 1, stiffness: 90)) {
                proxy.scrollTo(id, anchor: UnitPoint(x: 0.5, y: 0.24))
            }
        }
    }
}

private struct ScrollDragTracker: ViewModifier {
    @Binding var dragging: Bool
    @Binding var lastDrag: Date

    func body(content: Content) -> some View {
        if #available(iOS 18.0, *) {
            content.onScrollPhaseChange { _, phase in
                let interacting = phase == .interacting || phase == .decelerating
                if interacting { lastDrag = .now }
                if dragging != interacting { dragging = interacting }
            }
        } else {
            content.simultaneousGesture(
                DragGesture(minimumDistance: 8)
                    .onChanged { _ in
                        lastDrag = .now
                        if !dragging { dragging = true }
                    }
                    .onEnded { _ in
                        lastDrag = .now
                        dragging = false
                    }
            )
        }
    }
}

private struct LineItem: View {
    let line: LyricLine
    let isActive: Bool
    var bgLive = false
    let distance: Int
    let wordSynced: Bool
    let offset: Int64
    let romanize: Bool
    let translate: Bool
    let onTap: () -> Void
    @Environment(PlayerEngine.self) private var player

    var body: some View {
        let fade = isActive || distance == 0 ? 1 : 0.75 - Double(min(distance, 4)) * 0.1
        TimelineView(.animation(minimumInterval: 1.0 / 60, paused: !((isActive || bgLive) && player.isPlaying))) { _ in
            let pos = player.positionMs() - Double(offset)
            VStack(alignment: line.alignEnd ? .trailing : .leading, spacing: 6) {
                if !line.words.isEmpty {
                    WordFlow(words: line.words, size: 30, weight: .bold, tracking: -0.4, lineHeight: 38, alignEnd: line.alignEnd, lit: isActive, pos: pos)
                } else if !line.text.trimmingCharacters(in: .whitespaces).isEmpty {
                    Text(line.text)
                        .font(.system(size: 30, weight: .bold))
                        .tracking(-0.4)
                        .lineSpacing(4)
                        .foregroundStyle(isActive ? .white : wordSynced ? dim : .white.opacity(0.4))
                        .animation(.easeInOut(duration: 0.4), value: isActive)
                        .multilineTextAlignment(line.alignEnd ? .trailing : .leading)
                }
                if !line.background.isEmpty {
                    WordFlow(words: line.background, size: 20, weight: .semibold, tracking: 0, lineHeight: 26, alignEnd: line.alignEnd, lit: isActive || bgLive, pos: pos, litScale: 0.85)
                }
                Sublines(line: line, romanize: romanize, translate: translate, alignEnd: line.alignEnd)
            }
        }
        .frame(maxWidth: .infinity, alignment: line.alignEnd ? .trailing : .leading)
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .contentShape(RoundedRectangle(cornerRadius: 14))
        .onTapGesture(perform: onTap)
        .scaleEffect(isActive ? 1 : 0.95, anchor: line.alignEnd ? .trailing : .leading)
        .opacity(fade)
        .animation(.easeInOut(duration: 0.45), value: fade)
    }
}

private struct WordFlow: View {
    let words: [LyricWord]
    let size: CGFloat
    let weight: Font.Weight
    let tracking: CGFloat
    let lineHeight: CGFloat
    let alignEnd: Bool
    let lit: Bool
    let pos: Double
    var litScale: Double = 1
    @Environment(\.layoutDirection) private var screen

    var body: some View {
        let reading = readingDirection
        FlowLayout(alignEnd: alignEnd == (reading == screen), lineHeight: lineHeight) {
            ForEach(Array(groups.enumerated()), id: \.offset) { _, group in
                HStack(spacing: 0) {
                    ForEach(Array(group.enumerated()), id: \.offset) { _, w in
                        LitWord(word: w, font: .system(size: size, weight: weight), tracking: tracking, lit: lit, litScale: litScale, pos: pos)
                    }
                }
            }
        }
        .environment(\.layoutDirection, reading)
    }

    private var readingDirection: LayoutDirection {
        for w in words {
            for c in w.text.unicodeScalars where c.properties.isAlphabetic {
                switch c.value {
                case 0x0590...0x08FF, 0xFB1D...0xFDFF, 0xFE70...0xFEFF: return .rightToLeft
                default: return .leftToRight
                }
            }
        }
        return screen
    }

    private var groups: [[LyricWord]] {
        var out: [[LyricWord]] = []
        var cur: [LyricWord] = []
        for w in words {
            cur.append(w)
            if w.text.hasSuffix(" ") {
                out.append(cur)
                cur = []
            }
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }
}

private struct LitWord: View {
    let word: LyricWord
    let font: Font
    let tracking: CGFloat
    let lit: Bool
    let litScale: Double
    let pos: Double
    @Environment(\.layoutDirection) private var reading

    var body: some View {
        let span = Double(max(word.endMs - word.startMs, 1))
        let p = min(max((pos - Double(word.startMs)) / span, 0), 1)
        let label = Text(word.text).font(font).tracking(tracking)
        label
            .foregroundStyle(dim)
            .overlay {
                label
                    .foregroundStyle(.white)
                    .mask {
                        GeometryReader { g in
                            let edge: CGFloat = 22
                            let x = (g.size.width + edge) * p
                            LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)
                                .frame(width: edge)
                                .offset(x: x - edge)
                                .background(alignment: .leading) {
                                    Rectangle().frame(width: max(0, x - edge))
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .environment(\.layoutDirection, .leftToRight)
                        .scaleEffect(x: reading == .rightToLeft ? -1 : 1)
                    }
                    .opacity(lit ? litScale : 0)
                    .animation(.easeOut(duration: lit ? 0.12 : 0.6), value: lit)
            }
            .offset(y: lit ? -2.5 * p : 0)
            .animation(.easeOut(duration: 0.3), value: lit)
    }
}

struct FlowLayout: Layout {
    var alignEnd = false
    var lineHeight: CGFloat = 0
    var spacing: CGFloat = 0

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        let width = rows.map(\.width).max() ?? 0
        let height = rows.reduce(0) { $0 + $1.height }
        return CGSize(width: proposal.width.map { min($0, width) } ?? width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(width: bounds.width, subviews: subviews) {
            var x = alignEnd ? bounds.maxX - row.width : bounds.minX
            for i in row.items {
                let size = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (row.height - size.height) / 2), proposal: .unspecified)
                x += size.width + spacing
            }
            y += row.height
        }
    }

    private struct Row {
        var items: [Int] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var row = Row()
        for (i, s) in subviews.enumerated() {
            let size = s.sizeThatFits(.unspecified)
            if !row.items.isEmpty, row.width + spacing + size.width > width {
                rows.append(row)
                row = Row()
            }
            row.width += (row.items.isEmpty ? 0 : spacing) + size.width
            row.height = max(row.height, size.height, lineHeight)
            row.items.append(i)
        }
        if !row.items.isEmpty { rows.append(row) }
        return rows
    }
}

private struct GapDots: View {
    let start: Int64
    let end: Int64
    let active: Bool
    let offset: Int64
    @Environment(PlayerEngine.self) private var player

    var body: some View {
        if active {
            TimelineView(.animation(paused: !player.isPlaying)) { _ in
                let pos = player.positionMs() - Double(offset)
                let p = min(max((pos - Double(start)) / Double(max(end - start, 1)), 0), 1)
                let breathe = 1 + 0.12 * sin(pos / 260)
                HStack(spacing: 10) {
                    ForEach(0..<3, id: \.self) { i in
                        let local = min(max(p * 3 - Double(i), 0), 1)
                        Circle()
                            .fill(.white)
                            .frame(width: 14, height: 14)
                            .opacity(0.3 + 0.7 * local)
                            .scaleEffect(breathe * (0.85 + 0.15 * local))
                    }
                }
                .padding(18)
            }
            .transition(.opacity.animation(.easeInOut(duration: 0.3)).combined(with: .scale(scale: 0.5, anchor: .leading)))
        }
    }
}

private struct LyricsOptionsSheet: View {
    let track: Track
    let onPick: (Lyrics) -> Void
    let synced: Bool
    let japanese: Bool
    let offset: Int64
    @Binding var romaji: Bool
    let setOffset: (Int64) -> Void
    let share: (LyricsFile) -> Void

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    title("Switch provider")
                    LyricsSourcesList(track: track, onPick: onPick)
                    if synced {
                        title("Sync offset")
                        HStack(spacing: 10) {
                            pill("minus") { setOffset(offset - 500) }
                            Text(String(format: "%+.1fs", Double(offset) / 1000))
                                .font(.system(size: 17, weight: .semibold).monospacedDigit())
                                .foregroundStyle(Mono.text)
                                .frame(minWidth: 70)
                            pill("plus") { setOffset(offset + 500) }
                            Spacer()
                            Button("Reset") { setOffset(0) }
                                .font(.system(size: 14, weight: .semibold))
                                .foregroundStyle(Mono.text)
                                .disabled(offset == 0)
                                .opacity(offset == 0 ? 0.4 : 1)
                        }
                        .padding(.horizontal, 20)
                        .padding(.bottom, 8)
                    }
                    if japanese {
                        HStack {
                            Text("Romaji lyrics").mono(.titleMedium).foregroundStyle(Mono.text)
                            Spacer()
                            Toggle("", isOn: $romaji).labelsHidden().toggleStyle(MonoToggleStyle())
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                    }
                    title("Download")
                    ScrollView(.horizontal) {
                        HStack(spacing: 10) {
                            if synced {
                                action("Share TTML", "text.word.spacing") { share(.ttml) }
                                action("Share LRC", "square.and.arrow.up") { share(.lrc) }
                            }
                            action("Share text", "doc.plaintext") { share(.plain) }
                        }
                        .padding(.horizontal, 20)
                    }
                    .scrollIndicators(.hidden)
                    title("Provider order")
                    LyricsProvidersList()
                }
                .padding(.bottom, 20)
            }
            .background(Mono.raised)
            .navigationTitle("Lyrics options")
            .navigationBarTitleDisplayMode(.inline)
        }
    }

    private func title(_ t: LocalizedStringKey) -> some View {
        Text(t)
            .textCase(.uppercase)
            .mono(.labelSmall)
            .tracking(0.8)
            .foregroundStyle(Mono.muted)
            .padding(.horizontal, 20)
            .padding(.top, 18)
            .padding(.bottom, 8)
    }

    private func pill(_ icon: String, _ f: @escaping () -> Void) -> some View {
        Button(action: f) {
            Image(systemName: icon)
                .font(.system(size: 14, weight: .bold))
                .foregroundStyle(Mono.text)
                .frame(width: 40, height: 34)
                .background(Mono.elevated, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private func action(_ t: LocalizedStringKey, _ icon: String, _ f: @escaping () -> Void) -> some View {
        Button(action: f) {
            Label(t, systemImage: icon)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(Mono.text)
                .lineLimit(1)
                .fixedSize()
                .padding(.horizontal, 14)
                .frame(height: 36)
                .background(Mono.elevated, in: Capsule())
        }
        .buttonStyle(.plain)
    }
}
