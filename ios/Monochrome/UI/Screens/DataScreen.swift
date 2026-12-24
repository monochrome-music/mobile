import MonochromeCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

private struct DataGroupTitle: View {
    let title: LocalizedStringKey

    var body: some View {
        Text(title)
            .textCase(.uppercase)
            .mono(.labelSmall)
            .tracking(0.8)
            .foregroundStyle(Mono.muted)
            .padding(.horizontal, 20)
            .padding(.top, 24)
            .padding(.bottom, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct DataDivider: View {
    var body: some View {
        Rectangle().fill(Mono.line).frame(height: 1).padding(.top, 12)
    }
}

private struct DataRow<Trailing: View>: View {
    let title: String
    let subtitle: String
    var danger = false
    var action: (() -> Void)?
    @ViewBuilder var trailing: Trailing

    var body: some View {
        let content = HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).mono(.titleMedium).foregroundStyle(danger ? Mono.error : Mono.text)
                Text(subtitle).mono(.bodyMedium).foregroundStyle(Mono.muted).fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 10)
        .contentShape(Rectangle())
        if let action {
            Button(action: action) { content }.buttonStyle(RowPressStyle())
        } else {
            content
        }
    }
}

extension DataRow where Trailing == EmptyView {
    init(title: String, subtitle: String, danger: Bool = false, action: (() -> Void)? = nil) {
        self.init(title: title, subtitle: subtitle, danger: danger, action: action) { EmptyView() }
    }
}

private struct DataRadio: View {
    let on: Bool

    var body: some View {
        ZStack {
            Circle().strokeBorder(on ? Mono.text : Mono.faint, lineWidth: 2)
            Circle().fill(Mono.text).padding(5).scaleEffect(on ? 1 : 0.01).opacity(on ? 1 : 0)
        }
        .frame(width: 22, height: 22)
        .animation(.spring(ratio: 0.6, stiffness: 600), value: on)
        .padding(.horizontal, 10)
    }
}

private struct SmallButton: View {
    let title: LocalizedStringKey
    let action: () -> Void

