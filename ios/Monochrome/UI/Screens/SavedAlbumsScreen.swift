import SwiftUI

struct SavedAlbumsScreen: View {
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.topInset) private var top

    var body: some View {
        let albums = library.state.albums.map(\.value)
        let tint = Color(white: 0.29)
        DetailScaffold(title: String(localized: "Saved albums"), tint: tint, threshold: 200) {
            LazyVStack(alignment: .leading, spacing: 0) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Saved albums").mono(.displayMedium).foregroundStyle(Mono.text)
                    Text(albumCount(albums.count)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                }
                .padding(.leading, 20)
                .padding(.trailing, 16)
                .padding(.top, top + 72)
                .padding(.bottom, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(LinearGradient(colors: [tint.opacity(0.45), .black], startPoint: .top, endPoint: .bottom))
                if albums.isEmpty {
                    MessageState(icon: "square.stack", title: String(localized: "No saved albums"), message: String(localized: "Tap + on any album to save it."))
                }
                ForEach(albums) { a in
                    ListRow(artwork: a.cover, title: a.title, subtitle: "\(a.typeLabel) · \(a.artistLine)", explicit: a.explicit) {
                        router.open(.album(a.id))
                    }
                }
                Color.clear.frame(height: 16)
            }
        }
    }
}
