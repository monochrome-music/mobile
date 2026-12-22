import PhotosUI
import SwiftUI

struct CoverActions: View {
    let target: CoverTarget
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var picking = false
    @State private var picked: PhotosPickerItem?

    var body: some View {
        VStack(spacing: 0) {
            SheetAction(icon: "photo", label: String(localized: "Change cover")) { picking = true }
            if CoverStore.shared.isCustom(target) {
                SheetAction(icon: "arrow.uturn.backward", label: String(localized: "Reset cover")) {
                    CoverStore.shared.reset(target)
                    router.showToast(String(localized: "Original cover restored"))
                    dismiss()
                }
            }
        }
        .photosPicker(isPresented: $picking, selection: $picked, matching: .images)
        .onChange(of: picked) { _, item in
            guard let item else { return }
            Task {
                let data = try? await item.loadTransferable(type: Data.self)
                var saved = false
                if let data { saved = await CoverStore.shared.save(data, for: target) }
                router.showToast(saved ? String(localized: "Cover changed on this device") : String(localized: "Couldn't use that image"))
                dismiss()
            }
        }
    }
}

struct PodcastMenuButton: View {
    let show: PodcastShow
    @State private var open = false

    var body: some View {
        MoreButton { open = true }
            .sheet(isPresented: $open) {
                VStack(spacing: 0) {
                    SheetHeader(artwork: AnyView(Artwork(url: show.cover, radius: 4, pixels: 160).frame(width: 52, height: 52)), title: show.title, subtitle: String(localized: "Podcast"))
                        .padding(.top, 8)
                    Divider().overlay(Mono.line)
                    Color.clear.frame(height: 6)
                    CoverActions(target: CoverTarget(kind: .album, id: show.id, original: show.image))
                    Color.clear.frame(height: 8)
                }
                .sizedSheet()
            }
    }
}
