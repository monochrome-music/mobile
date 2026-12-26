import Foundation
import MonochromeCore

func coreText(_ text: String) -> String {
    guard let m = coreMessage(text: text) else { return text }
    switch m {
    case .sessionExpired:
        return String(localized: "Your session expired. Sign in again.", comment: "Toast when the saved sign-in is no longer valid.")
    case .signInFailed(let reason):
        return String(localized: "Sign in failed: \(reason)", comment: "Toast when signing in through a browser/provider failed. %@ is the reason returned by the sign-in provider (may be English).")
    case .accountLoadFailed:
        return String(localized: "Signed in, but couldn't load your account. Check your connection.", comment: "Toast after a successful sign-in when the account details could not be loaded.")
    case .verifyEmail:
        return String(localized: "Check your inbox to verify your email, then sign in.", comment: "Sign-in error when the account still needs email verification.")
    case .signInStartFailed:
        return String(localized: "Couldn't start sign in. Try again.", comment: "Error when the browser sign-in (Google, GitHub, …) could not be started.")
    case .invalidCredentials:
        return String(localized: "Invalid email or password", comment: "Sign-in error for a wrong email address or password.")
    case .tooManyAttempts:
        return String(localized: "Too many attempts. Try again in a moment.", comment: "Sign-in error when the server rate-limits the user.")
    case .somethingWentWrong(let code):
        return String(localized: "Something went wrong (\(Int(code)))", comment: "Generic account error. %lld is the HTTP status code, e.g. 500.")
    case .malformedResponse:
        return String(localized: "Malformed response", comment: "Error when the server answered with data the app could not read.")
    case .malformedTrack:
        return String(localized: "Malformed track", comment: "Error when the server sent unreadable song data.")
    case .malformedAlbum:
        return String(localized: "Malformed album", comment: "Error when the server sent unreadable album data.")
    case .malformedArtist:
        return String(localized: "Malformed artist", comment: "Error when the server sent unreadable artist data.")
    case .requestTimedOut:
        return String(localized: "Request timed out", comment: "Error when a network request took too long.")
    case .connectionFailed:
        return String(localized: "Couldn't connect. Check your connection.", comment: "Error when the device could not reach the server.")
    case .requestFailed:
        return String(localized: "Request failed", comment: "Generic network request error.")
    case .requestFailedCode(let code):
        return String(localized: "Request failed (\(Int(code)))", comment: "Network request error. %lld is the HTTP status code, e.g. 404.")
    case .sessionRequestFailed(let code):
        return String(localized: "Session request failed (\(Int(code)))", comment: "Error when the playback session could not be set up. %lld is the HTTP status code.")
    case .serverBusy:
        return String(localized: "Server busy", comment: "Error when the music server is overloaded.")
    case .emptyResponse:
        return String(localized: "Empty response from server", comment: "Sync error when the server returned nothing.")
    case .syncUnreachable:
        return String(localized: "Couldn't reach the sync server", comment: "Sync status when the library could not be synced with the account server.")
    case .trackNotFound:
        return String(localized: "Track not found", comment: "Error when the song a mix is based on no longer exists.")
    case .mixNoTracks:
        return String(localized: "Could not load mix details. No tracks found", comment: "Error when an auto-generated mix could not be built.")
    case .mixUnavailable:
        return String(localized: "Could not load mix details. This mix is no longer available", comment: "Error when a saved mix is gone.")
    case .noStream(let code):
        return String(localized: "No stream available (\(Int(code)))", comment: "Error when a song cannot be streamed. %lld is the HTTP status code.")
    case .downloadRestarted:
        return String(localized: "Download restarted", comment: "Download error: the download was restarted and this attempt dropped.")
    case .downloadInterrupted:
        return String(localized: "Download interrupted", comment: "Download error: the connection dropped while downloading.")
    case .downloadFailed(let code):
        return String(localized: "Download failed (\(Int(code)))", comment: "Download error. %lld is the HTTP status code.")
    case .downloadUnsupported:
        return String(localized: "This stream can't be downloaded", comment: "Download error when the song's stream format cannot be saved.")
    case .sharedSignIn:
        return String(localized: "Sign in to use shared playlists", comment: "Error when changing a shared playlist without being signed in.")
    case .sharedOwnerOnly:
        return String(localized: "Only the owner can do that", comment: "Error when a member tries something only the playlist owner may do.")
    case .sharedOffline:
        return String(localized: "You need to be online to change a shared playlist", comment: "Error when a shared playlist can't be changed without internet.")
    case .linkInvalid:
        return String(localized: "That isn't a playlist link we can read.", comment: "Error when the pasted text is not a supported playlist link.")
    case .linkNotFound:
        return String(localized: "That playlist wasn't found. Make sure it's public.", comment: "Error when the linked playlist is missing or private.")
    case .linkBusy:
        return String(localized: "Too many links in a short time. Try again in a few minutes.", comment: "Error when too many links were read in a short time.")
    case .linkFailed:
        return String(localized: "Couldn't read that playlist right now. Try again later.", comment: "Error when the linked playlist could not be loaded.")
    case .linkEmpty:
        return String(localized: "That playlist has no songs in it.", comment: "Error when the linked playlist has no songs.")
    case .usernameEmpty:
        return String(localized: "Username cannot be empty", comment: "Profile editor error when the username field is empty.")
    case .libraryImportFailed:
        return String(localized: "Failed to import library. Please check the file format.", comment: "Error when an imported library backup file is invalid.")
    case .settingsImportFailed:
        return String(localized: "Failed to import settings. Please check the file format.", comment: "Error when an imported settings backup file is invalid.")
    case .playlistParseFailed(let format, let detail):
        return String(localized: "Failed to parse \(format) file! \(detail)", comment: "Playlist import error. The first %@ is the file format (CSV, JSPF, XSPF, XML, M3U), the second a technical detail (English).")
    case .playlistNoTracks(let format):
        return String(localized: "No valid tracks found in the \(format) file! Please check the format.", comment: "Playlist import error. %@ is the file format (CSV, JSPF, XSPF, XML, M3U).")
    case .eqDataFetchFailed(let name):
        return String(localized: "Failed to fetch data for \(name)", comment: "AutoEQ error when headphone measurement data could not be downloaded. %@ is the headphone model name.")
    case .invalidTargetCurve:
        return String(localized: "Invalid target curve", comment: "AutoEQ error when the chosen target curve is unknown.")
    case .scrobbleAuthIncomplete:
        return String(localized: "Authorization was not completed", comment: "Scrobbling error when the user did not finish authorizing the app in the browser.")
    case .invalidListenBrainzToken:
        return String(localized: "Invalid ListenBrainz token", comment: "Scrobbling error when the entered ListenBrainz token is rejected. Keep \"ListenBrainz\".")
    }
}

