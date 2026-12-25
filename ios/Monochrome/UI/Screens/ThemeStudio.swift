import MonochromeCore
import SwiftUI

extension CommunityTheme: Identifiable {}

@MainActor
@Observable
final class CommunityThemesModel {
    var query = ""
    var popular = true
    private(set) var items: [CommunityTheme] = []
    private(set) var loading = false
    private(set) var loadingMore = false
    private(set) var error: String?
    private(set) var more = false
    private(set) var mine: [CommunityTheme]?
    private(set) var mineError: String?
    @ObservationIgnored private var page: UInt32 = 1
    @ObservationIgnored private var counted: Set<String> = []
    @ObservationIgnored private var serial = 0
    @ObservationIgnored let account: Account?

    init(account: Account?) {
        self.account = account
    }

    var sort: CommunitySort { popular ? .popular : .newest }

    func reload(debounce: Bool = false) async {
        guard let account else { return }
        serial += 1
        let ticket = serial
        if debounce {
            try? await Task.sleep(for: .milliseconds(350))
            guard ticket == serial, !Task.isCancelled else { return }
        }
        loading = true
        error = nil
        do {
            let r = try await account.communityThemes(query: query, sort: sort, page: 1, mine: false)
            guard ticket == serial else { return }
            items = r.items
            page = r.page
            more = r.more
        } catch {
            guard ticket == serial else { return }
            items = []
            more = false
            self.error = error.localizedDescription
        }
        loading = false
    }

    func loadMore() async {
        guard let account, more, !loadingMore, !loading else { return }
        let ticket = serial
        loadingMore = true
        defer { loadingMore = false }
        do {
            let r = try await account.communityThemes(query: query, sort: sort, page: page + 1, mine: false)
            guard ticket == serial else { return }
            let seen = Set(items.map(\.id))
            items += r.items.filter { !seen.contains($0.id) }
            page = r.page
            more = r.more
        } catch {
            self.error = error.localizedDescription
        }
    }

    func loadMine() async {
        guard let account else { return }
        mineError = nil
        var all: [CommunityTheme] = []
        var page: UInt32 = 1
        do {
            while true {
                let r = try await account.communityThemes(query: "", sort: .newest, page: page, mine: true)
                all += r.items
                if !r.more || page >= 10 { break }
                page += 1
            }
            mine = all
        } catch {
            mineError = error.localizedDescription
        }
    }

    func countInstall(_ theme: CommunityTheme) {
        guard let account, counted.insert(theme.id).inserted else { return }
        Task { await account.countThemeInstall(id: theme.id) }
    }

    func publish(_ spec: ThemeSpec) async throws {
        guard let account else { return }
        try await account.publishTheme(spec: spec, description: "")
        await loadMine()
        await reload()
    }

    func unpublish(_ theme: CommunityTheme) async throws {
        guard let account else { return }
        try await account.unpublishTheme(id: theme.id)
        mine?.removeAll { $0.id == theme.id }
        items.removeAll { $0.id == theme.id }
    }
}

