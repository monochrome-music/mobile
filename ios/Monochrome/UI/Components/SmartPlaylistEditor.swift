import MonochromeCore
import SwiftUI

private struct RuleItem: Identifiable {
    let id = UUID()
    var rule: SmartRule
}

private func fieldLabel(_ f: String) -> String {
    switch f {
    case "liked": String(localized: "Liked")
    case "artist": String(localized: "Artist")
    case "album": String(localized: "Album")
    case "title": String(localized: "Title")
    case "year": String(localized: "Year")
    case "playCount": String(localized: "Play count")
    case "skipCount": String(localized: "Skip count")
    case "likedAt": String(localized: "Date liked")
    case "lastPlayed": String(localized: "Last played")
    default: String(localized: "Last skipped")
    }
}

private func opLabel(_ op: String) -> String {
    switch op {
    case "is": String(localized: "is")
    case "isNot": String(localized: "is not")
    case "contains": String(localized: "contains")
    case "notContains": String(localized: "does not contain")
    case "atLeast": String(localized: "is at least")
    case "atMost": String(localized: "is at most")
    case "inLast": String(localized: "in the last (days)")
    default: String(localized: "not in the last (days)")
    }
}

private func sortLabel(_ s: String) -> String {
    switch s {
    case "recentlyLiked": String(localized: "Recently liked")
    case "mostPlayed": String(localized: "Most played")
    case "leastPlayed": String(localized: "Least played")
    case "recentlyPlayed": String(localized: "Recently played")
    case "leastRecentlyPlayed": String(localized: "Least recently played")
    case "newest": String(localized: "Newest release")
    case "oldest": String(localized: "Oldest release")
    case "title": String(localized: "Title")
    case "artist": String(localized: "Artist")
    default: String(localized: "Random, changes daily")
    }
}

private func matchLabel(_ m: String) -> String {
    m == "any" ? String(localized: "Match any rule") : String(localized: "Match all rules")
}

private func flagLabel(_ v: String) -> String {
    v == "true" ? String(localized: "Yes") : String(localized: "No")
}

private struct Choice: View {
    let name: String
    let value: String
    let options: [String]
    let label: (String) -> String
    let pick: (String) -> Void

    var body: some View {
        Menu {
            Picker(name, selection: Binding(get: { value }, set: pick)) {
                ForEach(options, id: \.self) { Text(label($0)).tag($0) }
            }
        } label: {
            HStack(spacing: 6) {
                Text(label(value)).font(.system(size: 15)).foregroundStyle(Mono.text).lineLimit(1)
                Spacer(minLength: 0)
                if options.count > 1 {
                    Image(systemName: "chevron.up.chevron.down").font(.system(size: 11, weight: .semibold)).foregroundStyle(Mono.muted)
                }
            }
            .padding(.horizontal, 12)
            .frame(height: 42)
            .frame(maxWidth: .infinity)
            .background(Mono.elevated, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        }
        .disabled(options.count < 2)
        .accessibilityLabel(name)
        .accessibilityValue(label(value))
    }
}

private struct RuleRow: View {
    @Binding var rule: SmartRule
    let onRemove: () -> Void

    var body: some View {
        let ops = smartOps(field: rule.field)
        let date = ops.contains("inLast")
        let number = date || ops.contains("atLeast")
        HStack(alignment: .top, spacing: 0) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Choice(name: String(localized: "Field"), value: rule.field, options: smartFields(), label: fieldLabel) { rule = smartNewRule(field: $0) }
                    Choice(name: String(localized: "Condition"), value: rule.op, options: ops, label: opLabel) { rule.op = $0 }
                }
                if rule.field == "liked" {
                    Choice(name: String(localized: "Value"), value: rule.value, options: ["true", "false"], label: flagLabel) { rule.value = $0 }
                } else {
                    EditorField(
                        label: date ? String(localized: "Days") : String(localized: "Value"),
                        text: Binding(get: { rule.value }, set: { rule.value = number ? digits($0) : String($0.prefix(200)) }),
                        keyboard: number ? .numberPad : .default
                    )
                }
            }
            IconButton(icon: "xmark", size: 15, color: Mono.muted, frame: 42, action: onRemove)
                .accessibilityLabel("Remove rule")
        }
    }
}

private func digits(_ s: String) -> String { String(s.filter { $0.isASCII && $0.isNumber }.prefix(6)) }

struct SmartPlaylistEditor: View {
    let initial: UserPlaylist?
    let onSave: (String, SmartRules) -> Void
    @Environment(LibraryStore.self) private var library
    @State private var name: String
    @State private var mode: String
    @State private var sort: String
    @State private var limit: String
    @State private var rows: [RuleItem]
    @State private var count: Int?

    init(initial: UserPlaylist?, onSave: @escaping (String, SmartRules) -> Void) {
        self.initial = initial
        self.onSave = onSave
        let from = initial?.smart
        _name = State(initialValue: initial?.name ?? "")
        _mode = State(initialValue: from?.mode ?? "all")
        _sort = State(initialValue: from?.sort ?? "recentlyLiked")
        _limit = State(initialValue: from?.limit.flatMap { $0 > 0 ? String($0) : nil } ?? "")
        _rows = State(initialValue: (from?.rules ?? [smartNewRule(field: "liked")]).map { RuleItem(rule: $0) })
    }

    var body: some View {
        let rules = SmartRules(mode: mode, rules: rows.map(\.rule), sort: sort, limit: UInt32(limit).flatMap { $0 > 0 ? $0 : nil })
        let complete = smartSupported(rules: rules)
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        EditorScaffold(
            title: initial == nil ? String(localized: "New smart playlist") : String(localized: "Edit smart playlist"),
            confirm: initial == nil ? String(localized: "Create") : String(localized: "Save"),
            canSave: complete && !trimmed.isEmpty
        ) {
            onSave(trimmed, rules)
        } content: {
            Text("Fills itself with songs from your likes, playlists and history.").mono(.bodyMedium).foregroundStyle(Mono.muted)
            EditorField(label: String(localized: "Name"), text: Binding(get: { name }, set: { name = String($0.prefix(100)) }))
            if rows.count > 1 {
                Choice(name: String(localized: "Match"), value: mode, options: ["all", "any"], label: matchLabel) { mode = $0 }
            }
            ForEach($rows) { $row in
                RuleRow(rule: $row.rule) { rows.removeAll { $0.id == row.id } }
            }
            Button { rows.append(RuleItem(rule: smartNewRule(field: "artist"))) } label: {
                Label("Add rule", systemImage: "plus").font(.system(size: 15, weight: .semibold)).foregroundStyle(Mono.text)
                    .frame(height: 38).contentShape(Rectangle())
            }
            VStack(alignment: .leading, spacing: 6) {
                Text("Sort by").mono(.labelMedium).foregroundStyle(Mono.muted)
                Choice(name: String(localized: "Sort by"), value: sort, options: smartSorts(), label: sortLabel) { sort = $0 }
            }
            EditorField(label: String(localized: "Song limit"), text: Binding(get: { limit }, set: { limit = digits($0) }), keyboard: .numberPad, hint: rules.limit == nil ? String(localized: "No limit") : nil)
            if let count { Text("\(count) songs match.").mono(.bodyMedium).foregroundStyle(Mono.text) }
            Text("Plays and skips are counted separately on each device.").mono(.bodySmall).foregroundStyle(Mono.muted)
        }
        .task(id: rules) {
            let n = complete ? await library.smartCount(rules) : nil
            if !Task.isCancelled { count = n }
        }
    }
}