private let coreMixFallback = "Mix"
private let coreMoreSuffix = " and more"
private let coreSeparator = ", "

func mixTitle(seed: String) -> String {
    String(localized: "\(seed) Mix", comment: "Title of an auto-generated mix based on a song or artist. %@ is the song title or artist name.")
}

func savedMixTitle(id: String, title: String) -> String {
    if let seed = savedMixSeed(id: id, title: title) { return mixTitle(seed: seed) }
    return title == coreMixFallback ? String(localized: "Mix") : title
}

func mixSummary(_ names: [String], more: Bool) -> String {
    let joined = names.joined(separator: String(localized: ", ", comment: "Separator placed between artist names in a list, e.g. \"Artist A, Artist B\". Keep the trailing space if your language uses one."))
    return more ? String(localized: "\(joined) and more", comment: "Mix description listing some of its artists when there are more. %@ is a list of up to three artist names.") : joined
}

func savedMixSubtitle(_ subtitle: String) -> String {
    if subtitle == coreMixFallback { return String(localized: "Mix") }
    let more = subtitle.hasSuffix(coreMoreSuffix)
    let names = more ? String(subtitle.dropLast(coreMoreSuffix.count)) : subtitle
    return mixSummary(names.components(separatedBy: coreSeparator), more: more)
}

func savedPlaylistSubtitle(_ ref: ItemRef) -> String {
    [
        String(localized: "Playlist"),
        ref.owner.map { String(localized: "by \($0)", comment: "Part of a saved playlist's subtitle naming its creator, e.g. \"Playlist · by Ann · 12 songs\". %@ is the user name. Short.") },
        ref.count.flatMap { $0 > 0 ? songCount($0) : nil },
    ].compactMap { $0 }.joined(separator: " · ")
}

extension Mix {
    var displayTitle: String { seed.map(mixTitle(seed:)) ?? savedMixTitle(id: id, title: title) }

    var displaySubtitle: String { summaryArtists.isEmpty ? savedMixSubtitle(subtitle) : mixSummary(summaryArtists, more: summaryMore) }
}

func radioName(_ title: String) -> String {
    let name = title.trimmingCharacters(in: .whitespacesAndNewlines)
    return name.isEmpty
        ? String(localized: "Radio")
        : String(localized: "\(name) Radio", comment: "Queue name of a radio station. %@ is the album/artist/song/playlist name it is based on.")
}

func missingTracksHeader(_ name: String) -> String {
    String(localized: "Missing songs from \(name) import:", comment: "First line of the copied list of songs that could not be imported. %@ is the playlist name.")
}

func formatSpeed(_ speed: Double) -> String {
    let f = NumberFormatter()
    f.locale = .autoupdatingCurrent
    f.minimumFractionDigits = 0
    f.maximumFractionDigits = 2
    let n = f.string(from: NSNumber(value: (speed * 100).rounded() / 100)) ?? String(speed)
    return String(localized: "\(n)x", comment: "Playback speed, e.g. \"1.25x\". %@ is a localized number. Short.")
}