struct ThemeStudioScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerEngine.self) private var player
    @Environment(Router.self) private var router
    @Environment(AccountStore.self) private var account
    @State private var community: CommunityThemesModel?
    @State private var unpublishing: CommunityTheme?

    var body: some View {
        ScrollView {
            sections
        }
        .background(Mono.black)
        .nativeNav("Custom themes")
        .task {
            if community == nil { community = CommunityThemesModel(account: (model.data as? CoreData)?.core.account()) }
            await community?.reload()
        }
        .task(id: account.signedIn) {
            if account.signedIn {
                if community == nil { community = CommunityThemesModel(account: (model.data as? CoreData)?.core.account()) }
                await community?.loadMine()
            }
        }
        .alert(
            unpublishing.map { String(localized: "Unpublish “\($0.name)”?") } ?? "",
            isPresented: Binding(get: { unpublishing != nil }, set: { if !$0 { unpublishing = nil } }),
            presenting: unpublishing
        ) { t in
            Button("Unpublish", role: .destructive) {
                unpublishing = nil
                Task {
                    do {
                        try await community?.unpublish(t)
                        router.showToast(String(localized: "Unpublished “\(t.name)”"))
                    } catch {
                        router.showToast(error.localizedDescription)
                    }
                }
            }
            Button("Cancel", role: .cancel) { unpublishing = nil }
        } message: { _ in
            Text("It will be removed from Community themes. People who already applied it keep their copy.")
        }
    }

    private var sections: some View {
        let store = CustomThemeStore.shared
        let active = store.isActive ? store.active : nil
        var publisher: ((ThemeSpec) async -> Void)?
        if account.signedIn { publisher = { await publish($0) } }
        return VStack(alignment: .leading, spacing: 0) {
            ThemeStatus(spec: store.active, active: store.isActive)
                .padding(.horizontal, 20)
                .padding(.top, 12)
            header("Gallery")
            gallery(store.presets, active: active)
            if let community {
                header("Community themes")
                CommunitySection(model: community, active: active, apply: applyCommunity)
            }
            header("My themes")
            myThemes(store.saved, active: active)
            if account.signedIn, let community {
                header("Published by you")
                PublishedSection(model: community, active: active, apply: { apply($0.spec) }, unpublish: { unpublishing = $0 })
            }
            header("Edit theme")
            ThemeEditor(refresh: refreshAccent, publish: publisher, signIn: { router.open(.login) })
            Color.clear.frame(height: 32)
        }
    }

    private func gallery(_ presets: [ThemeSpec], active: ThemeSpec?) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(presets) { spec in
                    SpecChip(spec: spec, selected: active == spec) { apply(spec) }
                }
            }
            .padding(.horizontal, 20)
        }
    }

    @ViewBuilder
    private func myThemes(_ saved: [ThemeSpec], active: ThemeSpec?) -> some View {
        if saved.isEmpty {
            Text("Themes you save appear here.")
                .mono(.bodyMedium)
                .foregroundStyle(Mono.muted)
                .padding(.horizontal, 20)
        } else {
            VStack(spacing: 0) {
                ForEach(saved) { spec in
                    ThemeListRow(title: spec.name, subtitle: byline(spec.author), selected: active == spec, apply: { apply(spec) }) {
                        IconButton(icon: "trash", size: 16, color: Mono.muted) { withAnimation { CustomThemeStore.shared.delete(spec) } }
                            .accessibilityLabel("Delete theme")
                    }
                }
            }
        }
    }

    private func applyCommunity(_ t: CommunityTheme) {
        apply(t.spec)
        community?.countInstall(t)
        router.showToast(String(localized: "Applied “\(t.name)”"))
    }

    private func publish(_ spec: ThemeSpec) async {
        do {
            try await community?.publish(spec)
            router.showToast(String(localized: "Published “\(spec.name)”"))
        } catch {
            router.showToast(error.localizedDescription)
        }
    }

    private func apply(_ spec: ThemeSpec) {
        withAnimation(.easeInOut(duration: 0.25)) { CustomThemeStore.shared.apply(spec) }
        refreshAccent()
    }

    private func refreshAccent() {
        let art = player.currentTrack?.cover
        Task { await model.updateAccent(for: art) }
    }

    private func header(_ text: LocalizedStringKey) -> some View {
        ThemeSectionTitle(text: text)
    }
}

private func byline(_ author: String) -> String? {
    author.isEmpty ? nil : String(localized: "By \(author)")
}

private func communityByline(_ t: CommunityTheme) -> String {
    let installs = String(localized: "\(Int(clamping: t.installs)) installs")
    guard let by = byline(t.author) else { return installs }
    return "\(by) · \(installs)"
}

struct ThemeSectionTitle: View {
    let text: LocalizedStringKey

