use crate::export::{FILENAME_TEMPLATE, FOLDER_TEMPLATE};
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::downloads::DownloadItem;
use crate::json::{bool_of, double_of, obj_of, str_of, Obj};
use crate::library::{saved_subtitle, ItemRef, LibraryState, SavedAlbum, SavedArtist, SavedTrack};
use crate::models::*;
use crate::playlists::{UserFolder, UserPlaylist};
use crate::rt::{now_ms, run_ok};
use crate::store::{read_json, write_atomic};
use crate::sync::{build_folder, build_playlist, min_album, min_artist, min_saved, min_track, parse_album, parse_artist, parse_folder, parse_playlist, parse_track, ts};
use crate::MonoCore;
use indexmap::IndexMap;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::path::Path;
use std::sync::{Arc, LazyLock};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
#[serde(rename_all = "lowercase")]
pub enum DownloadFormat {
    #[default]
    Original,
    Alac,
    Aac,
    Opus,
    Opus192,
    Opus160,
}

impl DownloadFormat {
    pub(crate) fn key(self) -> &'static str {
        match self {
            DownloadFormat::Original => "flac",
            DownloadFormat::Alac => "alac",
            DownloadFormat::Aac => "aac",
            DownloadFormat::Opus => "opus",
            DownloadFormat::Opus192 => "opus192",
            DownloadFormat::Opus160 => "opus160",
        }
    }

    fn from_key(s: &str) -> Option<Self> {
        match s.to_ascii_lowercase().as_str() {
            "flac" | "original" => Some(DownloadFormat::Original),
            "alac" => Some(DownloadFormat::Alac),
            "aac" => Some(DownloadFormat::Aac),
            "opus" => Some(DownloadFormat::Opus),
            "opus192" => Some(DownloadFormat::Opus192),
            "opus160" => Some(DownloadFormat::Opus160),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DataSettings {
    pub format: DownloadFormat,
    pub cover_size: i32,
    pub folder_template: String,
    pub filename_template: String,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct LibraryImport {
    pub tracks: i32,
    pub albums: i32,
    pub artists: i32,
    pub playlists: i32,
    pub history: i32,
}

pub(crate) const COVER_SIZES: [i32; 5] = [80, 160, 320, 640, 1280];

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct DataPrefs {
    #[serde(default)]
    pub format: DownloadFormat,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub cover_size: Option<i32>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub convert_since: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub folder_template: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub filename_template: Option<String>,
    #[serde(default, skip_serializing_if = "Obj::is_empty")]
    pub web: Obj,
}

impl DataPrefs {
    fn set_format(&mut self, format: DownloadFormat) {
        if self.format == DownloadFormat::Original && format != self.format {
            self.convert_since = self.convert_since.map(|_| now_ms());
        }
        self.format = format;
    }

    pub(crate) fn load(dir: &Path) -> Self {
        read_json(&dir.join("data.json"))
    }

    fn save(&self, dir: &Path) {
        if let Ok(s) = serde_json::to_string(self) {
            write_atomic(&dir.join("data.json"), &s);
        }
    }

    pub(crate) fn folder_template(&self) -> &str {
        self.folder_template.as_deref().unwrap_or(FOLDER_TEMPLATE)
    }

    pub(crate) fn filename_template(&self) -> &str {
        self.filename_template.as_deref().unwrap_or(FILENAME_TEMPLATE)
    }

    pub(crate) fn cover(&self) -> i32 {
        let want = self.cover_size.unwrap_or(1280);
        COVER_SIZES.iter().copied().find(|s| *s >= want).unwrap_or(1280)
    }
}

fn custom_template(v: &str, default: &str) -> Option<String> {
    let v: String = v.trim().chars().filter(|c| !c.is_control()).take(200).collect();
    (!v.is_empty() && v != default).then_some(v)
}

static TIDAL_IMAGE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").unwrap());

fn image(v: Option<String>) -> Option<String> {
    let v = v?;
    if v.starts_with("https://") || v.starts_with("http://") {
        Some(v)
    } else if TIDAL_IMAGE.is_match(&v) {
        Some(format!("https://resources.tidal.com/images/{}/640x640.jpg", v.replace('-', "/")))
    } else {
        None
    }
}

fn items(root: &Obj, key: &str) -> Option<Vec<Obj>> {
    match root.get(key)? {
        Value::Array(a) => Some(a.iter().filter_map(Value::as_object).cloned().collect()),
        Value::Object(o) => Some(o.values().filter_map(Value::as_object).cloned().collect()),
        _ => None,
    }
}

fn import_track(o: &Obj) -> Option<Track> {
    let mut t = parse_track(o, None)?;
    if t.artwork.is_none() {
        t.artwork = image(obj_of(o, "album").and_then(|a| str_of(a, "cover")));
    }
    Some(t)
}

fn stamp(o: &Obj, key: &str, now: i64) -> i64 {
    let at = ts(o.get(key));
    if at > 0 {
        at
    } else {
        now
    }
}

fn import_saved(o: &Obj, mix: bool, now: i64) -> Option<ItemRef> {
    if mix {
        return Some(ItemRef {
            kind: "mix".into(),
            id: str_of(o, "id")?,
            title: str_of(o, "title").unwrap_or_else(|| "Mix".into()),
            subtitle: str_of(o, "subTitle").or_else(|| str_of(o, "description")).unwrap_or_else(|| "Mix".into()),
            artwork: image(str_of(o, "cover")),
            at: stamp(o, "addedAt", now),
            count: 0,
            owner: None,
        });
    }
    let count = double_of(o, "numberOfTracks").map(|n| n as i32).unwrap_or(0);
    let owner = obj_of(o, "user").and_then(|u| str_of(u, "name"));
    Some(ItemRef {
        kind: "playlist".into(),
        id: str_of(o, "uuid").or_else(|| str_of(o, "id"))?,
        title: str_of(o, "title").or_else(|| str_of(o, "name")).unwrap_or_else(|| "Playlist".into()),
        subtitle: saved_subtitle(count, owner.as_deref()),
        artwork: image(str_of(o, "image").or_else(|| str_of(o, "squareImage")).or_else(|| str_of(o, "cover"))),
        at: stamp(o, "addedAt", now),
        count,
        owner,
    })
}

fn merge<T: Clone>(current: &[T], incoming: Vec<T>, id: impl Fn(&T) -> String, at: impl Fn(&T) -> i64) -> Vec<T> {
    let mut map: IndexMap<String, T> = current.iter().map(|t| (id(t), t.clone())).collect();
    for t in incoming {
        map.insert(id(&t), t);
    }
    let mut out: Vec<T> = map.into_values().collect();
    out.sort_by_key(|t| std::cmp::Reverse(at(t)));
    out
}

pub(crate) struct ParsedLibrary {
    liked: Vec<SavedTrack>,
    albums: Vec<SavedAlbum>,
    artists: Vec<SavedArtist>,
    saved: Vec<ItemRef>,
    history: Vec<SavedTrack>,
    playlists: Vec<UserPlaylist>,
    folders: Vec<UserFolder>,
}

pub(crate) fn parse_library(json: &str) -> Result<ParsedLibrary> {
    let bad = || CoreError::Malformed(CoreMessage::LibraryImportFailed.into());
    let root: Value = serde_json::from_str(json).map_err(|_| bad())?;
    let Value::Object(root) = root else { return Err(bad()) };
    let keys = ["favorites_tracks", "favorites_albums", "favorites_artists", "favorites_playlists", "favorites_mixes", "history_tracks", "user_playlists", "user_folders"];
    if !keys.iter().any(|k| root.contains_key(*k)) {
        return Err(bad());
    }
    let now = now_ms();
    let get = |k: &str| items(&root, k).unwrap_or_default();
    let liked = get("favorites_tracks").iter().filter_map(|o| import_track(o).map(|track| SavedTrack { track, at: stamp(o, "addedAt", now) })).collect();
    let albums = get("favorites_albums")
        .iter()
        .filter_map(|o| {
            let id = str_of(o, "id")?;
            let mut album = parse_album(o, &id);
            if album.artwork.is_none() {
                album.artwork = image(str_of(o, "cover"));
            }
            Some(SavedAlbum { album, at: stamp(o, "addedAt", now) })
        })
        .collect();
    let artists = get("favorites_artists")
        .iter()
        .filter_map(|o| {
            let id = str_of(o, "id")?;
            let mut artist = parse_artist(o, &id);
            if artist.avatar.is_none() {
                artist.avatar = image(str_of(o, "picture"));
            }
            Some(SavedArtist { artist, at: stamp(o, "addedAt", now) })
        })
        .collect();
    let mut saved: Vec<ItemRef> = get("favorites_playlists").iter().filter_map(|o| import_saved(o, false, now)).collect();
    saved.extend(get("favorites_mixes").iter().filter_map(|o| import_saved(o, true, now)));
    let history = get("history_tracks")
        .iter()
        .filter_map(|o| {
            let at = ts(o.get("timestamp"));
            import_track(o).map(|track| SavedTrack { track, at: if at > 0 { at } else { stamp(o, "addedAt", now) } })
        })
        .collect();
    let playlists = get("user_playlists")
        .iter()
        .filter_map(|o| {
            let mut id = str_of(o, "id")?;
            if bool_of(o, "shared") || obj_of(o, "shared").is_some() {
                id = format!("copy-{id}");
            }
            let mut p = parse_playlist(o, &id);
            if p.created_at == 0 {
                p.created_at = now;
            }
            if p.updated_at == 0 {
                p.updated_at = p.created_at;
            }
            Some(p)
        })
        .collect();
    let folders = get("user_folders").iter().filter_map(|o| str_of(o, "id").map(|id| parse_folder(o, &id))).collect();
    Ok(ParsedLibrary { liked, albums, artists, saved, history, playlists, folders })
}

fn backup_playlist(p: &UserPlaylist) -> Value {
    let mut o = build_playlist(p, None, |t| min_track(&t.track, t.at));
    if p.shared.is_some() {
        o.insert("shared".into(), Value::Bool(true));
    }
    Value::Object(o)
}

pub(crate) fn library_json(lib: &LibraryState, playlists: &[UserPlaylist], folders: &[UserFolder]) -> Value {
    let history: Vec<Value> = lib
        .history
        .iter()
        .map(|h| {
            let mut m = min_track(&h.track, h.at);
            m.insert("timestamp".into(), json!(h.at));
            Value::Object(m)
        })
        .collect();
    json!({
        "favorites_tracks": lib.liked.iter().map(|t| Value::Object(min_track(&t.track, t.at))).collect::<Vec<_>>(),
        "favorites_albums": lib.albums.iter().map(|a| Value::Object(min_album(&a.album, a.at))).collect::<Vec<_>>(),
        "favorites_artists": lib.artists.iter().map(|a| Value::Object(min_artist(&a.artist, a.at))).collect::<Vec<_>>(),
        "favorites_playlists": lib.saved.iter().filter(|r| r.kind != "mix").map(|r| Value::Object(min_saved(r))).collect::<Vec<_>>(),
        "favorites_mixes": lib.saved.iter().filter(|r| r.kind == "mix").map(|r| Value::Object(min_saved(r))).collect::<Vec<_>>(),
        "history_tracks": history,
        "user_playlists": playlists.iter().map(backup_playlist).collect::<Vec<_>>(),
        "user_folders": folders.iter().map(|f| Value::Object(build_folder(f, None))).collect::<Vec<_>>(),
    })
}

fn quality_key(q: StreamQuality) -> &'static str {
    match q {
        StreamQuality::Lossless => "LOSSLESS",
        StreamQuality::High => "HIGH",
        StreamQuality::Low => "LOW",
    }
}

fn quality_of(v: &Value) -> Option<StreamQuality> {
    match v.as_str()?.to_ascii_uppercase().as_str() {
        "LOSSLESS" | "HI_RES" | "HI_RES_LOSSLESS" => Some(StreamQuality::Lossless),
        "HIGH" => Some(StreamQuality::High),
        "LOW" => Some(StreamQuality::Low),
        _ => None,
    }
}

const K_STREAM: &str = "monochrome-streaming-quality";
const K_AUTOPLAY: &str = "monochrome-autoplay";
const K_DL_QUALITY: &str = "monochrome-download-quality";
const K_DL_LIKED: &str = "monochrome-download-liked";
const K_FORMAT: &str = "monochrome-download-format";
const K_COVER: &str = "monochrome-cover-art-size";
const K_FOLDER_TEMPLATE: &str = "monochrome-folder-template";
const K_FILENAME_TEMPLATE: &str = "monochrome-filename-template";
const K_API: &str = "monochrome-api-root";

fn as_bool(v: &Value) -> Option<bool> {
    match v {
        Value::Bool(b) => Some(*b),
        Value::String(s) => s.parse().ok(),
        _ => None,
    }
}

#[uniffi::export]
impl MonoCore {
    pub fn data_settings(&self) -> DataSettings {
        let p = DataPrefs::load(&self.ctx.data_dir);
        DataSettings {
            format: p.format,
            cover_size: p.cover(),
            folder_template: p.folder_template().into(),
            filename_template: p.filename_template().into(),
        }
    }

    pub fn set_folder_template(&self, template: String) {
        let mut p = DataPrefs::load(&self.ctx.data_dir);
        p.folder_template = custom_template(&template, FOLDER_TEMPLATE);
        p.save(&self.ctx.data_dir);
    }

    pub fn set_filename_template(&self, template: String) {
        let mut p = DataPrefs::load(&self.ctx.data_dir);
        p.filename_template = custom_template(&template, FILENAME_TEMPLATE);
        p.save(&self.ctx.data_dir);
    }

    pub fn set_download_format(&self, format: DownloadFormat) {
        let mut p = DataPrefs::load(&self.ctx.data_dir);
        p.set_format(format);
        p.save(&self.ctx.data_dir);
    }

    pub fn convert_downloads(&self) -> bool {
        DataPrefs::load(&self.ctx.data_dir).convert_since.is_some()
    }

    pub fn set_convert_downloads(&self, on: bool) {
        let mut p = DataPrefs::load(&self.ctx.data_dir);
        if p.convert_since.is_some() != on {
            p.convert_since = on.then(now_ms);
            p.save(&self.ctx.data_dir);
        }
    }

    pub fn downloads_to_convert(&self) -> Vec<DownloadItem> {
        let p = DataPrefs::load(&self.ctx.data_dir);
        match p.convert_since {
            Some(since) if p.format != DownloadFormat::Original => self.downloads.convertible(since),
            _ => vec![],
        }
    }

    pub fn set_cover_size(&self, size: i32) {
        let mut p = DataPrefs::load(&self.ctx.data_dir);
        p.cover_size = Some(size);
        p.save(&self.ctx.data_dir);
    }

    pub fn export_library_json(&self) -> String {
        let lib = self.library.get();
        let pl = self.playlists.get();
        serde_json::to_string_pretty(&library_json(&lib, &pl.playlists, &pl.folders)).unwrap_or_else(|_| "{}".into())
    }

    pub fn import_library_json(&self, json: String) -> Result<LibraryImport> {
        let p = parse_library(&json)?;
        let summary = LibraryImport {
            tracks: p.liked.len() as i32,
            albums: p.albums.len() as i32,
            artists: p.artists.len() as i32,
            playlists: (p.playlists.len() + p.saved.len()) as i32,
            history: p.history.len() as i32,
        };
        let ParsedLibrary { liked, albums, artists, saved, history, playlists, folders } = p;
        self.library.edit(move |s| {
            let mut n = s.clone();
            n.liked = merge(&s.liked, liked, |t| t.track.id.clone(), |t| t.at);
            n.albums = merge(&s.albums, albums, |a| a.album.id.clone(), |a| a.at);
            n.artists = merge(&s.artists, artists, |a| a.artist.id.clone(), |a| a.at);
            n.saved = merge(&s.saved, saved, |r| format!("{}:{}", r.kind, r.id), |r| r.at);
            let mut h = merge(&s.history, history, |t| t.track.id.clone(), |t| t.at);
            h.truncate(200);
            n.history = h;
            if n == *s {
                None
            } else {
                Some(n)
            }
        });
        if !playlists.is_empty() || !folders.is_empty() {
            self.playlists.update(move |s| {
                let mut n = s.clone();
                let mut map: IndexMap<String, UserPlaylist> = s.playlists.iter().map(|p| (p.id.clone(), p.clone())).collect();
                for p in playlists {
                    match map.get(&p.id) {
                        Some(cur) if cur.shared.is_some() || cur.updated_at > p.updated_at => {}
                        _ => {
                            map.insert(p.id.clone(), p);
                        }
                    }
                }
                n.playlists = map.into_values().collect();
                let mut fmap: IndexMap<String, UserFolder> = s.folders.iter().map(|f| (f.id.clone(), f.clone())).collect();
                for f in folders {
                    match fmap.get(&f.id) {
                        Some(cur) if cur.updated_at > f.updated_at || (cur.kind.is_some() && f.kind.is_none()) => {}
                        _ => {
                            fmap.insert(f.id.clone(), f);
                        }
                    }
                }
                n.folders = fmap.into_values().collect();
                if n == *s {
                    None
                } else {
                    Some(n)
                }
            });
        }
        Ok(summary)
    }

    pub fn export_settings_json(&self) -> String {
        let prefs = DataPrefs::load(&self.ctx.data_dir);
        let lib = self.library.get();
        let dl = self.downloads.state().settings;
        let mut m: Obj = prefs.web.clone();
        m.insert(K_STREAM.into(), json!(quality_key(lib.quality)));
        m.insert(K_AUTOPLAY.into(), json!(lib.autoplay));
        m.insert(K_DL_QUALITY.into(), dl.quality.map(|q| json!(quality_key(q))).unwrap_or(Value::Null));
        m.insert(K_DL_LIKED.into(), json!(dl.liked));
        m.insert(K_FORMAT.into(), json!(prefs.format.key()));
        m.insert(K_COVER.into(), json!(prefs.cover().to_string()));
        m.insert(K_FOLDER_TEMPLATE.into(), json!(prefs.folder_template()));
        m.insert(K_FILENAME_TEMPLATE.into(), json!(prefs.filename_template()));
        if !self.ctx.is_default_root() {
            m.insert(K_API.into(), json!(self.ctx.root()));
        }
        serde_json::to_string_pretty(&m).unwrap_or_else(|_| "{}".into())
    }

    pub fn import_settings_json(self: Arc<Self>, json: String) -> Result<i32> {
        let bad = || CoreError::Malformed(CoreMessage::SettingsImportFailed.into());
        let Ok(Value::Object(root)) = serde_json::from_str::<Value>(&json) else { return Err(bad()) };
        let mut prefs = DataPrefs::load(&self.ctx.data_dir);
        let mut applied = 0;
        for (k, v) in root.iter().filter(|(k, _)| k.starts_with("monochrome-")) {
            applied += 1;
            match k.as_str() {
                K_STREAM => {
                    if let Some(q) = quality_of(v) {
                        self.library.set_quality(q);
                    }
                }
                K_AUTOPLAY => {
                    if let Some(b) = as_bool(v) {
                        self.library.set_autoplay(b);
                    }
                }
                K_DL_QUALITY => self.downloads.set_quality(quality_of(v)),
                K_DL_LIKED => {
                    if let Some(b) = as_bool(v) {
                        self.downloads.clone().set_download_liked(b);
                    }
                }
                K_FORMAT => {
                    if let Some(f) = v.as_str().and_then(DownloadFormat::from_key) {
                        prefs.set_format(f);
                    }
                }
                K_COVER => {
                    let n = match v {
                        Value::Number(n) => n.as_i64(),
                        Value::String(s) => s.split('x').next().and_then(|s| s.trim().parse().ok()),
                        _ => None,
                    };
                    if let Some(n) = n.filter(|n| *n > 0) {
                        prefs.cover_size = Some(n as i32);
                    }
                }
                K_FOLDER_TEMPLATE => prefs.folder_template = v.as_str().and_then(|s| custom_template(s, FOLDER_TEMPLATE)),
                K_FILENAME_TEMPLATE => prefs.filename_template = v.as_str().and_then(|s| custom_template(s, FILENAME_TEMPLATE)),
                K_API => self.set_api_root(v.as_str().and_then(crate::http::normalize_root)),
                _ => {
                    prefs.web.insert(k.clone(), v.clone());
                }
            }
        }
        if applied == 0 {
            return Err(bad());
        }
        prefs.save(&self.ctx.data_dir);
        Ok(applied)
    }

    pub async fn reset_local_data(self: Arc<Self>) {
        run_ok(async move {
            if self.account.user_id().is_some() {
                self.account.clone().sign_out().await;
            }
            self.sync.forget().await;
            self.library.edit(|s| if *s == LibraryState::default() { None } else { Some(LibraryState::default()) });
            self.playlists.clear();
            self.smart.clear();
            self.downloads.remove_all();
            self.downloads.set_quality(None);
            self.downloads.clone().set_download_liked(false);
            self.streams.clear();
            self.streams.clear_choices();
            self.custom_covers.clear();
            self.set_api_root(None);
            let _ = std::fs::remove_file(self.ctx.data_dir.join("data.json"));
            let _ = std::fs::remove_file(self.ctx.data_dir.join("stream_probes.json"));
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str) -> Track {
        Track {
            id: id.into(),
            title: format!("T{id}"),
            artists: vec![ArtistRef { id: "1".into(), name: "Artist".into() }],
            album_id: Some("9".into()),
            album_title: Some("Album".into()),
            artwork: Some("https://resources.tidal.com/images/a/b/640x640.jpg".into()),
            duration_ms: 200_000,
            explicit: false,
            track_number: Some(2),
            disc_number: None,
            playable: true,
            isrc: None,
            release_date: None,
        }
    }

    #[test]
    fn library_round_trip() {
        let lib = LibraryState {
            liked: vec![SavedTrack { track: track("1"), at: 5 }],
            history: vec![SavedTrack { track: track("2"), at: 7 }],
            saved: vec![ItemRef { kind: "mix".into(), id: "m".into(), title: "Mix".into(), subtitle: "Sub".into(), artwork: None, at: 3, count: 0, owner: None }],
            ..Default::default()
        };
        let pl = UserPlaylist { id: "p".into(), name: "P".into(), tracks: vec![SavedTrack { track: track("3"), at: 1 }], cover: None, description: String::new(), created_at: 1, updated_at: 2, is_public: false, smart: None, shared: None, link: None };
        let v = library_json(&lib, &[pl], &[]);
        assert_eq!(v["history_tracks"][0]["timestamp"], json!(7));
        assert_eq!(v["favorites_tracks"][0]["duration"], json!(200));
        assert_eq!(v["favorites_mixes"][0]["id"], json!("m"));
        let parsed = parse_library(&v.to_string()).unwrap();
        assert_eq!(parsed.liked[0].track.id, "1");
        assert_eq!(parsed.liked[0].track.duration_ms, 200_000);
        assert_eq!(parsed.history[0].at, 7);
        assert_eq!(parsed.playlists[0].tracks[0].track.id, "3");
        assert_eq!(parsed.saved[0].kind, "mix");
    }

    #[test]
    fn parses_web_export() {
        let web = json!({
            "favorites_tracks": [{"id": 123, "addedAt": 10, "title": "Song", "duration": 180, "artists": [{"id": 4, "name": "A"}],
                "album": {"id": 77, "title": "Alb", "cover": "0a1b2c3d-0000-1111-2222-333344445555"}}],
            "favorites_albums": [{"id": 77, "addedAt": 9, "title": "Alb", "cover": "0a1b2c3d-0000-1111-2222-333344445555", "artist": {"id": 4, "name": "A"}}],
            "favorites_playlists": [{"uuid": "u-1", "title": "Pl", "numberOfTracks": 3, "addedAt": 2}],
            "history_tracks": [{"id": 5, "title": "H", "timestamp": 99}],
            "user_playlists": [{"id": "x", "name": "Mine", "tracks": [], "createdAt": 1}],
            "user_folders": []
        });
        let p = parse_library(&web.to_string()).unwrap();
        assert_eq!(p.liked[0].track.id, "123");
        assert_eq!(p.liked[0].track.artwork.as_deref(), Some("https://resources.tidal.com/images/0a1b2c3d/0000/1111/2222/333344445555/640x640.jpg"));
        assert_eq!(p.albums[0].album.artists[0].name, "A");
        assert_eq!((p.saved[0].id.as_str(), p.saved[0].count), ("u-1", 3));
        assert_eq!(p.history[0].at, 99);
        assert_eq!(p.playlists[0].name, "Mine");
        assert!(parse_library("{\"foo\": 1}").is_err());
        assert!(parse_library("[]").is_err());
    }

    #[test]
    fn merge_prefers_incoming_and_sorts() {
        let a = vec![SavedTrack { track: track("1"), at: 1 }, SavedTrack { track: track("2"), at: 5 }];
        let mut t = track("1");
        t.title = "New".into();
        let out = merge(&a, vec![SavedTrack { track: t, at: 9 }], |t| t.track.id.clone(), |t| t.at);
        assert_eq!(out.iter().map(|t| t.track.title.as_str()).collect::<Vec<_>>(), ["New", "T2"]);
    }

    #[test]
    fn picking_a_format_again_skips_what_finished_before() {
        let mut p = DataPrefs { convert_since: Some(5), format: DownloadFormat::Aac, ..Default::default() };
        p.set_format(DownloadFormat::Opus);
        assert_eq!(p.convert_since, Some(5));
        p.set_format(DownloadFormat::Original);
        p.set_format(DownloadFormat::Aac);
        assert!(p.convert_since.unwrap() > 5);
        let mut off = DataPrefs::default();
        off.set_format(DownloadFormat::Aac);
        assert_eq!(off.convert_since, None);
    }

    #[test]
    fn prefs_cover_size_snaps() {
        let p = DataPrefs { cover_size: Some(500), ..Default::default() };
        assert_eq!(p.cover(), 640);
        assert_eq!(DataPrefs::default().cover(), 1280);
        assert_eq!(DownloadFormat::from_key("ALAC"), Some(DownloadFormat::Alac));
    }
}
