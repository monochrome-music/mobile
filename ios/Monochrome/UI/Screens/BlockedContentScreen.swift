import SwiftUI

struct BlockedContentScreen: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(Router.self) private var router
    @State private var clearing = false
    private var menu: MenuStore { .shared }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    if !menu.hasBlocked {
                        MessageState(icon: "nosign", title: String(localized: "No blocked content"), message: String(localized: "Blocked artists, albums and tracks are hidden from search, recommendations and your queue."))
                            .padding(.top, 80)
                    }
                    section(String(localized: "Artists"), menu.artists) { menu.unblock(artist: $0.id) }
                    section(String(localized: "Albums"), menu.albums) { menu.unblock(album: $0.id) }
                    section(String(localized: "Tracks"), menu.tracks) { menu.unblock(track: $0.id) }
                    Color.clear.frame(height: 24)
                }
            }
        }
        .background(Mono.black)
        .nativeNav("Blocked content")
        .toolbar {
            if menu.hasBlocked {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Clear all", role: .destructive) { clearing = true }
                        .foregroundStyle(Mono.error)
                }
                .solidWithoutGlass()
            }
        }
        .alert("Clear all blocked content?", isPresented: $clearing) {
            Button("Cancel", role: .cancel) {}
            Button("Unblock all", role: .destructive) {
                menu.unblockAll()
                router.showToast(String(localized: "All content unblocked"))
            }
        } message: {
            Text("Are you sure you want to unblock all artists, albums, and tracks?")
        }
    }

    @ViewBuilder
    private func section(_ title: String, _ items: [BlockedItem], unblock: @escaping (BlockedItem) -> Void) -> some View {
        if !items.isEmpty {
            Text(verbatim: "\(title) (\(items.count.formatted()))")
                .textCase(.uppercase)
                .mono(.labelSmall)
                .tracking(0.8)
                .foregroundStyle(Mono.muted)
                .padding(.horizontal, 20)
                .padding(.top, 24)
                .padding(.bottom, 8)
            ForEach(items) { item in
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1)
                        Text([item.artist.isEmpty ? nil : item.artist, item.at.formatted(date: .abbreviated, time: .omitted)].compactMap { $0 }.joined(separator: " • "))
                            .mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Button("Unblock") {
                        withAnimation(.easeOut(duration: 0.2)) { unblock(item) }
                        router.showToast(String(localized: "Unblocked \(item.title)"))
                    }
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(Mono.text)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .overlay(Capsule().stroke(Mono.line, lineWidth: 1))
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 10)
            }
        }
    }
}