    var body: some View {
        Text(text)
            .font(.system(size: 11, weight: .bold))
            .tracking(0.8)
            .textCase(.uppercase)
            .foregroundStyle(Mono.muted)
            .padding(.horizontal, 20)
            .padding(.top, 28)
            .padding(.bottom, 12)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct ThemeStatus: View {
    let spec: ThemeSpec
    let active: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(spec.name).mono(.titleLarge).foregroundStyle(Mono.text).lineLimit(1)
            if let by = byline(spec.author) {
                Text(by).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(1)
            }
            Text(active ? "Active" : "Not active — pick a theme or edit below to use it")
                .mono(.labelMedium)
                .foregroundStyle(active ? Mono.defaultAccent : Mono.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct SpecChip: View {
    let spec: ThemeSpec
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 1) {
                Text(spec.name).mono(.labelLarge).lineLimit(1)
                if let by = byline(spec.author) {
                    Text(by).mono(.labelSmall).opacity(0.7).lineLimit(1)
                }
            }
            .foregroundStyle(selected ? Mono.onText : Mono.text)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(selected ? Mono.text : Mono.elevated, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
        .buttonStyle(PressStyle(scale: 0.96))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct ThemeListRow<Trailing: View>: View {
    let title: String
    let subtitle: String?
    let selected: Bool
    let apply: () -> Void
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 12) {
            Button(action: apply) {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(title).mono(.titleSmall).foregroundStyle(Mono.text).lineLimit(1)
                        if let subtitle {
                            Text(subtitle).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                    if selected {
                        Image(systemName: "checkmark").font(.system(size: 14, weight: .bold)).foregroundStyle(Mono.text)
                    }
                }
                .frame(minHeight: 40)
                .contentShape(Rectangle())
            }
            .buttonStyle(PressStyle(scale: 0.98))
            .accessibilityAddTraits(selected ? .isSelected : [])
            trailing()
        }
        .padding(.leading, 20)
        .padding(.trailing, 8)
        .padding(.vertical, 4)
    }
}

private struct CommunitySection: View {
    @Bindable var model: CommunityThemesModel
    let active: ThemeSpec?
    let apply: (CommunityTheme) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass").font(.system(size: 14, weight: .semibold)).foregroundStyle(Mono.muted)
                TextField("Search community themes", text: $model.query)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    .font(.system(size: 15))
                    .foregroundStyle(Mono.text)
                if !model.query.isEmpty {
                    Button { model.query = "" } label: {
                        Image(systemName: "xmark.circle.fill").foregroundStyle(Mono.muted)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Clear")
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            .padding(.horizontal, 20)

            Picker("Sort", selection: $model.popular) {
                Text("Popular").tag(true)
                Text("Newest").tag(false)
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(.horizontal, 20)
            .padding(.vertical, 12)

            if model.loading && model.items.isEmpty {
                ProgressView().tint(Mono.muted).frame(maxWidth: .infinity).padding(.vertical, 12)
            } else if let error = model.error, model.items.isEmpty {
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Couldn't load community themes").mono(.bodyMedium).foregroundStyle(Mono.text)
                        Text(error).mono(.bodySmall).foregroundStyle(Mono.muted).lineLimit(2)
                    }
                    Spacer(minLength: 0)
                    PillButton(title: String(localized: "Retry")) { Task { await model.reload() } }
                }
                .padding(.horizontal, 20)
            } else if model.items.isEmpty {
                Text("No themes found").mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.horizontal, 20)
            }
            ForEach(model.items) { t in
                ThemeListRow(title: t.name, subtitle: communityByline(t), selected: active == t.spec, apply: { apply(t) }) { EmptyView() }
            }
            if model.more {
                Group {
                    if model.loadingMore {
                        ProgressView().tint(Mono.muted)
                    } else {
                        PillButton(title: String(localized: "Load more")) { Task { await model.loadMore() } }
                    }
                }
                .frame(maxWidth: .infinity)
                .padding(.top, 8)
            }
        }
        .onChange(of: model.query) { Task { await model.reload(debounce: true) } }
        .onChange(of: model.popular) { Task { await model.reload() } }
    }
}

private struct PublishedSection: View {
    let model: CommunityThemesModel
    let active: ThemeSpec?
    let apply: (CommunityTheme) -> Void
    let unpublish: (CommunityTheme) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let error = model.mineError {
                HStack(spacing: 12) {
                    Text(error).mono(.bodyMedium).foregroundStyle(Mono.muted).lineLimit(2)
                    Spacer(minLength: 0)
                    PillButton(title: String(localized: "Retry")) { Task { await model.loadMine() } }
                }
                .padding(.horizontal, 20)
            } else if let mine = model.mine {
                if mine.isEmpty {
                    Text("Themes you publish appear here.").mono(.bodyMedium).foregroundStyle(Mono.muted).padding(.horizontal, 20)
                }
                ForEach(mine) { t in
                    ThemeListRow(title: t.name, subtitle: communityByline(t), selected: active == t.spec, apply: { apply(t) }) {
                        IconButton(icon: "trash", size: 16, color: Mono.muted) { unpublish(t) }
                            .accessibilityLabel("Unpublish")
                    }
                }
            } else {
                ProgressView().tint(Mono.muted).frame(maxWidth: .infinity).padding(.vertical, 12)
            }
        }
    }
}

private struct ThemeEditor: View {
    let refresh: () -> Void
    let publish: ((ThemeSpec) async -> Void)?
    let signIn: () -> Void
    @Environment(Router.self) private var router
    @State private var confirming = false
    @State private var publishing = false

