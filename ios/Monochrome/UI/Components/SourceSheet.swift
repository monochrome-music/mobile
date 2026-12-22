import SwiftUI

struct SourceAction: View {
    let track: Track
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var open = false

    var body: some View {
        if track.playable, model.data.canChooseSource(trackId: track.id) {
            SheetAction(icon: "server.rack", label: String(localized: "Source: \(model.data.sourceChoice(trackId: track.id).label)", comment: "Track menu item that opens the source picker. %@ is Automatic, Source 1, Source 2 or Source 3.")) { open = true }
                .sheet(isPresented: $open) { SourceSheet(track: track) { dismiss() } }
        }
    }
}

private struct SourceSheet: View {
    let track: Track
    let done: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(PlayerEngine.self) private var player
    @Environment(DownloadStore.self) private var downloads
    @State private var options: [SourceOption] = []

    var body: some View {
        let choice = model.data.sourceChoice(trackId: track.id)
        VStack(alignment: .leading, spacing: 0) {
            Text("Source").mono(.titleLarge).foregroundStyle(Mono.text).padding(.horizontal, 20).padding(.top, 24)
            Text(track.title).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1).padding(.horizontal, 20).padding(.top, 2).padding(.bottom, 10)
            ForEach(options) { o in
                Button {
                    if o.choice != choice || o.unavailable { player.setSource(track, o.choice) }
                    done()
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(o.choice.label).mono(.bodyLarge).foregroundStyle(Mono.text)
                            if let d = detail(o) { Text(d).mono(.bodySmall).foregroundStyle(Mono.muted) }
                        }
                        Spacer()
                        if o.choice == choice { Image(systemName: "checkmark").font(.system(size: 16, weight: .semibold)).foregroundStyle(Mono.text) }
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 11)
                    .contentShape(Rectangle())
                }
                .buttonStyle(RowPressStyle())
                .accessibilityAddTraits(o.choice == choice ? .isSelected : [])
            }
            if downloads.entry(track.id)?.state == .done {
                Text("This song plays from your download. To use another source for it, remove the download and download it again.")
                    .mono(.bodySmall).foregroundStyle(Mono.faint).padding(.horizontal, 20).padding(.vertical, 8)
            }
            Color.clear.frame(height: 12)
        }
        .sizedSheet()
        .onAppear { options = model.data.sourceOptions(trackId: track.id, quality: library.state.quality) }
    }

    private func detail(_ o: SourceOption) -> String? {
        if o.unavailable { return String(localized: "Not available for this song") }
        return o.detail ?? (o.choice == .automatic ? String(localized: "Picks the best one available") : nil)
    }
}
