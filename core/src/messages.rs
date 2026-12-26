#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum CoreMessage {
    SessionExpired,
    SignInFailed { reason: String },
    AccountLoadFailed,
    VerifyEmail,
    SignInStartFailed,
    InvalidCredentials,
    TooManyAttempts,
    SomethingWentWrong { code: u16 },
    MalformedResponse,
    MalformedTrack,
    MalformedAlbum,
    MalformedArtist,
    RequestTimedOut,
    ConnectionFailed,
    RequestFailed,
    RequestFailedCode { code: u16 },
    SessionRequestFailed { code: u16 },
    ServerBusy,
    EmptyResponse,
    SyncUnreachable,
    TrackNotFound,
    MixNoTracks,
    MixUnavailable,
    NoStream { code: u16 },
    DownloadRestarted,
    DownloadInterrupted,
    DownloadFailed { code: u16 },
    DownloadUnsupported,
    UsernameEmpty,
    LibraryImportFailed,
    SettingsImportFailed,
    PlaylistParseFailed { format: String, detail: String },
    PlaylistNoTracks { format: String },
    EqDataFetchFailed { name: String },
    InvalidTargetCurve,
    ScrobbleAuthIncomplete,
    InvalidListenBrainzToken,
    SharedSignIn,
    SharedOwnerOnly,
    SharedOffline,
    LinkInvalid,
    LinkNotFound,
    LinkBusy,
    LinkFailed,
    LinkEmpty,
}

const FIXED: &[CoreMessage] = &[
    CoreMessage::SessionExpired,
    CoreMessage::AccountLoadFailed,
    CoreMessage::VerifyEmail,
    CoreMessage::SignInStartFailed,
    CoreMessage::InvalidCredentials,
    CoreMessage::TooManyAttempts,
    CoreMessage::MalformedResponse,
    CoreMessage::MalformedTrack,
    CoreMessage::MalformedAlbum,
    CoreMessage::MalformedArtist,
    CoreMessage::RequestTimedOut,
    CoreMessage::ConnectionFailed,
    CoreMessage::RequestFailed,
    CoreMessage::ServerBusy,
    CoreMessage::EmptyResponse,
    CoreMessage::SyncUnreachable,
    CoreMessage::TrackNotFound,
    CoreMessage::MixNoTracks,
    CoreMessage::MixUnavailable,
    CoreMessage::DownloadRestarted,
    CoreMessage::DownloadInterrupted,
    CoreMessage::DownloadUnsupported,
    CoreMessage::UsernameEmpty,
    CoreMessage::LibraryImportFailed,
    CoreMessage::SettingsImportFailed,
    CoreMessage::InvalidTargetCurve,
    CoreMessage::ScrobbleAuthIncomplete,
    CoreMessage::InvalidListenBrainzToken,
    CoreMessage::SharedSignIn,
    CoreMessage::SharedOwnerOnly,
    CoreMessage::SharedOffline,
    CoreMessage::LinkInvalid,
    CoreMessage::LinkNotFound,
    CoreMessage::LinkBusy,
    CoreMessage::LinkFailed,
    CoreMessage::LinkEmpty,
];

