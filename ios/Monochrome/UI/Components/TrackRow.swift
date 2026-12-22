import SwiftUI

enum TrackLead {
    case art
    case number(Int)
    case none
}

struct TrackRow: View {
    let track: Track
    var lead: TrackLead = .art
    var showArtist = true
    var showDuration = false
    let onTap: () -> Void

    @Environment(PlayerEngine.self) private var player
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(DownloadStore.self) private var downloads
    @Environment(\.accent) private var accent
    @Environment(\.playlistSlot) private var slot
    @Environment(\.selectionScope) private var scope

    var body: some View {
        let current = player.currentTrack?.id == track.id
        let liked = library.isLiked(track.id)
        let playable = downloads.canPlay(track)
        let selecting = scope != nil && TrackSelection.shared.scope == scope
        HStack(spacing: 0) {
            switch lead {
            case .art:
                Artwork(url: track.cover, radius: 4, pixels: 144).frame(width: 48, height: 48).padding(.trailing, 12)
            case .number(let n):
                ZStack {
                    if current {
                        EqualizerBars(playing: player.isPlaying, color: accent)
                    } else {
                        Text(verbatim: "\(n)").mono(.bodyMedium).foregroundStyle(Mono.muted).monospacedDigit()
                    }
                }
                .frame(width: 28)
                .padding(.trailing, 12)
            case .none:
                EmptyView()
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(track.title)
                    .mono(.titleMedium)
                    .foregroundStyle(current ? accent : Mono.text)
                    .lineLimit(1)
                HStack(spacing: 0) {
                    if current, case .art = lead {
                        EqualizerBars(playing: player.isPlaying, color: accent, size: 12).padding(.trailing, 6)
                    }
                    if track.explicit { ExplicitBadge() }
                    if liked {
                        Image(systemName: "heart.fill").font(.system(size: 11)).foregroundStyle(accent).padding(.trailing, 5)
                    }
                    DownloadMark(trackId: track.id, size: 12)
                    Text(subtitle).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            if selecting {
                SelectionMark(on: TrackSelection.shared.contains(track))
            } else {
                IconButton(icon: "ellipsis", size: 17, color: Mono.muted) { openMenu() }
            }
        }
        .padding(.leading, 20)
        .padding(.trailing, 4)
        .padding(.vertical, ThemeLook.space(7))
        .contentShape(Rectangle())
        .opacity(playable || selecting ? 1 : 0.4)
        .onTapGesture { if selecting { TrackSelection.shared.toggle(track) } else if playable { onTap() } }
        .onLongPressGesture(minimumDuration: 0.4) {
            if let scope, !selecting {
                TrackSelection.shared.begin(scope, with: track)
            } else if !selecting {
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
                openMenu()
            }
        }
    }

    private func openMenu() {
        MenuStore.shared.slot = slot
        router.trackMenu = track
    }

    private var subtitle: String {
        var parts: [String] = []
        if showArtist { parts.append(track.artistLine) }
        if showDuration { parts.append(formatDuration(track.durationMs)) }
        return parts.joined(separator: " · ")
    }
}
