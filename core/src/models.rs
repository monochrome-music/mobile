use serde::{Deserialize, Serialize};

pub(crate) fn is_zero(v: &i64) -> bool {
    *v == 0
}
pub(crate) fn is_false(v: &bool) -> bool {
    !*v
}
pub(crate) fn is_true(v: &bool) -> bool {
    *v
}
pub(crate) fn yes() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize, uniffi::Record)]
pub struct ArtistRef {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artists: Vec<ArtistRef>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub album_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub album_title: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub artwork: Option<String>,
    #[serde(default, skip_serializing_if = "is_zero")]
    #[uniffi(default = 0)]
    pub duration_ms: i64,
    #[serde(default, skip_serializing_if = "is_false")]
    #[uniffi(default = false)]
    pub explicit: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub track_number: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub disc_number: Option<i32>,
    #[serde(default = "yes", skip_serializing_if = "is_true")]
    #[uniffi(default = true)]
    pub playable: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub isrc: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub release_date: Option<String>,
}

impl Track {
    pub fn artist_line(&self) -> String {
        let s = join_names(&self.artists);
        if s.trim().is_empty() {
            "Unknown artist".into()
        } else {
            s
        }
    }

    pub fn first_artist(&self) -> String {
        self.artists.first().map(|a| a.name.clone()).unwrap_or_default()
    }
}

pub(crate) fn join_names(a: &[ArtistRef]) -> String {
    a.iter().map(|a| a.name.as_str()).collect::<Vec<_>>().join(", ")
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
#[serde(rename_all = "camelCase")]
pub struct Album {
    pub id: String,
    pub title: String,
    pub artists: Vec<ArtistRef>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub artwork: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub release_date: Option<String>,
    #[serde(rename = "type", default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub release_type: Option<String>,
    #[serde(default, skip_serializing_if = "is_false")]
    #[uniffi(default = false)]
    pub explicit: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub label: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub track_count: Option<i32>,
}

impl Album {
    pub fn year(&self) -> Option<String> {
        let d = self.release_date.as_ref()?;
        let y: String = d.chars().take(4).collect();
        (y.chars().count() == 4).then_some(y)
    }

    pub fn type_label(&self) -> String {
        match self.release_type.as_deref().map(str::to_uppercase).as_deref() {
            Some("SINGLE") => "Single",
            Some("EP") => "EP",
            Some("COMPILATION") => "Compilation",
            _ => "Album",
        }
        .into()
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, uniffi::Record)]
pub struct Artist {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    #[uniffi(default = None)]
    pub avatar: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AlbumPage {
    pub album: Album,
    pub tracks: Vec<Track>,
    pub copyright: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ArtistPage {
    pub artist: Artist,
    pub banner: Option<String>,
    pub top_tracks: Vec<Track>,
    pub albums: Vec<Album>,
    pub singles: Vec<Album>,
    pub compilations: Vec<Album>,
    pub partial: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TopResult {
    OfArtist { artist: Artist },
    OfAlbum { album: Album },
    OfTrack { track: Track },
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SearchResults {
    pub top: Option<TopResult>,
    pub tracks: Vec<Track>,
    pub albums: Vec<Album>,
    pub artists: Vec<Artist>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "UPPERCASE")]
pub enum StreamQuality {
    #[default]
    Lossless,
    High,
    Low,
}

impl StreamQuality {
    pub fn param(self) -> &'static str {
        match self {
            StreamQuality::Lossless => "lossless",
            StreamQuality::High => "high",
            StreamQuality::Low => "low",
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            StreamQuality::Lossless => "Lossless",
            StreamQuality::High => "High",
            StreamQuality::Low => "Data saver",
        }
    }

    pub fn detail(self) -> &'static str {
        match self {
            StreamQuality::Lossless => "FLAC, up to 24-bit",
            StreamQuality::High => "Compressed, about 320 kbps",
            StreamQuality::Low => "Compressed, lower bitrate",
        }
    }

    pub fn from_param(p: &str) -> Option<Self> {
        [StreamQuality::Lossless, StreamQuality::High, StreamQuality::Low].into_iter().find(|q| q.param() == p)
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LyricWord {
    pub start_ms: i64,
    pub end_ms: i64,
    pub text: String,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LyricLine {
    pub time_ms: i64,
    pub text: String,
    pub end_ms: i64,
    pub words: Vec<LyricWord>,
    pub background: Vec<LyricWord>,
    pub align_end: bool,
    #[uniffi(default = None)]
    pub translation: Option<String>,
    #[uniffi(default = None)]
    pub romanized: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Lyrics {
    pub synced: Option<Vec<LyricLine>>,
    pub plain: Option<String>,
    pub instrumental: bool,
    #[uniffi(default)]
    pub plain_lines: Vec<LyricLine>,
    #[uniffi(default = None)]
    pub source: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct QualityInfo {
    pub quality: StreamQuality,
    pub param: String,
    pub label: String,
    pub detail: String,
}

#[uniffi::export]
pub fn quality_info(quality: StreamQuality) -> QualityInfo {
    QualityInfo { quality, param: quality.param().into(), label: quality.label().into(), detail: quality.detail().into() }
}

#[uniffi::export]
pub fn quality_from_param(param: String) -> Option<StreamQuality> {
    StreamQuality::from_param(&param)
}

#[uniffi::export]
pub fn track_artist_line(track: Track) -> String {
    track.artist_line()
}

#[uniffi::export]
pub fn album_artist_line(album: Album) -> String {
    join_names(&album.artists)
}

#[uniffi::export]
pub fn album_year(album: Album) -> Option<String> {
    album.year()
}

#[uniffi::export]
pub fn album_type_label(album: Album) -> String {
    album.type_label()
}

#[uniffi::export]
pub fn encode_track(track: Track) -> String {
    serde_json::to_string(&track).unwrap_or_default()
}

#[uniffi::export]
pub fn decode_track(json: String) -> Option<Track> {
    serde_json::from_str(&json).ok()
}