impl CoreMessage {
    pub fn text(&self) -> String {
        use CoreMessage::*;
        match self {
            SessionExpired => "Your session expired. Sign in again.".into(),
            SignInFailed { reason } => format!("Sign in failed: {reason}"),
            AccountLoadFailed => "Signed in, but couldn't load your account. Check your connection.".into(),
            VerifyEmail => "Check your inbox to verify your email, then sign in.".into(),
            SignInStartFailed => "Couldn't start sign in. Try again.".into(),
            InvalidCredentials => "Invalid email or password".into(),
            TooManyAttempts => "Too many attempts. Try again in a moment.".into(),
            SomethingWentWrong { code } => format!("Something went wrong ({code})"),
            MalformedResponse => "Malformed response".into(),
            MalformedTrack => "Malformed track".into(),
            MalformedAlbum => "Malformed album".into(),
            MalformedArtist => "Malformed artist".into(),
            RequestTimedOut => "Request timed out".into(),
            ConnectionFailed => "Couldn't connect. Check your connection.".into(),
            RequestFailed => "Request failed".into(),
            RequestFailedCode { code } => format!("Request failed ({code})"),
            SessionRequestFailed { code } => format!("Session request failed ({code})"),
            ServerBusy => "Server busy".into(),
            EmptyResponse => "Empty response from server".into(),
            SyncUnreachable => "Couldn't reach the sync server".into(),
            TrackNotFound => "Track not found".into(),
            MixNoTracks => "Could not load mix details. No tracks found".into(),
            MixUnavailable => "Could not load mix details. This mix is no longer available".into(),
            NoStream { code } => format!("No stream available ({code})"),
            DownloadRestarted => "Download restarted".into(),
            DownloadInterrupted => "Download interrupted".into(),
            DownloadFailed { code } => format!("Download failed ({code})"),
            DownloadUnsupported => "This stream can't be downloaded".into(),
            UsernameEmpty => "Username cannot be empty".into(),
            LibraryImportFailed => "Failed to import library. Please check the file format.".into(),
            SettingsImportFailed => "Failed to import settings. Please check the file format.".into(),
            PlaylistParseFailed { format, detail } => format!("Failed to parse {format} file! {detail}"),
            PlaylistNoTracks { format } => format!("No valid tracks found in the {format} file! Please check the format."),
            EqDataFetchFailed { name } => format!("Failed to fetch data for {name}"),
            InvalidTargetCurve => "Invalid target curve".into(),
            ScrobbleAuthIncomplete => "Authorization was not completed".into(),
            InvalidListenBrainzToken => "Invalid ListenBrainz token".into(),
            SharedSignIn => "Sign in to use shared playlists".into(),
            SharedOwnerOnly => "Only the owner can do that".into(),
            SharedOffline => "You need to be online to change a shared playlist".into(),
            LinkInvalid => "That isn't a playlist link we can read.".into(),
            LinkNotFound => "That playlist wasn't found. Make sure it's public.".into(),
            LinkBusy => "Too many links in a short time. Try again in a few minutes.".into(),
            LinkFailed => "Couldn't read that playlist right now. Try again later.".into(),
            LinkEmpty => "That playlist has no songs in it.".into(),
        }
    }

    pub fn parse(text: &str) -> Option<Self> {
        use CoreMessage::*;
        if let Some(m) = FIXED.iter().find(|m| m.text() == text) {
            return Some(m.clone());
        }
        let code = |prefix: &str| text.strip_prefix(prefix).and_then(|r| r.strip_suffix(')')).and_then(|n| n.parse::<u16>().ok());
        if let Some(c) = code("Something went wrong (") {
            return Some(SomethingWentWrong { code: c });
        }
        if let Some(c) = code("Request failed (") {
            return Some(RequestFailedCode { code: c });
        }
        if let Some(c) = code("Session request failed (") {
            return Some(SessionRequestFailed { code: c });
        }
        if let Some(c) = code("No stream available (") {
            return Some(NoStream { code: c });
        }
        if let Some(c) = code("Download failed (") {
            return Some(DownloadFailed { code: c });
        }
        if let Some(r) = text.strip_prefix("Sign in failed: ") {
            return Some(SignInFailed { reason: r.into() });
        }
        if let Some(n) = text.strip_prefix("Failed to fetch data for ").filter(|n| !n.is_empty()) {
            return Some(EqDataFetchFailed { name: n.into() });
        }
        if let Some(f) = text.strip_prefix("No valid tracks found in the ").and_then(|r| r.strip_suffix(" file! Please check the format.")) {
            return Some(PlaylistNoTracks { format: f.into() });
        }
        if let Some((f, d)) = text.strip_prefix("Failed to parse ").and_then(|r| r.split_once(" file! ")) {
            return Some(PlaylistParseFailed { format: f.into(), detail: d.into() });
        }
        None
    }
}

impl From<CoreMessage> for String {
    fn from(m: CoreMessage) -> Self {
        m.text()
    }
}

#[uniffi::export]
pub fn core_message(text: String) -> Option<CoreMessage> {
    CoreMessage::parse(&text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trips() {
        let mut all: Vec<CoreMessage> = FIXED.to_vec();
        all.extend([
            CoreMessage::SignInFailed { reason: "access denied".into() },
            CoreMessage::SomethingWentWrong { code: 500 },
            CoreMessage::RequestFailedCode { code: 404 },
            CoreMessage::SessionRequestFailed { code: 403 },
            CoreMessage::NoStream { code: 451 },
            CoreMessage::DownloadFailed { code: 502 },
            CoreMessage::PlaylistParseFailed { format: "JSPF".into(), detail: "Invalid JSPF format: missing playlist".into() },
            CoreMessage::PlaylistNoTracks { format: "CSV".into() },
            CoreMessage::EqDataFetchFailed { name: "Sennheiser HD 600".into() },
        ]);
        for m in all {
            assert_eq!(CoreMessage::parse(&m.text()), Some(m.clone()), "{}", m.text());
        }
    }

    #[test]
    fn unknown_text_is_none() {
        assert_eq!(core_message("Playlist not found".into()), None);
        assert_eq!(core_message("Request failed (abc)".into()), None);
    }
}
