import MonochromeCore
import SwiftUI

private let nameLimit = 64

func peopleCount(_ n: Int) -> String {
    String(localized: "\(n) people", comment: "Number of people in a shared playlist, e.g. \"3 people\".")
}

private extension PlaylistMember {
    var label: String { name ?? String(localized: "Someone", comment: "Stands in for a member without a display name.") }
}

private struct MemberAvatar: View {
    let member: PlaylistMember
    let size: CGFloat

    var body: some View {
        if member.avatar == nil, let initial = member.name?.trimmingCharacters(in: .whitespaces).first {
            Text(String(initial).uppercased())
                .font(.system(size: size * 0.46, weight: .semibold))
                .foregroundStyle(Mono.text)
                .frame(width: size, height: size)
                .background(Mono.elevated, in: Circle())
        } else {
            Artwork(url: member.avatar, circle: true, pixels: 132).frame(width: size, height: size)
        }
    }
}

struct AddedBy: View {
    let playlist: UserPlaylist
    let trackId: String

    var body: some View {
        if let shared = playlist.shared, shared.members.count > 1, let id = shared.addedBy[trackId], let member = shared.members.first(where: { $0.id == id }) {
            MemberAvatar(member: member, size: 22)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(String(localized: "Added by \(member.label)", comment: "Screen reader label for the small picture next to a song. %@ is a person's name."))
        }
    }
}

private struct WideButton: View {
    let title: String
    var busy = false
    var enabled = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            ZStack {
                if busy { ProgressView().tint(Mono.muted) } else { Text(title).mono(.labelLarge) }
            }
            .foregroundStyle(enabled && !busy ? Mono.onText : Mono.muted)
            .frame(maxWidth: .infinity)
            .frame(height: 48)
            .background(enabled && !busy ? Mono.text : Mono.elevated, in: Capsule())
        }
        .buttonStyle(PressStyle(scale: 0.98))
        .disabled(!enabled || busy)
    }
}

private struct SoftButton: View {
    let title: String
    var icon: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { Image(systemName: icon).font(.system(size: 15, weight: .semibold)) }
                Text(title).mono(.labelLarge)
            }
            .foregroundStyle(Mono.text)
            .padding(.horizontal, 18)
            .frame(height: 40)
            .background(Mono.text.opacity(0.1), in: Capsule())
        }
        .buttonStyle(PressStyle())
    }
}

private struct Hint: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View {
        Text(text).mono(.bodyMedium).foregroundStyle(Mono.muted).frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
    }
}

private struct Problem: View {
    let text: String?
    var body: some View {
        if let text { Text(text).mono(.bodyMedium).foregroundStyle(Mono.error).frame(maxWidth: .infinity, alignment: .leading) }
    }
}

private struct NameField: View {
    @Binding var name: String

    var body: some View {
        EditorField(
            label: String(localized: "Your name", comment: "Text field label: the display name others will see."),
            text: Binding(get: { name }, set: { name = String($0.prefix(nameLimit)) }),
            hint: String(localized: "Others in the playlist see this. It also becomes the display name on your profile.", comment: "Hint under the \"Your name\" field.")
        )
    }
}

private func failure(_ error: Error) -> String {
    if let e = error as? CoreError { return MonoError(e).localizedDescription }
    return error.localizedDescription
}

