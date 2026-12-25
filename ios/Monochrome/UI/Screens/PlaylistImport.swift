import SwiftUI
import UniformTypeIdentifiers

struct ImportPlaylistButton: View {
    @State private var open = false

    var body: some View {
        PillButton(title: String(localized: "Import playlist"), icon: "square.and.arrow.down") { open = true }
            .sheet(isPresented: $open) { PlaylistImportSheet() }
    }
}

@MainActor @Observable
private final class ImportProgress {
    var current = 0
    var total = 0
    var title = String(localized: "Preparing import...")
    var artist = ""
}

private struct MissingReport {
    let playlistId: String
    let name: String
    let entries: [ImportEntry]
}

private struct PlaylistImportSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var description = ""
    @State private var isPublic = false
    @State private var strictAlbum = false
    @State private var format: ImportFormat = .csv
    @State private var picking = false
    @State private var parsed: ParsedPlaylist?
    @State private var fileName: String?
    @State private var error: String?
    @State private var task: Task<Void, Never>?
    @State private var progress = ImportProgress()
    @State private var report: MissingReport?
    @State private var copied = false
    @State private var exportURL: URL?

    var body: some View {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        let canImport = !trimmed.isEmpty && parsed != nil && task == nil
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if let report {
                        missingView(report)
                    } else if task != nil {
                        progressView
                    } else {
                        form
                    }
                }
                .padding(20)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(Mono.raised)
            .navigationTitle(report != nil ? String(localized: "Note") : String(localized: "Import playlist"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if report == nil {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { cancel() }.foregroundStyle(Mono.muted)
                    }
                    .solidWithoutGlass()
                    if task == nil {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Import") { start() }
                                .foregroundStyle(canImport ? Mono.text : Mono.faint).disabled(!canImport).fontWeight(.semibold)
                        }
                        .solidWithoutGlass()
                    }
                }
            }
            .sheetBarBackground()
        }
        .presentationDetents([.large])
        .sheetChrome()
        .interactiveDismissDisabled(task != nil || report != nil)
        .fileImporter(isPresented: $picking, allowedContentTypes: types(format)) { load($0) }
        .sheet(item: Binding(get: { exportURL.map(ExportedFile.init) }, set: { exportURL = $0?.url })) { f in
            ShareSheet(items: [f.url]).presentationDetents([.medium, .large])
        }
        .onDisappear { task?.cancel() }
    }

    @ViewBuilder private var form: some View {
        EditorField(label: String(localized: "Name"), text: Binding(get: { name }, set: { name = String($0.prefix(100)) }))
        EditorField(label: String(localized: "Description"), text: Binding(get: { description }, set: { description = String($0.prefix(500)) }), axis: .vertical)
        Toggle(isOn: $isPublic) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Public").mono(.titleSmall).foregroundStyle(Mono.text)
                Text("Anyone with the link can view it.").mono(.bodySmall).foregroundStyle(Mono.muted)
            }
        }
        .toggleStyle(LabeledMonoToggle())
        .padding(.vertical, 4)
        Text("Import tracks from a file").mono(.labelMedium).foregroundStyle(Mono.muted).padding(.top, 4)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach([ImportFormat.csv, .jspf, .xspf, .xml, .m3u], id: \.self) { f in
                    Button {
                        format = f
                    } label: {
                        Text(f.label).mono(.labelLarge)
                            .foregroundStyle(format == f ? Color.black : Mono.text)
                            .padding(.horizontal, 16).padding(.vertical, 8)
                            .background(format == f ? Mono.text : Mono.elevated, in: Capsule())
                    }
                    .buttonStyle(PressStyle())
                }
            }
        }
        VStack(alignment: .leading, spacing: 6) {
            ForEach(hints(format), id: \.self) { Text($0).mono(.bodySmall).foregroundStyle(Mono.muted) }
        }
        if format == .csv {
            Toggle(isOn: $strictAlbum) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Strict album matching").mono(.titleSmall).foregroundStyle(Mono.text)
                    Text("Only match tracks from the same album.").mono(.bodySmall).foregroundStyle(Mono.muted)
                }
            }
            .toggleStyle(LabeledMonoToggle())
            .padding(.vertical, 4)
        }
        HStack(spacing: 12) {
            PillButton(title: fileName == nil ? String(localized: "Choose file") : String(localized: "Change file"), icon: "doc") { picking = true }
            if let fileName, let parsed {
                VStack(alignment: .leading, spacing: 2) {
                    Text(fileName).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(1)
                    Text(songCount(parsed.entries.count)).mono(.bodySmall).foregroundStyle(Mono.muted)
                }
            }
        }
        if let error {
            Text(error).mono(.bodySmall).foregroundStyle(Mono.error)
        }
        Text("Matching isn't perfect, so check the playlist after importing.").mono(.bodySmall).foregroundStyle(Mono.faint)
    }

    private var progressView: some View {
        let p = progress
        return VStack(alignment: .leading, spacing: 10) {
            Text("Importing Tracks from \((parsed?.format ?? format).label)").mono(.titleLarge).foregroundStyle(Mono.text)
            Text("This can take a while depending on your playlist size. Please be patient.").mono(.bodyMedium).foregroundStyle(Mono.muted)
            ProgressView(value: Double(p.current), total: Double(max(p.total, 1)))
                .tint(Mono.text)
                .padding(.top, 8)
            Text(verbatim: "\(p.current) / \(p.total)").mono(.labelMedium).foregroundStyle(Mono.muted).monospacedDigit()
            Text(p.title).mono(.titleMedium).foregroundStyle(Mono.text).lineLimit(1).padding(.top, 4)
            if !p.artist.isEmpty {
                Text(p.artist).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
            }
        }
    }

    @ViewBuilder private func missingView(_ r: MissingReport) -> some View {
        Text("Unfortunately, some songs weren't able to be added. This could be an issue with our import system - try searching for the song and adding it. It could also be due to Monochrome not having the song :(")
            .mono(.bodyMedium).foregroundStyle(Mono.muted)
        Text("Missing Tracks:").mono(.titleMedium).foregroundStyle(Mono.text).padding(.top, 4)
        LazyVStack(alignment: .leading, spacing: 6) {
            ForEach(Array(r.entries.enumerated()), id: \.offset) { _, e in
                Text(e.artist.isEmpty ? e.title : "\(e.artist) - \(e.title)").mono(.bodyMedium).foregroundStyle(Mono.text)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        HStack(spacing: 10) {
            PillButton(title: copied ? String(localized: "Copied!") : String(localized: "Copy to Clipboard"), icon: "doc.on.doc") {
                UIPasteboard.general.string = PlaylistIO.missingText(r.name, r.entries)
                copied = true
                Task {
                    try? await Task.sleep(for: .seconds(2))
                    copied = false
                }
            }
            PillButton(title: String(localized: "Export as CSV"), icon: "square.and.arrow.up") {
                let url = FileManager.default.temporaryDirectory.appending(path: PlaylistIO.missingFileName(r.name))
                do {
                    try PlaylistIO.missingCSV(r.entries).write(to: url, atomically: true, encoding: .utf8)
                    exportURL = url
                } catch {
                    router.showToast(String(localized: "Couldn't export file"))
                }
            }
        }
        .padding(.top, 4)
        PillButton(title: String(localized: "OK"), filled: true) {
            dismiss()
            router.open(.playlist(r.playlistId))
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
    }

    private func hints(_ f: ImportFormat) -> [String] {
        switch f {
        case .csv:
            [
                String(localized: "Spotify: Export with Exportify (https://exportify.app/), then pick the .csv."),
                String(localized: "Apple Music: Export with TuneMyMusic (https://www.tunemymusic.com/transfer/spotify-to-apple-music), then pick the .csv. Apple Music exports match less reliably."),
                String(localized: "CSV headers must be in English."),
            ]
        case .jspf: [String(localized: "JSON playlists, including MusicBrainz IDs.")]
        case .xspf: [String(localized: "From VLC, Audacious, Clementine and others.")]
        case .xml: [String(localized: "iTunes, Winamp and other XML playlists.")]
        case .m3u: [String(localized: "Extended M3U / M3U8 files.")]
        }
    }

    private func types(_ f: ImportFormat) -> [UTType] {
        let exts: [String] = switch f {
        case .csv: ["csv"]
        case .jspf: ["jspf", "json"]
        case .xspf: ["xspf"]
        case .xml: ["xml", "plist"]
        case .m3u: ["m3u", "m3u8"]
        }
        var out = exts.compactMap { UTType(filenameExtension: $0) }
        switch f {
        case .csv: out += [.commaSeparatedText]
        case .jspf: out += [.json]
        case .xspf, .xml: out += [.xml]
        case .m3u: out += [.m3uPlaylist]
        }
        return out
    }

    private func load(_ result: Result<URL, Error>) {
        error = nil
        guard case .success(let url) = result else { return }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let f = PlaylistIO.format(for: url.lastPathComponent) ?? format
        guard let data = try? Data(contentsOf: url) else {
            error = String(localized: "Failed to parse \(f.label) file! Couldn't read the file.")
            return
        }
        let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        do {
            let p = try PlaylistIO.parse(f, text: text)
            format = f
            parsed = p
            fileName = url.lastPathComponent
            if name.trimmingCharacters(in: .whitespaces).isEmpty {
                name = String((p.name.isEmpty ? url.deletingPathExtension().lastPathComponent : p.name).prefix(100))
            }
            if description.isEmpty { description = String(p.description.prefix(500)) }
        } catch {
            parsed = nil
            fileName = nil
            self.error = error.localizedDescription
        }
    }

    private func start() {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else {
            error = String(localized: "Please enter a playlist name.")
            return
        }
        guard let parsed, let io = model.data.playlistIO else { return }
        error = nil
        let p = ImportProgress()
        p.total = parsed.entries.count
        progress = p
        let strict = strictAlbum
        task = Task {
            do {
                let r = try await io.importTracks(parsed, strictAlbum: strict) { current, total, title, artist in
                    Task { @MainActor in
                        p.current = current
                        p.total = total
                        if !title.isEmpty || !artist.isEmpty {
                            p.title = title.isEmpty ? String(localized: "Unknown track") : title
                            p.artist = artist
                        }
                    }
                }
                guard !Task.isCancelled else { return }
                let lists = r.playlists.map { ImportedList(name: $0.name.isEmpty ? trimmed : $0.name, tracks: $0.tracks) }
                let created = library.createPlaylists(lists, description: description, isPublic: isPublic).first
                    ?? library.createPlaylist(name: trimmed, tracks: r.tracks, description: description, cover: parsed.cover, isPublic: isPublic)
                task = nil
                if r.missing.isEmpty {
                    router.showToast(String(localized: "Imported \(r.tracks.count) songs"))
                    dismiss()
                    router.open(.playlist(created.id))
                } else {
                    report = MissingReport(playlistId: created.id, name: trimmed, entries: r.missing)
                }
            } catch {
                guard !Task.isCancelled else { return }
                task = nil
                self.error = error.localizedDescription
            }
        }
    }

    private func cancel() {
        task?.cancel()
        task = nil
        dismiss()
    }
}

struct ExportedFile: Identifiable {
    let url: URL
    var id: String { url.path }
}
