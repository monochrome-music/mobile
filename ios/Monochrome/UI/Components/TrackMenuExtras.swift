import SwiftUI
import UIKit

struct TrackMenuExtras: View {
    let track: Track
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var slot = MenuStore.shared.slot
    @State private var info = false
    private var menu: MenuStore { .shared }

    var body: some View {
        VStack(spacing: 0) {
            SheetAction(icon: "link", label: String(localized: "Copy link")) {
                UIPasteboard.general.string = MenuStore.link("track", track.id).absoluteString
                router.showToast(String(localized: "Link copied to clipboard!"))
                dismiss()
            }
            SheetAction(icon: "info.circle", label: String(localized: "Track info")) { info = true }
            if let slot, library.playlist(slot.id)?.tracks[safe: slot.index]?.track.id == track.id {
                SheetAction(icon: "minus.circle", label: String(localized: "Remove from playlist")) {
                    library.removeTrack(slot.id, track.id, at: slot.index)
                    router.showToast(String(localized: "Removed from playlist"))
                    dismiss()
                }
            }
            SheetAction(icon: "nosign", label: menu.isBlocked(track: track.id) ? String(localized: "Unblock track") : String(localized: "Block track")) {
                router.showToast(menu.toggleBlock(track))
                dismiss()
            }
            if let albumId = track.albumId {
                SheetAction(icon: "nosign", label: menu.isBlocked(album: albumId) ? String(localized: "Unblock album") : String(localized: "Block album")) {
                    router.showToast(menu.toggleBlock(Album(id: albumId, title: track.albumTitle ?? String(localized: "Unknown Album"), artists: track.artists, artwork: track.artwork)))
                    dismiss()
                }
            }
            if let artist = track.artists.first(where: { !$0.id.isEmpty }) {
                SheetAction(icon: "nosign", label: menu.isBlocked(artist: artist.id) ? String(localized: "Unblock artist") : String(localized: "Block artist")) {
                    router.showToast(menu.toggleBlock(artist: artist))
                    dismiss()
                }
            }
        }
        .onDisappear { MenuStore.shared.slot = nil }
        .sheet(isPresented: $info) { TrackInfoSheet(track: track) }
    }
}

extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}

private struct MenuSheet: ViewModifier {
    @State private var height: CGFloat = 300

    func body(content: Content) -> some View {
        ScrollView {
            content
                .fixedSize(horizontal: false, vertical: true)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height = $0 }
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.height(height)])
        .presentationDragIndicator(.visible)
        .sheetChrome()
    }
}

extension View {
    func menuSheet() -> some View { modifier(MenuSheet()) }
}

struct TrackInfoSheet: View {
    let track: Track
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @State private var page: AlbumPage?

    var body: some View {
        let album = page?.album
        let full = page?.tracks.first { $0.id == track.id } ?? track
        VStack(alignment: .leading, spacing: 0) {
            Text(track.title).mono(.titleLarge).foregroundStyle(Mono.text)
                .padding(.horizontal, 20).padding(.top, 24).padding(.bottom, 12)
            row("Title", track.title)
            row("Artist", track.artistLine)
            row("Album", track.albumTitle ?? album?.title ?? String(localized: "Unknown"))
            if let a = album?.artistLine, album?.artists.isEmpty == false { row("Album Artist", a) }
            if let n = full.trackNumber { row("Track Number", n.formatted()) }
            if let n = full.discNumber { row("Disc Number", n.formatted()) }
            row("Duration", formatDuration(track.durationMs))
            row("Release Date", album?.releaseDate.map(dateLabel) ?? String(localized: "Unknown"))
            row("Explicit", track.explicit ? String(localized: "Yes") : String(localized: "No"))
            row("Quality", quality)
            row("Track ID", track.id)
            if let id = track.albumId { row("Album ID", id) }
            Color.clear.frame(height: 16)
        }
        .menuSheet()
        .task {
            guard let id = track.albumId else { return }
            page = try? await model.data.album(id)
        }
    }

    private var quality: String {
        guard player.currentTrack?.id == track.id, let s = player.stream else { return library.state.quality.label }
        var parts = [s.quality.label, s.format.uppercased()]
        if let b = s.bitrate { parts.append(String(localized: "\(b) kbps")) }
        return parts.joined(separator: " · ")
    }

    private func dateLabel(_ raw: String) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd"
        guard let d = f.date(from: String(raw.prefix(10))) else { return raw }
        return d.formatted(date: .long, time: .omitted)
    }

    private func row(_ label: LocalizedStringKey, _ value: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(label).mono(.bodyMedium).foregroundStyle(Mono.muted).frame(width: 110, alignment: .leading)
            Text(value).mono(.bodyMedium).foregroundStyle(Mono.text).textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }
}

enum EntityTarget {
    case album(Album)
    case artist(Artist)

