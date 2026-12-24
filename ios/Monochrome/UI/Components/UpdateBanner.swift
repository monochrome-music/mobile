import SwiftUI

struct UpdateBanner: View {
    private var updater: Updater { .shared }

    var body: some View {
        ZStack {
            if updater.prompt, let release = updater.release {
                card(release)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 10)
                    .transition(.opacity.combined(with: .offset(y: 50)))
            }
        }
        .animation(.spring(ratio: 0.9, stiffness: 400), value: updater.prompt)
    }

    private func card(_ release: AppRelease) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 8) {
                Image(systemName: "arrow.down.circle.fill").font(.system(size: 16)).foregroundStyle(Mono.muted)
                Text("Update available").mono(.titleSmall).foregroundStyle(Mono.text)
            }
            Text("Version \(release.version) · you have \(Updater.current)")
                .mono(.bodySmall).foregroundStyle(Mono.muted)
            HStack(spacing: 0) {
                Button { updater.skip(release) } label: { label("Skip this version", Mono.muted) }
                Spacer(minLength: 0)
                Button { updater.later() } label: { label("Later", Mono.muted) }
                if updater.installers.count > 1 {
                    Menu {
                        ForEach(updater.installers) { app in
                            Button(app.name) { open(release, app) }
                        }
                    } label: { label("Update", Mono.text) }
                } else {
                    Button { open(release, updater.installers.first) } label: { label("Update", Mono.text) }
                }
            }
            .buttonStyle(.plain)
            .padding(.horizontal, -12)
            .padding(.bottom, -8)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    private func label(_ title: LocalizedStringKey, _ color: Color) -> some View {
        Text(title)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 12)
            .frame(height: 44)
            .contentShape(Rectangle())
    }

    private func open(_ release: AppRelease, _ app: AppInstaller?) {
        Task { await updater.update(release, with: app) }
    }
}
