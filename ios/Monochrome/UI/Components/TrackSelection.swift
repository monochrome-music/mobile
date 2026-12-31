import SwiftUI

@MainActor
@Observable
final class TrackSelection {
    static let shared = TrackSelection()

    private(set) var scope: String?
    private(set) var tracks: [Track] = []
    private var lists: [String: [Track]] = [:]

    var active: Bool { scope != nil }

    var canSelectAll: Bool {
        guard let scope, let list = lists[scope] else { return false }
        let picked = Set(tracks.map(\.id))
        return list.contains { !picked.contains($0.id) }
    }

    func offer(_ list: [Track], in scope: String) { lists[scope] = list }

    func selectAll() {
        guard let scope, let list = lists[scope] else { return }
        var seen = Set<String>()
        tracks = (list + tracks).filter { seen.insert($0.id).inserted }
    }

    func contains(_ track: Track) -> Bool { tracks.contains { $0.id == track.id } }

    func begin(_ scope: String, with track: Track) {
        UIImpactFeedbackGenerator(style: .medium).impactOccurred()
        withAnimation(.easeOut(duration: 0.2)) {
            self.scope = scope
            tracks = [track]
        }
    }

    func toggle(_ track: Track) {
        if let i = tracks.firstIndex(where: { $0.id == track.id }) {
            tracks.remove(at: i)
            if tracks.isEmpty { clear() }
        } else {
            tracks.append(track)
        }
    }

    func clear() {
        withAnimation(.easeOut(duration: 0.2)) {
            scope = nil
            tracks = []
        }
    }

    func end(_ scope: String) {
        if self.scope == scope { clear() }
    }
}

extension View {
    func trackSelectable(_ scope: String, _ tracks: [Track]) -> some View {
        environment(\.selectionScope, scope)
            .onAppear { TrackSelection.shared.offer(tracks, in: scope) }
            .onChange(of: tracks) { _, list in TrackSelection.shared.offer(list, in: scope) }
            .onDisappear { TrackSelection.shared.end(scope) }
    }
}

struct SelectionMark: View {
    let on: Bool

    var body: some View {
        Image(systemName: on ? "checkmark.circle.fill" : "circle")
            .font(.system(size: 22))
            .foregroundStyle(on ? Mono.text : Mono.muted)
            .frame(width: 44, height: 44)
    }
}

struct SelectionBar: View {
    @Environment(PlayerEngine.self) private var player
    @Environment(LibraryStore.self) private var library
    @Environment(DownloadStore.self) private var downloads
    @Environment(Router.self) private var router
    private var selection: TrackSelection { .shared }

    var body: some View {
        if selection.active {
            let tracks = selection.tracks
            let liked = allLiked(tracks)
            VStack(spacing: 8) {
                HStack {
                    Text("\(tracks.count) selected").mono(.titleMedium).foregroundStyle(Mono.text)
                    Spacer()
                    if selection.canSelectAll {
                        Button("Select all") { selection.selectAll() }
                            .font(ThemeLook.fixed(size: 14, weight: .semibold))
                            .foregroundStyle(Mono.text)
                            .padding(.trailing, 12)
                    }
                    Button("Clear") { selection.clear() }
                        .font(ThemeLook.fixed(size: 14, weight: .semibold))
                        .foregroundStyle(Mono.muted)
                }
                HStack(spacing: 0) {
                    item("play.fill", "Play") {
                        player.play(tracks)
                    }
                    item("text.badge.plus", "Add to queue") {
                        if player.blocked { return }
                        player.addToQueue(tracks)
                        router.showToast(String(localized: "Added \(tracks.count) tracks to queue"))
                    }
                    item("plus.circle", "Add to playlist") {
                        router.addToPlaylist = tracks
                    }
                    item("arrow.down.circle", "Download") {
                        downloads.download(tracks)
                        router.showToast(String(localized: "Downloading \(tracks.count) tracks"))
                    }
                    item(liked ? "heart.fill" : "heart", liked ? "Unlike" : "Like") {
                        library.setLiked(tracks, !liked)
                        router.showToast(liked ? String(localized: "Removed from Liked Songs") : String(localized: "Added to Liked Songs"))
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .glassPanel(radius: 20, fallback: Mono.raised)
            .padding(.horizontal, 8)
            .padding(.bottom, 6)
            .transition(.move(edge: .bottom).combined(with: .opacity))
            .onChange(of: router.tab) { selection.clear() }
        }
    }

    private func allLiked(_ tracks: [Track]) -> Bool {
        !tracks.isEmpty && library.likedIds.isSuperset(of: tracks.map(\.id))
    }

    private func item(_ icon: String, _ label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button {
            action()
            selection.clear()
        } label: {
            VStack(spacing: 4) {
                Image(systemName: icon).font(.system(size: 18)).foregroundStyle(Mono.text)
                Text(label).mono(.labelSmall).foregroundStyle(Mono.muted).lineLimit(1).minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 4)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}