extension SourceChoice {
    var label: String {
        switch self {
        case .automatic: String(localized: "Automatic")
        case .source1: String(localized: "Source 1")
        case .source2: String(localized: "Source 2")
        case .source3: String(localized: "Source 3")
        }
    }
}

extension AudioProbe {
    private var isFlac: Bool { codec == "flac" || lossless }

    private var codecName: String {
        if codec.contains("aac") || codec.contains("mp4") { return "AAC" }
        if codec.isEmpty { return String(localized: "LOSSY", comment: "Codec name used when the lossy codec is unknown, e.g. in the player quality badge. Short.") }
        return codec.uppercased()
    }

    private static func number(_ v: Double) -> String {
        let f = NumberFormatter()
        f.locale = .autoupdatingCurrent
        f.maximumFractionDigits = 1
        return f.string(from: NSNumber(value: v)) ?? String(v)
    }

    var label: String {
        if isFlac {
            guard let d = bitDepth, let r = sampleRate else { return "FLAC" }
            return "FLAC \(d)/\(Self.number(Double(r) / 1000))"
        }
        return bitrate.map { "\(codecName) \($0)" } ?? codecName
    }

    func details(excluded: Int, choice: SourceChoice?) -> [(String, String)] {
        var out: [(String, String)] = [(String(localized: "Source"), choice?.label ?? String(localized: "Auto"))]
        if isFlac {
            out.append((String(localized: "Format"), String(localized: "FLAC (lossless)", comment: "Value in the audio quality popup for lossless FLAC audio. FLAC is a format name; do not translate.")))
            if let d = bitDepth { out.append((String(localized: "Bit depth", comment: "Row label in the audio quality popup. Short."), String(localized: "\(d)-bit", comment: "Bit depth value, e.g. \"24-bit\". %lld is the number of bits. Short."))) }
            if let r = sampleRate { out.append((String(localized: "Sample rate", comment: "Row label in the audio quality popup. Short."), String(localized: "\(Self.number(Double(r) / 1000)) kHz", comment: "Sample rate value. %@ is a localized number such as \"44.1\". Short."))) }
        } else {
            out.append((String(localized: "Format"), String(localized: "\(codecName) (lossy)", comment: "Value in the audio quality popup for compressed audio. %@ is a codec name such as AAC.")))
            if let b = bitrate { out.append((String(localized: "Bitrate", comment: "Row label in the audio quality popup. Short."), String(localized: "\(b) kbps", comment: "Bitrate value. %lld is kilobits per second. Short."))) }
        }
        if let c = channels {
            let value = switch c {
            case 2: String(localized: "Stereo", comment: "Audio channel layout with two channels. Short.")
            case 1: String(localized: "Mono", comment: "Audio channel layout with one channel (not the app name). Short.")
            default: Self.number(Double(c))
            }
            out.append((String(localized: "Channels", comment: "Row label in the audio quality popup: number of audio channels. Short."), value))
        }
        if excluded > 0 {
            out.append((String(localized: "Note", comment: "Row label in the audio quality popup for an extra remark. Short."), String(localized: "Switched after \(excluded) sources failed", comment: "Audio quality note: playback switched to another stream source after some failed. %lld is how many sources failed.")))
        }
        return out
    }
}

func themeName(id: String, fallback: String) -> String {
    switch id {
    case "system": String(localized: "System", comment: "Theme name: follows the system light/dark setting. Short.")
    case "monochrome": String(localized: "Black", comment: "Theme name: pure black theme. Short.")
    case "dark": String(localized: "Dark", comment: "Theme name. Short.")
    case "white": String(localized: "White", comment: "Theme name: light theme. Short.")
    case "ocean": String(localized: "Ocean", comment: "Theme name: blue color theme. Short.")
    case "purple": String(localized: "Purple", comment: "Theme name: purple color theme. Short.")
    case "forest": String(localized: "Forest", comment: "Theme name: green color theme. Short.")
    default: fallback
    }
}

func accentName(id: String, fallback: String) -> String {
    switch id {
    case "red": String(localized: "Red", comment: "Accent color name. Short.")
    case "orange": String(localized: "Orange", comment: "Accent color name. Short.")
    case "amber": String(localized: "Amber", comment: "Accent color name. Short.")
    case "lime": String(localized: "Lime", comment: "Accent color name. Short.")
    case "green": String(localized: "Green", comment: "Accent color name. Short.")
    case "teal": String(localized: "Teal", comment: "Accent color name. Short.")
    case "sky": String(localized: "Sky", comment: "Accent color name (light blue). Short.")
    case "blue": String(localized: "Blue", comment: "Accent color name. Short.")
    case "violet": String(localized: "Violet", comment: "Accent color name. Short.")
    case "pink": String(localized: "Pink", comment: "Accent color name. Short.")
    default: fallback
    }
}
