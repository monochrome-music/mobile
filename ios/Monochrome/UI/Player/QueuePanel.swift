import SwiftUI

private struct QueueGroup: Identifiable {
    let id: String
    let title: String
    let source: QueueSource
    var start: Int
    var rows: [QueueItem]
}

struct QueuePanel: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(LibraryStore.self) private var library

    var body: some View {
        let groups = buildGroups()
        let hasAuto = groups.contains { $0.source == .auto }
        List {
            QueueActions()
            ForEach(groups) { group in
                Section {
                    ForEach(group.rows) { item in
                        QueueRow(track: item.track, canDrag: !player.shuffle)
                            .contentShape(Rectangle())
                            .onTapGesture { if let i = index(of: item) { player.skipTo(i) } }
                            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                                Button(role: .destructive) {
                                    if let i = index(of: item) { withAnimation { player.remove(i) } }
                                } label: {
                                    Label("Remove", systemImage: "trash")
                                }
                                .tint(Color(hex: 0x8E2A2A))
                            }
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    .onMove(perform: player.shuffle ? nil : { from, to in move(group, from, to) })
                } header: {
                    header(title: group.title, source: group.source)
                }
            }
            if player.radioLoading {
                RadioLoadingLabel().padding(.horizontal, 24).padding(.vertical, 12)
                    .listRowInsets(EdgeInsets()).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            if !hasAuto, player.radio == nil {
                Section {
                    if !library.state.autoplay {
                        Text("Turn on to keep the music going with similar songs when your queue ends.")
                            .mono(.bodyMedium)
                            .foregroundStyle(.white.opacity(0.5))
                            .padding(.horizontal, 24)
                            .padding(.vertical, 4)
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                } header: {
                    header(title: String(localized: "Autoplay"), source: .auto)
                }
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .environment(\.defaultMinListRowHeight, 0)
        .environment(\.defaultMinListHeaderHeight, 0)
        .contentMargins(.bottom, 16, for: .scrollContent)
        .animation(.spring(ratio: 0.9, stiffness: 400), value: library.state.autoplay)
    }

    private func index(of item: QueueItem) -> Int? {
        player.items.firstIndex { $0.id == item.id }
    }

    private func move(_ group: QueueGroup, _ from: IndexSet, _ to: Int) {
        guard let src = from.first else { return }
        let dest = to > src ? to - 1 : to
        guard dest != src else { return }
        player.move(from: group.start + src, to: group.start + dest)
    }

    private func buildGroups() -> [QueueGroup] {
        var out: [QueueGroup] = []
        var lastKey: String?
        for (offset, item) in player.upcoming {
            let key = "\(item.source)|\(item.source == .context ? item.from ?? "" : "")"
            if key != lastKey {
                let title = switch item.source {
                case .queue: String(localized: "Next in queue")
                case .context: item.from.map { String(localized: "Next from \($0)") } ?? (player.shuffle ? String(localized: "Up next · Shuffling") : String(localized: "Up next"))
                case .auto: player.radio?.name ?? String(localized: "Autoplay")
                }
                out.append(QueueGroup(id: "h-\(out.count)-\(item.source)", title: title, source: item.source, start: offset, rows: []))
                lastKey = key
            }
            out[out.count - 1].rows.append(item)
        }
        return out
    }

    private func header(title: String, source: QueueSource) -> some View {
        HStack(spacing: 8) {
            if source == .auto {
                Image(systemName: "sparkles").font(.system(size: 16, weight: .medium)).foregroundStyle(.white.opacity(0.8))
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(title).mono(.titleMedium).foregroundStyle(.white).lineLimit(1)
                if source == .auto {
                    Text(player.radio == nil ? "Similar to what you're playing" as LocalizedStringKey : "Infinite radio").mono(.bodySmall).foregroundStyle(.white.opacity(0.55))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            switch source {
            case .queue:
                Button("Clear") { withAnimation { player.clearQueue() } }
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(.white.opacity(0.8))
                    .padding(.horizontal, 12)
                    .frame(height: 36)
            case .auto where player.radio != nil:
                EmptyView()
            case .auto:
                Toggle("Autoplay", isOn: Binding(get: { library.state.autoplay }, set: { on in withAnimation { player.setAutoplay(on) } }))
                    .labelsHidden()
                    .toggleStyle(MonoToggleStyle())
            case .context:
                EmptyView()
            }
        }
        .padding(.leading, 24)
        .padding(.trailing, 12)
        .padding(.top, 18)
        .padding(.bottom, 6)
        .listRowInsets(EdgeInsets())
        .textCase(nil)
    }
}

private struct QueueRow: View {
    let track: Track
    let canDrag: Bool

    var body: some View {
        HStack(spacing: 12) {
            Artwork(url: track.cover, radius: 4, pixels: 160)
                .frame(width: 46, height: 46)
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).mono(.titleSmall).foregroundStyle(.white).lineLimit(1)
                HStack(spacing: 0) {
                    if track.explicit { ExplicitBadge() }
                    Text(track.artistLine).mono(.bodySmall).foregroundStyle(.white.opacity(0.6)).lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if canDrag {
                Image(systemName: "line.3.horizontal")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(.white.opacity(0.5))
                    .frame(width: 48, height: 48)
            }
        }
        .padding(.leading, 24)
        .padding(.trailing, 4)
        .padding(.vertical, 6)
        .opacity(MenuStore.shared.hides(track) ? 0.4 : 1)
    }
}
