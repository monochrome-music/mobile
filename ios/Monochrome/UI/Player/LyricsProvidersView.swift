import SwiftUI

struct LyricsSourcesList: View {
    let track: Track
    let onPick: (Lyrics) -> Void
    @Environment(AppModel.self) private var model
    @State private var sources: [LyricsChoice]?

    var body: some View {
        VStack(spacing: 0) {
            if let sources {
                if sources.isEmpty {
                    Text("No other lyrics found for this song.")
                        .mono(.bodySmall).foregroundStyle(Mono.faint)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 20)
                        .padding(.vertical, 10)
                }
                ForEach(sources) { s in
                    Button { pick(s) } label: {
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(s.name).mono(.titleMedium).foregroundStyle(Mono.text)
                                Text(s.detail).mono(.bodySmall).foregroundStyle(Mono.muted)
                            }
                            Spacer()
                            if s.current {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 15, weight: .bold))
                                    .foregroundStyle(Mono.text)
                            }
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 9)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(RowPressStyle())
                    .accessibilityAddTraits(s.current ? .isSelected : [])
                }
            } else {
                ProgressView()
                    .tint(Mono.muted)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 20)
            }
        }
        .task(id: track.id) {
            sources = nil
            let found = await model.data.lyricsSources(for: track)
            guard !Task.isCancelled else { return }
            sources = found
        }
    }

    private func pick(_ s: LyricsChoice) {
        guard let lyrics = model.data.useLyricsSource(s.id, trackId: track.id) else { return }
        sources = sources?.map { c in
            var c = c
            c.current = c.id == s.id
            return c
        }
        onPick(lyrics)
    }
}

struct LyricsProvidersList: View {
    @Environment(AppModel.self) private var model
    @State private var providers: [LyricsSourcePref] = []

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(providers.enumerated()), id: \.element.id) { i, p in
                HStack(spacing: 10) {
                    Text("\(i + 1)")
                        .font(.system(size: 13, weight: .semibold).monospacedDigit())
                        .foregroundStyle(Mono.faint)
                        .frame(width: 18)
                    Text(p.name).mono(.titleMedium).foregroundStyle(p.enabled ? Mono.text : Mono.faint)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    IconButton(icon: "chevron.up", size: 13, frame: 32) { move(i, -1) }
                        .disabled(i == 0).opacity(i == 0 ? 0.3 : 1)
                    IconButton(icon: "chevron.down", size: 13, frame: 32) { move(i, 1) }
                        .disabled(i == providers.count - 1).opacity(i == providers.count - 1 ? 0.3 : 1)
                    Toggle("", isOn: Binding(get: { p.enabled }, set: { on in update { $0[i].enabled = on } }))
                        .labelsHidden().toggleStyle(MonoToggleStyle())
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 6)
            }
            HStack {
                Text("Word-synced lyrics are used first, then line-synced, then plain. Your order decides between equals.")
                    .mono(.bodySmall).foregroundStyle(Mono.faint)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button("Reset") { save([]) }
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Mono.text)
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
        }
        .onAppear { providers = model.data.lyricsProviders() }
    }

    private func move(_ i: Int, _ by: Int) {
        let j = i + by
        guard providers.indices.contains(j) else { return }
        update { $0.swapAt(i, j) }
    }

    private func update(_ f: (inout [LyricsSourcePref]) -> Void) {
        var next = providers
        f(&next)
        save(next)
    }

    private func save(_ next: [LyricsSourcePref]) {
        model.data.setLyricsProviders(next)
        LyricsCache.store.removeAll()
        withAnimation(.snappy(duration: 0.2)) { providers = model.data.lyricsProviders() }
    }
}

struct LyricsProvidersScreen: View {
    var body: some View {
        ScrollView {
            LyricsProvidersList().padding(.top, 12)
        }
        .background(Mono.black)
        .nativeNav("Lyrics providers")
    }
}