    var kind: String {
        switch self {
        case .album: "album"
        case .artist: "artist"
        }
    }

    var id: String {
        switch self {
        case .album(let a): a.id
        case .artist(let a): a.id
        }
    }

    var name: String {
        switch self {
        case .album(let a): a.title
        case .artist(let a): a.name
        }
    }

    var cover: String? {
        switch self {
        case .album(let a): a.artwork
        case .artist(let a): a.avatar
        }
    }
}

struct MoreButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "ellipsis")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 36, height: 36)
                .glassCircle(fallback: Color.black.opacity(0.35))
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle(scale: 0.9))
        .accessibilityLabel("More options")
        .padding(.horizontal, 8)
        .frame(height: 56)
    }
}

struct EntityMenuButton: View {
    let target: EntityTarget
    @State private var open = false

    var body: some View {
        MoreButton { open = true }
            .sheet(isPresented: $open) { EntityMenuSheet(target: target) }
    }
}

struct EntityMenuSheet: View {
    let target: EntityTarget
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    private var menu: MenuStore { .shared }

    var body: some View {
        let url = MenuStore.link(target.kind, target.id)
        let pinned = menu.isPinned(target.kind, target.id)
        VStack(spacing: 0) {
            SheetHeader(artwork: AnyView(Artwork(url: CoverStore.shared.display(target.cover, album: target.kind == "album" ? target.id : nil), radius: 4, circle: target.kind == "artist", pixels: 160).frame(width: 52, height: 52)), title: target.name, subtitle: target.kind == "album" ? String(localized: "Album") : String(localized: "Artist"))
                .padding(.top, 8)
            Divider().overlay(Mono.line)
            Color.clear.frame(height: 6)
            ShareLink(item: url) {
                HStack(spacing: 18) {
                    Image(systemName: "square.and.arrow.up").font(.system(size: 19)).foregroundStyle(Mono.muted).frame(width: 24)
                    Text("Share").mono(.bodyLarge).foregroundStyle(Mono.text)
                    Spacer()
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
                .contentShape(Rectangle())
            }
            .buttonStyle(RowPressStyle())
            SheetAction(icon: "link", label: String(localized: "Copy link")) {
                UIPasteboard.general.string = url.absoluteString
                router.showToast(String(localized: "Link copied to clipboard!"))
                dismiss()
            }
            SheetAction(icon: pinned ? "pin.slash" : "pin", label: pinned ? String(localized: "Unpin") : String(localized: "Pin")) {
                let on = menu.togglePin(target.kind, id: target.id, name: target.name, cover: target.cover)
                router.showToast(on ? String(localized: "Pinned to Library") : String(localized: "Unpinned from Library"))
                dismiss()
            }
            if case .album(let a) = target { CoverActions(target: CoverTarget(kind: .album, id: a.id, original: a.artwork)) }
            SheetAction(icon: "nosign", label: blockLabel) {
                switch target {
                case .album(let a): router.showToast(menu.toggleBlock(a))
                case .artist(let a): router.showToast(menu.toggleBlock(artist: ArtistRef(id: a.id, name: a.name)))
                }
                dismiss()
            }
            Color.clear.frame(height: 8)
        }
        .sizedSheet()
    }

    private var blockLabel: String {
        switch target {
        case .album(let a): menu.isBlocked(album: a.id) ? String(localized: "Unblock album") : String(localized: "Block album")
        case .artist(let a): menu.isBlocked(artist: a.id) ? String(localized: "Unblock artist") : String(localized: "Block artist")
        }
    }
}

struct PinnedRow: View {
    @Environment(Router.self) private var router
    private var menu: MenuStore { .shared }

    var body: some View {
        if !menu.pins.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text("Pinned").mono(.labelMedium).foregroundStyle(Mono.muted).padding(.horizontal, 20)
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(menu.pins) { pin in
                            Button {
                                if let r = pin.route { router.open(r) }
                            } label: {
                                HStack(spacing: 10) {
                                    Artwork(url: CoverStore.shared.display(pin.cover, album: pin.kind == "album" ? pin.itemId : nil), radius: 4, circle: pin.kind == "artist", pixels: 96).frame(width: 36, height: 36)
                                    Text(pin.name).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(1)
                                }
                                .padding(.leading, 6)
                                .padding(.trailing, 14)
                                .padding(.vertical, 6)
                                .frame(maxWidth: 220, alignment: .leading)
                                .background(Mono.raised, in: RoundedRectangle(cornerRadius: 8))
                            }
                            .buttonStyle(PressStyle(scale: 0.96))
                            .contextMenu {
                                Button("Unpin", systemImage: "pin.slash") { menu.unpin(pin) }
                            }
                        }
                    }
                    .padding(.horizontal, 20)
                }
            }
            .padding(.bottom, 10)
        }
    }
}