    var body: some View {
        Button(title, action: action)
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(Mono.text)
            .padding(8)
    }
}

private enum BackupKind { case library, settings }
private enum NamingKind { case folder, file }

struct ExportFiles: Identifiable {
    let id = UUID()
    let urls: [URL]
    let done: String
}

struct DataSettingsScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(DownloadStore.self) private var downloads
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var settings = DataSettings(format: .original, coverSize: 1280, folderTemplate: "", filenameTemplate: "")
    @State private var cacheBytes = -1
    @State private var importing: BackupKind?
    @State private var files: ExportFiles?
    @State private var resetting = false
    @State private var naming: NamingKind?
    @State private var template = ""
    @State private var example = ""
    @State private var busy = false

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                DataGroupTitle(title: "Backups")
                DataRow(title: String(localized: "Library Backup"), subtitle: String(localized: "Export or import your library and history as JSON")) {
                    SmallButton(title: "Export") { backup(.library) }
                    SmallButton(title: "Import") { importing = .library }
                }
                DataRow(title: String(localized: "Settings Backup"), subtitle: String(localized: "Export or import all app settings as JSON")) {
                    SmallButton(title: "Export") { backup(.settings) }
                    SmallButton(title: "Import") { importing = .settings }
                }
                DataDivider()
                DataGroupTitle(title: "Exported files")
                ForEach(DownloadFormat.supported, id: \.self) { f in
                    DataRow(title: f.label, subtitle: f.detail, action: { setFormat(f) }) {
                        DataRadio(on: settings.format == f)
                    }
                }
                Text("Lossless downloads are converted when you export them. Other downloads keep their format.")
                    .mono(.bodySmall).foregroundStyle(Mono.faint)
                    .padding(.horizontal, 20).padding(.vertical, 4)
                    .frame(maxWidth: .infinity, alignment: .leading)
                DataRow(title: String(localized: "Cover Art Size"), subtitle: String(localized: "\(settings.coverSize)x\(settings.coverSize) · Size of embedded cover art")) {
                    Menu {
                        Picker("Cover Art Size", selection: Binding(get: { settings.coverSize }, set: { setCover($0) })) {
                            ForEach(coverSizes, id: \.self) { Text(verbatim: "\($0)x\($0)").tag($0) }
                        }
                    } label: {
                        Image(systemName: "chevron.up.chevron.down")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(Mono.muted)
                            .frame(width: 40, height: 40)
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel("Cover Art Size")
                }
                DataRow(title: String(localized: "Folder Template"), subtitle: settings.folderTemplate, action: { edit(.folder) })
                DataRow(title: String(localized: "Filename Template"), subtitle: settings.filenameTemplate, action: { edit(.file) })
                Text("Songs are exported as \(example)")
                    .mono(.bodySmall).foregroundStyle(Mono.faint)
                    .padding(.horizontal, 20).padding(.vertical, 4)
                    .frame(maxWidth: .infinity, alignment: .leading)
                DataRow(title: String(localized: "Export all downloads"), subtitle: downloads.done.isEmpty ? String(localized: "No downloaded songs yet") : String(localized: "Save \(downloads.done.count) songs to Files, one folder per album")) {
                    if !downloads.done.isEmpty {
                        SmallButton(title: "Export") { router.export = ExportRequest(ids: downloads.done.map(\.id), folders: true) }
                    }
                }
                DataDivider()
                DataGroupTitle(title: "Storage")
                DataRow(title: String(localized: "Cache"), subtitle: cacheBytes < 0 ? String(localized: "Artwork and audio · Calculating…") : String(localized: "Artwork and audio · \(formatBytes(Int64(cacheBytes)))")) {
                    SmallButton(title: "Clear Cache") { clearCache() }
                }
                DataRow(title: String(localized: "Reset local data"), subtitle: String(localized: "Clear settings, cache, downloads and library on this device. Cloud-synced data will not be affected."), danger: true) {
                    resetting = true
                }
                Color.clear.frame(height: 24)
            }
        }
        .background(Mono.black)
        .nativeNav("Data")
        .disabled(busy)
        .task {
            if let tools = DataTools(model.data) { settings = tools.settings() }
            refreshExample()
            await measure()
        }
        .fileImporter(isPresented: Binding(get: { importing != nil }, set: { if !$0 { importing = nil } }), allowedContentTypes: [.json]) { result in
            let kind = importing
            importing = nil
            guard case .success(let url) = result, let kind else { return }
            restore(kind, url)
        }
        .sheet(item: $files) { f in
            DocumentExporter(urls: f.urls) { saved in
                files = nil
                if saved { router.showToast(f.done) }
            }
            .ignoresSafeArea()
        }
        .alert(naming == .folder ? "Folder Template" : "Filename Template", isPresented: Binding(get: { naming != nil }, set: { if !$0 { naming = nil } }), presenting: naming) { kind in
            TextField("", text: $template)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
            Button("Cancel", role: .cancel) {}
            Button("Reset") { setTemplate(kind, "") }
            Button("Save") { setTemplate(kind, template) }
        } message: { kind in
            if kind == .folder {
                Text("Tokens: {albumTitle}, {albumArtist}, {year}. Use / for subfolders.")
            } else {
                Text("Tokens: {discNumber}, {trackNumber}, {artist}, {title}, {album}.")
            }
        }
        .alert("Reset Local Data", isPresented: $resetting) {
            Button("Cancel", role: .cancel) {}
            Button("Reset", role: .destructive) { reset() }
        } message: {
            Text("This will clear all local data including settings, cache, and library. Cloud-synced data will not be affected.\n\nAre you sure you want to continue?")
        }
    }

    private func setFormat(_ f: DownloadFormat) {
        DataTools(model.data)?.setFormat(f)
        settings.format = f
    }

    private func setCover(_ s: Int32) {
        DataTools(model.data)?.setCoverSize(s)
        settings.coverSize = s
    }

    private func edit(_ kind: NamingKind) {
        template = kind == .folder ? settings.folderTemplate : settings.filenameTemplate
        naming = kind
    }

    private func setTemplate(_ kind: NamingKind, _ value: String) {
        guard let tools = DataTools(model.data) else { return }
        if kind == .folder { tools.setFolderTemplate(value) } else { tools.setFilenameTemplate(value) }
        settings = tools.settings()
        refreshExample()
    }

    private func refreshExample() {
        example = DataTools(model.data)?.exportExample() ?? ""
    }

    private func measure() async {
        cacheBytes = await ImagePipeline.shared.diskUsage + URLCache.shared.currentDiskUsage
    }

    private func backup(_ kind: BackupKind) {
        guard let tools = DataTools(model.data) else { return }
        do {
            let url = try kind == .library ? tools.libraryBackup() : tools.settingsBackup()
            files = ExportFiles(urls: [url], done: kind == .library ? String(localized: "Library exported") : String(localized: "Settings exported"))
        } catch {
            router.showToast(String(localized: "Couldn't create the backup"))
        }
    }

    private func restore(_ kind: BackupKind, _ url: URL) {
        guard let tools = DataTools(model.data) else { return }
        switch kind {
        case .library:
            do {
                _ = try tools.importLibrary(url)
                router.showToast(String(localized: "Library imported successfully!"))
            } catch {
                router.showToast(String(localized: "Failed to import library. Please check the file format."))
            }
        case .settings:
            do {
                _ = try tools.importSettings(url)
                settings = tools.settings()
                refreshExample()
                router.showToast(String(localized: "Settings imported successfully!"))
            } catch {
                router.showToast(String(localized: "Failed to import settings. Please check the file format."))
            }
        }
    }

    private func clearCache() {
        guard let tools = DataTools(model.data) else { return }
        Task {
            await tools.clearCaches()
            await measure()
            router.showToast(String(localized: "Cache cleared"))
        }
    }

    private func reset() {
        guard let tools = DataTools(model.data) else { return }
        busy = true
        Task {
            await tools.reset()
            settings = tools.settings()
            refreshExample()
            await measure()
            busy = false
            router.showToast(String(localized: "Local data reset"))
        }
    }
}