    var body: some View {
        let store = CustomThemeStore.shared
        let spec = store.active
        VStack(alignment: .leading, spacing: 0) {
            EditorTextField(title: "Name", value: spec.name) { v in store.edit { $0.name = v } }
            EditorTextField(title: "Author", value: spec.author) { v in store.edit { $0.author = v } }
            picker("Scheme", value: spec.scheme, options: [("dark", "Dark"), ("light", "Light")]) { v in store.edit { $0.scheme = v } }

            ThemeSectionTitle(text: "Colors")
            ForEach(ThemeColorKey.allCases) { key in
                ThemeColorRow(key: key, value: key.get(spec.colors)) { hex in
                    store.edit { key.set(&$0.colors, hex) }
                    if key == .accent { refresh() }
                }
            }

            ThemeSectionTitle(text: "Fonts")
            EditorTextField(title: "Body font", value: spec.fonts.body, placeholder: "Inter", commitOnSubmit: true) { v in store.edit { $0.fonts.body = v } }
            EditorTextField(title: "Display font", value: spec.fonts.display, placeholder: "Same as body", commitOnSubmit: true) { v in store.edit { $0.fonts.display = v } }
            Text("Any family from Google Fonts, e.g. Space Grotesk.")
                .mono(.bodySmall)
                .foregroundStyle(Mono.muted)
                .padding(.horizontal, 20)
                .padding(.top, 4)

            ThemeSectionTitle(text: "Scale")
            slider("Text size", value: spec.scale.text, range: 0.8...1.4, step: 0.05) { v in store.edit { $0.scale.text = v } }
            slider("Font weight", value: spec.scale.weight, range: 0.8...1.3, step: 0.05) { v in store.edit { $0.scale.weight = v } }
            slider("Corner radius", value: spec.scale.radius, range: 0...2.5, step: 0.1) { v in store.edit { $0.scale.radius = v } }
            slider("Spacing", value: spec.scale.density, range: 0.7...1.4, step: 0.05) { v in store.edit { $0.scale.density = v } }

            ThemeSectionTitle(text: "Layout")
            picker("Covers", value: spec.layout.covers, options: [("rounded", "Rounded"), ("square", "Square"), ("circle", "Circle")]) { v in store.edit { $0.layout.covers = v } }
            picker("Cards", value: spec.layout.cards, options: [("small", "Small"), ("medium", "Medium"), ("large", "Large")]) { v in store.edit { $0.layout.cards = v } }
            picker("Player", value: spec.layout.player, options: [("floating", "Floating"), ("docked", "Docked"), ("minimal", "Minimal")]) { v in store.edit { $0.layout.player = v } }
            picker("Headings", value: spec.layout.headings, options: [("normal", "Normal"), ("upper", "Upper"), ("lower", "Lower")]) { v in store.edit { $0.layout.headings = v } }

            ThemeSectionTitle(text: "Effects")
            toggle("Liquid Glass", "See-through bars, buttons and menus", isOn: spec.effects.glass) { v in store.edit { $0.effects.glass = v } }
            toggle("Shadows", "Drop shadows under covers and popups", isOn: spec.effects.shadows) { v in store.edit { $0.effects.shadows = v } }
            toggle("Borders", "Outlines and dividers", isOn: spec.effects.borders) { v in store.edit { $0.effects.borders = v } }
            slider("Glow", value: spec.effects.glow, range: 0...1, step: 0.05) { v in store.edit { $0.effects.glow = v } }

            HStack(spacing: 10) {
                PillButton(title: String(localized: "Save to My themes"), icon: "square.and.arrow.down.on.square", filled: true) {
                    store.save(store.active)
                    router.showToast(String(localized: "Saved to My themes"))
                }
                PillButton(title: String(localized: "Reset")) {
                    withAnimation(.easeInOut(duration: 0.25)) { store.reset() }
                    refresh()
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 28)
            Group {
                if publish != nil {
                    PillButton(title: String(localized: "Publish"), icon: "globe") { confirming = true }
                        .disabled(publishing)
                } else {
                    PillButton(title: String(localized: "Sign in to publish"), icon: "person.crop.circle", action: signIn)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 10)
        }
        .alert(String(localized: "Publish “\(spec.name)”?"), isPresented: $confirming) {
            Button("Publish") {
                guard let publish else { return }
                let current = store.active
                publishing = true
                Task {
                    await publish(current)
                    publishing = false
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Anyone will be able to find and apply it in Community themes. You can unpublish it later.")
        }
    }

    private func picker(_ title: LocalizedStringKey, value: String, options: [(String, LocalizedStringKey)], set: @escaping @Sendable (String) -> Void) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).mono(.titleSmall).foregroundStyle(Mono.text)
            Picker(title, selection: Binding(get: { value }, set: set)) {
                ForEach(options, id: \.0) { Text($0.1).tag($0.0) }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 8)
    }

    private func slider(_ title: LocalizedStringKey, value: Double, range: ClosedRange<Double>, step: Double, set: @escaping @Sendable (Double) -> Void) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title).mono(.titleSmall).foregroundStyle(Mono.text)
                Spacer()
                Text(value.formatted(.number.precision(.fractionLength(2)))).mono(.labelMedium).foregroundStyle(Mono.muted).monospacedDigit()
            }
            Slider(value: Binding(get: { value }, set: set), in: range, step: step)
                .tint(Mono.text)
                .accessibilityLabel(Text(title))
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }

    private func toggle(_ title: LocalizedStringKey, _ subtitle: LocalizedStringKey, isOn: Bool, set: @escaping @Sendable (Bool) -> Void) -> some View {
        Toggle(isOn: Binding(get: { isOn }, set: set)) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).mono(.titleSmall).foregroundStyle(Mono.text)
                Text(subtitle).mono(.bodySmall).foregroundStyle(Mono.muted)
            }
        }
        .toggleStyle(LabeledMonoToggle())
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }
}

