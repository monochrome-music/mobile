import SwiftUI

@main
struct MonochromeApp: App {
    @State private var model = AppModel(data: CoreData())
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
                .environment(model.router)
                .environment(model.library)
                .environment(model.player)
                .environment(model.home)
                .environment(model.account)
                .environment(model.session)
                .environment(model.downloads)
                .environment(model.devices)
                .monoAppearance()
                .task {
                    CustomThemeStore.shared.loader = (model.data as? CoreData)?.core.themeFonts()
                    await model.start()
                }
                .onOpenURL { url in
                    if url.scheme != AccountStore.callbackScheme || !model.account.handleCallback(url) {
                        _ = model.router.openLink(url.absoluteString)
                    }
                }
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { a in
                    if let url = a.webpageURL { _ = model.router.openLink(url.absoluteString) }
                }
                .onChange(of: phase, initial: true) { _, p in
                    if p == .active { model.data.shared.setActive(active: true); model.account.refreshIfStale(); model.devices.reconnect(); Updater.shared.checkIfDue() }
                    if p == .background { model.player.saveQueue(); model.data.shared.setActive(active: false) }
                }
        }
    }
}