struct CollaborateSheet: View {
    let playlist: UserPlaylist
    let onLeave: () -> Void
    @Environment(AppModel.self) private var model
    @Environment(AccountStore.self) private var account
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var busy = false
    @State private var problem: String?
    @State private var nameless: Bool?
    @State private var name = ""
    @State private var removing: PlaylistMember?
    @State private var leaving = false
    @State private var note: String?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text("Collaborate on \(playlist.name)").mono(.titleLarge).foregroundStyle(Mono.text)
                if let shared = playlist.shared { people(shared) } else { start }
                Problem(text: problem)
            }
            .padding(20)
            .padding(.top, 12)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
        .sheetChrome()
        .task(id: account.user?.id) {
            guard account.user != nil, playlist.shared == nil else { return }
            nameless = (try? await model.data.shared.needsName()) ?? false
            if name.isEmpty { name = String((account.user?.name ?? "").prefix(nameLimit)) }
        }
        .alert(String(localized: "Remove \(removing?.label ?? "")?", comment: "Confirmation dialog title. %@ is a person's name."), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { m in
            Button("Cancel", role: .cancel) {}
            Button("Remove", role: .destructive) { run { try await model.data.shared.removeMember(id: playlist.id, member: m.id) } }
        } message: { _ in
            Text("They lose the playlist, and the invite link changes so they can't use the old one. Songs they added stay.")
        }
        .alert("Leave playlist?", isPresented: $leaving) {
            Button("Cancel", role: .cancel) {}
            Button("Leave", role: .destructive) { dismiss(); onLeave() }
        } message: {
            Text("\"\(playlist.name)\" disappears from your library. Songs you added stay for the others.")
        }
    }

    @ViewBuilder private var start: some View {
        Hint(String(localized: "Turn this into a shared playlist and invite people with a link.", comment: "Sheet intro above the invite button."))
        point("music.note.list", String(localized: "Everyone who joins can add, remove and reorder songs. You keep control of the name, cover and who's in it.", comment: "Sheet point: what people who join can do."))
        point("person.2", String(localized: "People in the playlist see each other's display name and who added each song. Emails stay private.", comment: "Sheet point: what people in the playlist see about each other."))
        point("wifi", String(localized: "Changes show up for everyone right away. You need to be online to make them.", comment: "Sheet point: edits need an internet connection."))
        if account.user == nil {
            Hint(String(localized: "You need a Monochrome account to share playlists.", comment: "Sheet text when signed out. Keep \"Monochrome\" untranslated."))
            WideButton(title: String(localized: "Sign in")) {
                dismiss()
                router.open(.login)
            }
        } else {
            if nameless == true { NameField(name: $name) }
            WideButton(title: String(localized: "Create invite link", comment: "Button: turns the playlist into a shared one and makes its invite link."), busy: busy || nameless == nil, enabled: nameless != true || !trimmed.isEmpty) {
                let own = nameless == true ? trimmed : nil
                run { try await model.data.shared.create(id: playlist.id, displayName: own) }
            }
        }
    }

    private var trimmed: String { name.trimmingCharacters(in: .whitespaces) }

    @ViewBuilder private func people(_ shared: SharedInfo) -> some View {
        if shared.owner { link(shared.invite) }
        VStack(alignment: .leading, spacing: 4) {
            Text(peopleCount(shared.members.count)).mono(.titleMedium).foregroundStyle(Mono.text).padding(.bottom, 4)
            ForEach(shared.members, id: \.id) { m in
                HStack(spacing: 12) {
                    MemberAvatar(member: m, size: 36).accessibilityHidden(true)
                    Text(m.label).mono(.bodyLarge).foregroundStyle(Mono.text).lineLimit(1)
                    Spacer()
                    Text(tags(m)).mono(.bodyMedium).foregroundStyle(Mono.muted)
                    if shared.owner, !m.owner {
                        IconButton(icon: "xmark", size: 15, color: Mono.muted, frame: 40) { removing = m }
                            .accessibilityLabel("Remove \(m.label)")
                    }
                }
                .frame(height: 50)
            }
        }
        if !shared.owner {
            SoftButton(title: String(localized: "Leave playlist", comment: "Menu item and button: leave someone else's shared playlist.")) { leaving = true }
        }
    }

    private func tags(_ m: PlaylistMember) -> String {
        [
            m.you ? String(localized: "You", comment: "Tag next to yourself in the member list.") : nil,
            m.owner ? String(localized: "Owner", comment: "Tag next to the playlist owner.") : nil,
        ].compactMap { $0 }.joined(separator: " · ")
    }

    @ViewBuilder private func link(_ invite: String?) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let invite {
                let url = MenuStore.link("join", invite)
                Text(url.absoluteString).mono(.bodyLarge).foregroundStyle(Mono.text).textSelection(.enabled)
                HStack(spacing: 10) {
                    ShareLink(item: url) {
                        HStack(spacing: 6) {
                            Image(systemName: "square.and.arrow.up").font(.system(size: 15, weight: .semibold))
                            Text("Send link").mono(.labelLarge)
                        }
                        .foregroundStyle(Mono.onText)
                        .padding(.horizontal, 18)
                        .frame(height: 40)
                        .background(Mono.text, in: Capsule())
                    }
                    SoftButton(title: String(localized: "Copy", comment: "Button: copy the invite link. Short."), icon: "doc.on.doc") {
                        UIPasteboard.general.string = url.absoluteString
                        note = String(localized: "Link copied to clipboard!")
                    }
                }
                Hint(note ?? String(localized: "Anyone with this link can join until you reset it or turn it off.", comment: "Hint under the invite link."))
                HStack(spacing: 10) {
                    SoftButton(title: String(localized: "Reset link", comment: "Button: replace the invite link with a new one. Short.")) {
                        run(done: String(localized: "The old link no longer works", comment: "Shown after replacing the invite link.")) { try await model.data.shared.setInvite(id: playlist.id, on: true) }
                    }
                    SoftButton(title: String(localized: "Turn off")) {
                        run { try await model.data.shared.setInvite(id: playlist.id, on: false) }
                    }
                }
            } else {
                Hint(String(localized: "The invite link is off. Nobody new can join.", comment: "Shown when the owner turned the invite link off."))
                SoftButton(title: String(localized: "Turn on invite link", comment: "Button: make an invite link again."), icon: "link") {
                    run { try await model.data.shared.setInvite(id: playlist.id, on: true) }
                }
            }
        }
        .disabled(busy)
    }

    private func point(_ icon: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: icon).font(.system(size: 16)).foregroundStyle(Mono.muted).frame(width: 22)
            Text(text).mono(.bodyMedium).foregroundStyle(Mono.text).fixedSize(horizontal: false, vertical: true)
        }
    }

    private func run(done: String? = nil, _ block: @escaping () async throws -> Void) {
        guard !busy else { return }
        busy = true
        problem = nil
        note = nil
        Task {
            do {
                try await block()
                note = done
            } catch { problem = failure(error) }
            busy = false
        }
    }
}