struct DocumentExporter: UIViewControllerRepresentable {
    let urls: [URL]
    let onDone: @MainActor (Bool) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onDone: onDone) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let vc = UIDocumentPickerViewController(forExporting: urls, asCopy: true)
        vc.delegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ vc: UIDocumentPickerViewController, context: Context) {}

    @MainActor
    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onDone: @MainActor (Bool) -> Void

        init(onDone: @escaping @MainActor (Bool) -> Void) { self.onDone = onDone }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { onDone(true) }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { onDone(false) }
    }
}

private struct ExportHost: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(Router.self) private var router
    @State private var progress: Double?
    @State private var files: ExportFiles?

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .top) {
                if let progress {
                    HStack(spacing: 8) {
                        ProgressRing(value: progress, lineWidth: 2).frame(width: 14, height: 14)
                        Text("Preparing export · \(progress.formatted(.percent.precision(.fractionLength(0))))").mono(.labelMedium)
                    }
                    .foregroundStyle(Mono.text)
                    .padding(.horizontal, 12)
                    .frame(height: 32)
                    .background(Mono.elevated, in: Capsule())
                    .padding(.top, 8)
                    .transition(.opacity.combined(with: .move(edge: .top)))
                }
            }
            .animation(.spring(ratio: 0.9, stiffness: 300), value: progress == nil)
            .onChange(of: router.export) { _, request in
                guard let request else { return }
                router.export = nil
                run(request)
            }
            .sheet(item: $files) { f in
                DocumentExporter(urls: f.urls) { saved in
                    files = nil
                    if saved { router.showToast(f.done) }
                }
                .ignoresSafeArea()
            }
    }

    private func run(_ request: ExportRequest) {
        guard progress == nil, let tools = DataTools(model.data) else { return }
        progress = 0
        let started = Date.now
        Task {
            do {
                let urls = try await tools.export(request) { progress = $0 }
                let wait = 0.45 - Date.now.timeIntervalSince(started)
                if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
                progress = nil
                files = ExportFiles(urls: urls, done: String(localized: "Exported \(request.ids.count) songs"))
            } catch {
                progress = nil
                router.showToast(String(localized: "Couldn't export downloads"))
            }
        }
    }
}

extension View {
    func exportHost() -> some View { modifier(ExportHost()) }
}
