import MonochromeCore
import SwiftUI

struct DevicesButton: View {
    @Environment(DeviceConnect.self) private var devices
    @State private var showing = false

    var body: some View {
        ToggleIcon(icon: devices.remote != nil ? "hifispeaker.fill" : "hifispeaker", active: devices.remote != nil) { showing = true }
            .sheet(isPresented: $showing) { DevicesSheet() }
    }
}

struct DevicesSheet: View {
    @Environment(DeviceConnect.self) private var devices
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Devices").mono(.titleLarge).foregroundStyle(Mono.text)
                .padding(.horizontal, 20).padding(.top, 24).padding(.bottom, 8)
            let account = devices.enabled && devices.status.connected ? devices.status.devices : []
            let nearby = devices.finder.devices.filter { $0.id != devices.casting?.device.id }
            if let c = devices.casting {
                row(c.device.name, c.device.kind, detail: c.connecting ? "Connecting…" : "Playing", active: true) {}
                CastVolume(volume: c.playback.volume)
                if !account.contains(where: \.isSelf) {
                    row(String(localized: "This iPhone"), devices.kind) { devices.playHere() }
                }
            }
            ForEach(account, id: \.id) { d in
                row(d.isSelf ? String(localized: "\(d.name) (this device)") : d.name, d.kind, detail: d.active ? "Playing" : nil, active: d.active) {
                    devices.transfer(to: d.id)
                }
            }
            ForEach(nearby, id: \.id) { d in
                row(d.name, d.kind) { devices.castTo(d) }
            }
            if devices.finder.denied {
                note("Allow Local Network for Monochrome in the Settings app to find Chromecasts.")
            } else if nearby.isEmpty, devices.casting == nil, account.count < 2 {
                note("Looking for Chromecasts on your Wi-Fi. You can also open Monochrome on another device signed in to the same account.")
            }
            if !devices.enabled {
                note("Turn on Sync Across Devices in Settings to control playback on your other devices.")
            }
            Color.clear.frame(height: 16)
        }
        .sizedSheet()
        .onAppear { devices.finder.start() }
        .onDisappear { devices.finder.stop() }
    }

    private func row(_ name: String, _ kind: String, detail: LocalizedStringKey? = nil, active: Bool = false, action: @escaping () -> Void) -> some View {
        Button {
            action()
            dismiss()
        } label: {
            HStack(spacing: 16) {
                Image(systemName: Self.icon(kind))
                    .font(.system(size: 20))
                    .foregroundStyle(active ? Mono.text : Mono.muted)
                    .frame(width: 28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name)
                        .mono(active ? .titleMedium : .bodyLarge).foregroundStyle(Mono.text).lineLimit(1)
                    if let detail { Text(detail).mono(.bodySmall).foregroundStyle(Mono.muted) }
                }
                Spacer()
                if active { Image(systemName: "speaker.wave.2.fill").foregroundStyle(Mono.text) }
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 12)
            .background(active ? Mono.text.opacity(0.06) : .clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .disabled(active)
    }

    private func note(_ text: LocalizedStringKey) -> some View {
        Text(text).mono(.bodyMedium).foregroundStyle(Mono.muted)
            .padding(.horizontal, 20).padding(.vertical, 12)
    }

    static func icon(_ kind: String) -> String {
        switch kind {
        case "phone": "iphone"
        case "tablet": "ipad"
        case "tv": "tv"
        case "speaker": "hifispeaker"
        case "web", "browser": "globe"
        default: "laptopcomputer"
        }
    }
}

private struct CastVolume: View {
    let volume: Double
    @Environment(DeviceConnect.self) private var devices
    @State private var dragged: Double?

    var body: some View {
        Slider(value: Binding(get: { dragged ?? volume }, set: { dragged = $0 }), in: 0...1) { editing in
            guard !editing, let v = dragged else { return }
            devices.castCommand("volume", v)
            dragged = nil
        }
        .tint(Mono.text)
        .accessibilityLabel("Volume")
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }
}

struct RemoteCard: View {
    let remote: ConnectPlayback
    @Environment(DeviceConnect.self) private var devices

    var body: some View {
        VStack(spacing: 10) {
            if devices.casting == nil { progress }
            HStack(spacing: 10) {
                Image(systemName: "hifispeaker.fill").foregroundStyle(.white)
                VStack(alignment: .leading, spacing: 1) {
                    Text("Playing on \(devices.status.activeName ?? String(localized: "another device"))").mono(.labelLarge).foregroundStyle(.white).lineLimit(1)
                    if let c = devices.casting {
                        if c.connecting { Text("Connecting…").mono(.bodySmall).foregroundStyle(.white.opacity(0.7)) }
                    } else if let t = remote.track {
                        Text(verbatim: "\(t.title) · \(Track(t).artistLine)").mono(.bodySmall).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button("Play here") { devices.playHere() }
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(.black)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(.white, in: Capsule())
                    .buttonStyle(PressStyle(scale: 0.92))
            }
        }
        .padding(.horizontal, 28)
        .padding(.vertical, 4)
    }

    private var progress: some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { ctx in
            let pos = devices.remotePosition(remote, at: ctx.date)
            let f = remote.duration > 0 ? min(max(pos / remote.duration, 0), 1) : 0
            VStack(spacing: 4) {
                GeometryReader { g in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.white.opacity(0.18))
                        Capsule().fill(.white).frame(width: max(4, g.size.width * f))
                    }
                }
                .frame(height: 4)
                HStack {
                    Text(formatDuration(Int64(pos * 1000))).monospacedDigit()
                    Spacer()
                    Text("-" + formatDuration(Int64(max(0, remote.duration - pos) * 1000))).monospacedDigit()
                }
                .mono(.labelMedium).foregroundStyle(Mono.muted)
            }
            .environment(\.layoutDirection, .leftToRight)
        }
    }
}