struct Invite: Identifiable, Equatable {
    let id: String
}

struct JoinSheet: View {
    let code: String
    @Environment(AppModel.self) private var model
    @Environment(AccountStore.self) private var account
    @Environment(LibraryStore.self) private var library
    @Environment(Router.self) private var router
    @Environment(\.dismiss) private var dismiss
    @State private var preview: InvitePreview?
    @State private var loading = true
    @State private var problem: String?
    @State private var attempt = 0
    @State private var busy = false
    @State private var name = ""

    var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                if loading {
                    ProgressView().tint(Mono.text).frame(maxWidth: .infinity, minHeight: 260)
                } else if let preview {
                    content(preview)
                } else if let problem {
                    MessageState(icon: "wifi.exclamationmark", title: problem, action: String(localized: "Try again"), onAction: { attempt += 1 })
                } else {
                    MessageState(
                        icon: "link",
                        title: String(localized: "This invite link doesn't work", comment: "Title when an invite link is no longer valid."),
                        message: String(localized: "It may have been reset or turned off. Ask for a new one.", comment: "Body when an invite link is no longer valid.")
                    )
                }
            }
            .padding(20)
            .padding(.top, 12)
        }
        .scrollBounceBehavior(.basedOnSize)
        .presentationDetents([.fraction(0.65), .large])
        .presentationDragIndicator(.visible)
        .sheetChrome()
        .task(id: "\(attempt)\(account.user?.id ?? "")") {
            loading = true
            problem = nil
            if name.isEmpty { name = String((account.user?.name ?? "").prefix(nameLimit)) }
            do { preview = try await model.data.shared.preview(code: code) } catch {
                preview = nil
                problem = failure(error)
            }
            loading = false
        }
    }

    @ViewBuilder private func content(_ p: InvitePreview) -> some View {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        Artwork(url: p.cover, radius: 6, pixels: 480).frame(width: 120, height: 120)
        VStack(spacing: 6) {
            Text(p.name).mono(.headlineSmall).foregroundStyle(Mono.text)
            Text(p.ownerName.map { String(localized: "\($0) invited you to a shared playlist", comment: "Invite: who sent it. %@ is a person's name.") } ?? String(localized: "You're invited to a shared playlist", comment: "Invite when the owner has no name."))
                .mono(.bodyMedium).foregroundStyle(Mono.muted)
            Text("\(songCount(Int(p.trackCount))) · \(peopleCount(Int(p.memberCount)))" as String).mono(.bodyMedium).foregroundStyle(Mono.muted)
        }
        .multilineTextAlignment(.center)
        Hint(String(localized: "Once you join, you can add, remove and reorder songs. Others in it see your display name.", comment: "Invite: what joining does."))
        if account.user != nil, p.needsName { NameField(name: $name) }
        Problem(text: problem)
        if account.user == nil {
            WideButton(title: String(localized: "Sign in to join", comment: "Button on an invite when signed out.")) {
                router.waitingInvite = code
                dismiss()
                router.open(.login)
            }
        } else {
            WideButton(title: String(localized: "Join playlist", comment: "Button: accept the invite."), busy: busy, enabled: !p.needsName || !trimmed.isEmpty) {
                join(p, name: p.needsName ? trimmed : nil)
            }
        }
    }

    private func join(_ p: InvitePreview, name: String?) {
        busy = true
        problem = nil
        Task {
            do {
                let id: String
                if let own = p.id, library.playlist(own) != nil { id = own } else { id = try await model.data.shared.join(code: code, displayName: name) }
                library.refreshPlaylists()
                dismiss()
                router.open(.playlist(id))
            } catch { problem = failure(error) }
            busy = false
        }
    }
}
