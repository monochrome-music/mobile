import SwiftUI

struct SeekBar: View {
    @Environment(PlayerEngine.self) private var player
    @State private var dragFraction: Double?

    var body: some View {
        TimelineView(.animation(minimumInterval: nil, paused: !player.isPlaying || dragFraction != nil)) { _ in
            let duration = Double(max(player.durationMs, 1))
            let pos = dragFraction.map { $0 * duration } ?? player.positionMs()
            let fraction = min(max(pos / duration, 0), 1)
            let buffered = min(Double(player.bufferedMs) / duration, 1)
            VStack(spacing: 2) {
                bar(fraction: fraction, buffered: buffered)
                    .environment(\.layoutDirection, .leftToRight)
                ZStack {
                    HStack {
                        Text(formatDuration(Int64(pos))).monospacedDigit()
                        Spacer()
                        Text("-" + formatDuration(Int64(max(0, duration - pos)))).monospacedDigit()
                    }
                    .mono(.labelMedium)
                    .foregroundStyle(Mono.muted)
                    .environment(\.layoutDirection, .leftToRight)
                    QualityBadge()
                }
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 4)
        }
    }

    private func bar(fraction: Double, buffered: Double) -> some View {
        let dragging = dragFraction != nil
        let h: CGFloat = dragging ? 7 : 4
        let thumb: CGFloat = dragging ? 18 : 12
        return GeometryReader { g in
            let w = g.size.width
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.18)).frame(height: h)
                Capsule().fill(.white.opacity(0.28)).frame(width: w * buffered, height: h)
                Capsule().fill(.white).frame(width: max(h, w * fraction), height: h)
                Circle().fill(.white).frame(width: thumb, height: thumb)
                    .themedShadow(color: .black.opacity(0.25), radius: 3)
                    .offset(x: w * fraction - thumb / 2)
            }
            .frame(maxHeight: .infinity)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { v in
                        withAnimation(.spring(ratio: 0.8, stiffness: 600)) {
                            dragFraction = min(max(v.location.x / w, 0), 1)
                        }
                    }
                    .onEnded { v in
                        let f = min(max(v.location.x / w, 0), 1)
                        player.seek(to: f * Double(player.durationMs))
                        withAnimation(.spring(ratio: 0.8, stiffness: 600)) { dragFraction = nil }
                    }
            )
        }
        .frame(height: 28)
    }
}

struct QualityBadge: View {
    @Environment(PlayerEngine.self) private var player
    @State private var open = false

    var body: some View {
        if let label {
            Button {
                withAnimation(.spring(ratio: 0.72, stiffness: 520)) { open.toggle() }
            } label: {
                Text(label)
                    .mono(.labelSmall)
                    .foregroundStyle(.white.opacity(0.8))
                    .padding(.horizontal, 7)
                    .padding(.vertical, 3)
                    .background(.white.opacity(open ? 0.24 : 0.12), in: RoundedRectangle(cornerRadius: 4))
                    .animation(.easeOut(duration: 0.22), value: open)
            }
            .buttonStyle(.plain)
            .overlay(alignment: .bottom) {
                ZStack {
                    if open {
                        Popover(rows: rows)
                            .transition(.asymmetric(
                                insertion: .opacity.animation(.easeOut(duration: 0.18))
                                    .combined(with: .scale(scale: 0.82, anchor: .bottom).animation(.spring(ratio: 0.72, stiffness: 520)))
                                    .combined(with: .offset(y: 16).animation(.spring(ratio: 0.8, stiffness: 420))),
                                removal: .opacity.animation(.easeIn(duration: 0.14))
                                    .combined(with: .scale(scale: 0.9, anchor: .bottom).animation(.easeIn(duration: 0.16)))
                            ))
                    }
                }
                .fixedSize()
                .offset(y: -30)
                .allowsHitTesting(open)
            }
            .background {
                if open {
                    Color.black.opacity(0.001)
                        .frame(width: 4000, height: 4000)
                        .onTapGesture { withAnimation(.easeIn(duration: 0.15)) { open = false } }
                }
            }
            .zIndex(10)
            .onChange(of: player.currentTrack?.id) { _, _ in open = false }
        }
    }

    private var label: String? {
        if let p = player.probe { return p.label }
        guard let s = player.stream else { return nil }
        if s.lossless { return s.format.uppercased() == "PCM" ? "PCM" : "FLAC" }
        return s.bitrate.map { "\(s.format.uppercased()) \($0)" } ?? "…"
    }

    private var rows: [(String, String)] {
        player.probe?.details(excluded: player.stream?.excluded ?? 0, choice: player.stream?.choice) ?? [(String(localized: "Source"), player.stream?.choice?.label ?? String(localized: "Auto")), (String(localized: "Format"), String(localized: "Checking…"))]
    }
}

private struct Popover: View {
    let rows: [(String, String)]
    @State private var shown = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(rows.enumerated()), id: \.offset) { i, row in
                HStack {
                    Text(row.0).foregroundStyle(.white.opacity(0.55))
                    Spacer()
                    Text(row.1).foregroundStyle(.white)
                }
                .mono(.bodySmall)
                .padding(.vertical, 3)
                .opacity(shown ? 1 : 0)
                .offset(y: shown ? 0 : 10)
                .animation(.easeOut(duration: 0.2).delay(0.04 + Double(i) * 0.028), value: shown)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(width: 230)
        .background(Color(hex: 0x1A1A1A, alpha: 0.94), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .themedShadow(color: .black.opacity(0.4), radius: 16, y: 6)
        .onAppear { shown = true }
    }
}