private struct EditorTextField: View {
    let title: LocalizedStringKey
    let value: String
    var placeholder: LocalizedStringKey = ""
    var commitOnSubmit = false
    let commit: (String) -> Void
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).mono(.titleSmall).foregroundStyle(Mono.text)
            TextField(placeholder, text: $text)
                .focused($focused)
                .submitLabel(.done)
                .autocorrectionDisabled()
                .font(.system(size: 15))
                .foregroundStyle(Mono.text)
                .padding(.horizontal, 12)
                .padding(.vertical, 10)
                .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                .onSubmit { commit(text); text = value }
                .onChange(of: text) { if !commitOnSubmit, focused { commit(text) } }
                .onChange(of: focused) { _, f in
                    if !f {
                        if commitOnSubmit, text != value { commit(text) }
                        text = value
                    }
                }
                .onChange(of: value) { if !focused { text = value } }
                .onAppear { text = value }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }
}

private enum ThemeColorKey: String, CaseIterable, Identifiable {
    case background, surface, surface2, surface3, border, text, muted, accent, onAccent, danger

    var id: String { rawValue }

    var title: LocalizedStringKey {
        switch self {
        case .background: "Background"
        case .surface: "Surface"
        case .surface2: "Raised surface"
        case .surface3: "Elevated surface"
        case .border: "Border"
        case .text: "Text"
        case .muted: "Muted text"
        case .accent: "Accent"
        case .onAccent: "Text on accent"
        case .danger: "Danger"
        }
    }

    func get(_ c: ThemeColors) -> String {
        switch self {
        case .background: c.background
        case .surface: c.surface
        case .surface2: c.surface2
        case .surface3: c.surface3
        case .border: c.border
        case .text: c.text
        case .muted: c.muted
        case .accent: c.accent
        case .onAccent: c.onAccent
        case .danger: c.danger
        }
    }

    func set(_ c: inout ThemeColors, _ v: String) {
        switch self {
        case .background: c.background = v
        case .surface: c.surface = v
        case .surface2: c.surface2 = v
        case .surface3: c.surface3 = v
        case .border: c.border = v
        case .text: c.text = v
        case .muted: c.muted = v
        case .accent: c.accent = v
        case .onAccent: c.onAccent = v
        case .danger: c.danger = v
        }
    }
}

private struct ThemeColorRow: View {
    let key: ThemeColorKey
    let value: String
    let commit: (String) -> Void
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        HStack(spacing: 12) {
            ColorPicker(selection: Binding(get: { Color(hexString: value) }, set: { commit($0.hexString) }), supportsOpacity: false) {
                Text(key.title).mono(.titleSmall).foregroundStyle(Mono.text)
            }
            TextField("#000000", text: $text)
                .focused($focused)
                .submitLabel(.done)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.system(size: 14, design: .monospaced))
                .foregroundStyle(Mono.text)
                .multilineTextAlignment(.center)
                .frame(width: 92)
                .padding(.vertical, 7)
                .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                .onSubmit(apply)
                .onChange(of: focused) { _, f in if !f { apply() } }
                .onChange(of: value) { if !focused { text = value } }
                .onAppear { text = value }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 4)
    }

    private func apply() {
        let raw = text.trimmingCharacters(in: .whitespaces).lowercased()
        let hex = raw.hasPrefix("#") ? raw : "#" + raw
        let body = hex.dropFirst()
        if (body.count == 6 || body.count == 3), body.allSatisfy(\.isHexDigit), hex != value {
            commit(hex)
        }
        text = value
    }
}
