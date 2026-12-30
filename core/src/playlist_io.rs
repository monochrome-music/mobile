use crate::catalog::parse_track;
use crate::error::{CoreError, Result};
use crate::messages::CoreMessage;
use crate::http::{enc, Ctx};
use crate::json::*;
use crate::models::*;
use crate::rt::run;
use crate::store::{read_json, write_atomic};
use crate::{Catalog, MonoCore, SavedTrack, UserPlaylist};
use futures::StreamExt;
use quick_xml::events::Event;
use quick_xml::Reader;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, LazyLock, Mutex};
use std::time::Duration;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ImportFormat {
    Csv,
    Jspf,
    Xspf,
    Xml,
    M3u,
}

impl ImportFormat {
    fn label(self) -> &'static str {
        match self {
            ImportFormat::Csv => "CSV",
            ImportFormat::Jspf => "JSPF",
            ImportFormat::Xspf => "XSPF",
            ImportFormat::Xml => "XML",
            ImportFormat::M3u => "M3U",
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct ImportEntry {
    pub title: String,
    pub artist: String,
    pub album: String,
    pub isrc: String,
    pub explicit: Option<bool>,
    pub playlist: String,
}

#[derive(Debug, Clone, Default, PartialEq, uniffi::Record)]
pub struct ParsedPlaylist {
    pub format: Option<ImportFormat>,
    pub name: String,
    pub description: String,
    pub cover: Option<String>,
    pub entries: Vec<ImportEntry>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImportedPlaylist {
    pub name: String,
    pub tracks: Vec<Track>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImportResult {
    pub tracks: Vec<Track>,
    pub playlists: Vec<ImportedPlaylist>,
    pub missing: Vec<ImportEntry>,
}

#[uniffi::export(with_foreign)]
pub trait ImportProgressListener: Send + Sync {
    fn on_progress(&self, current: u32, total: u32, title: String, artist: String);
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum PlaylistSort {
    #[default]
    Custom,
    AddedNewest,
    AddedOldest,
    Title,
    Artist,
    Album,
}

#[uniffi::export]
pub fn detect_import_format(file_name: String) -> Option<ImportFormat> {
    let ext = file_name.rsplit('.').next()?.to_lowercase();
    match ext.as_str() {
        "csv" => Some(ImportFormat::Csv),
        "jspf" | "json" => Some(ImportFormat::Jspf),
        "xspf" => Some(ImportFormat::Xspf),
        "xml" | "plist" => Some(ImportFormat::Xml),
        "m3u" | "m3u8" => Some(ImportFormat::M3u),
        _ => None,
    }
}

#[uniffi::export]
pub fn parse_playlist(format: ImportFormat, text: String) -> Result<ParsedPlaylist> {
    let text = text.trim_start_matches('\u{feff}');
    let parsed = match format {
        ImportFormat::Csv => Ok(parse_csv(text)),
        ImportFormat::Jspf => parse_jspf(text),
        ImportFormat::Xspf => parse_xspf(text),
        ImportFormat::Xml => parse_xml_playlist(text),
        ImportFormat::M3u => Ok(parse_m3u(text)),
    };
    let mut p = parsed.map_err(|e| CoreError::Malformed(CoreMessage::PlaylistParseFailed { format: format.label().to_string(), detail: e.to_string() }.into()))?;
    if p.entries.is_empty() {
        return Err(no_tracks(format));
    }
    p.format = Some(format);
    Ok(p)
}

fn no_tracks(format: ImportFormat) -> CoreError {
    CoreError::Malformed(CoreMessage::PlaylistNoTracks { format: format.label().to_string() }.into())
}

#[uniffi::export]
pub fn missing_tracks_text(name: String, entries: Vec<ImportEntry>) -> String {
    let lines: Vec<String> = entries.iter().map(missing_line).collect();
    format!("Missing songs from {name} import:\n\n{}", lines.join("\n"))
}

fn missing_line(e: &ImportEntry) -> String {
    if e.artist.is_empty() {
        e.title.clone()
    } else {
        format!("{} - {}", e.artist, e.title)
    }
}

#[uniffi::export]
pub fn missing_tracks_csv(entries: Vec<ImportEntry>) -> String {
    let q = |s: &str| s.replace('"', "\"\"");
    let mut out = String::from("Artist,Title,Album\n");
    for e in &entries {
        out.push_str(&format!("\"{}\",\"{}\",\"{}\"\n", q(&e.artist), q(&e.title), q(&e.album)));
    }
    out
}

#[uniffi::export]
pub fn missing_tracks_file_name(name: String) -> String {
    let safe: String = name.chars().map(|c| if c.is_ascii_alphanumeric() { c.to_ascii_lowercase() } else { '_' }).collect();
    format!("{safe}_missing_tracks.csv")
}

#[uniffi::export]
pub fn export_file_name(name: String, ext: String) -> String {
    static WS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s+").unwrap());
    let replaced: String = name.chars().map(|c| if r#"\/:*?"<>|"#.contains(c) { '_' } else { c }).collect();
    let safe = WS.replace_all(&replaced, " ").trim().to_string();
    format!("{}.{ext}", if safe.is_empty() { "Unknown".to_string() } else { safe })
}

#[uniffi::export]
pub fn playlist_track_order(tracks: Vec<SavedTrack>, sort: PlaylistSort, query: String) -> Vec<u32> {
    let q = query.trim().to_lowercase();
    let mut idx: Vec<u32> = (0..tracks.len() as u32)
        .filter(|&i| {
            let t = &tracks[i as usize].track;
            q.is_empty()
                || t.title.to_lowercase().contains(&q)
                || join_names(&t.artists).to_lowercase().contains(&q)
                || t.album_title.as_deref().unwrap_or("").to_lowercase().contains(&q)
        })
        .collect();
    let key = |s: &str| s.to_lowercase();
    let at = |i: &u32| &tracks[*i as usize];
    match sort {
        PlaylistSort::Custom => {}
        PlaylistSort::AddedNewest => idx.sort_by(|a, b| at(b).at.cmp(&at(a).at)),
        PlaylistSort::AddedOldest => idx.sort_by(|a, b| at(a).at.cmp(&at(b).at)),
        PlaylistSort::Title => idx.sort_by_cached_key(|i| key(&at(i).track.title)),
        PlaylistSort::Artist => idx.sort_by_cached_key(|i| key(&at(i).track.first_artist())),
        PlaylistSort::Album => idx.sort_by_cached_key(|i| {
            let t = &at(i).track;
            (key(t.album_title.as_deref().unwrap_or("")), t.track_number.unwrap_or(0))
        }),
    }
    idx
}

#[uniffi::export]
pub fn filter_tracks(tracks: Vec<Track>, query: String) -> Vec<u32> {
    let q = query.trim().to_lowercase();
    (0..tracks.len() as u32)
        .filter(|&i| {
            let t = &tracks[i as usize];
            q.is_empty() || t.title.to_lowercase().contains(&q) || join_names(&t.artists).to_lowercase().contains(&q)
        })
        .collect()
}

const PARALLEL_LOOKUPS: usize = 8;
const SEARCH_ATTEMPTS: u64 = 5;

static SORT_LOCK: Mutex<()> = Mutex::new(());

#[uniffi::export]
impl MonoCore {
    pub fn playlist_sort(&self, id: String) -> PlaylistSort {
        let _g = SORT_LOCK.lock().unwrap();
        let map: HashMap<String, PlaylistSort> = read_json(&self.ctx.file("playlist_sort.json"));
        map.get(&id).copied().unwrap_or_default()
    }

    pub fn set_playlist_sort(&self, id: String, sort: PlaylistSort) {
        let _g = SORT_LOCK.lock().unwrap();
        let path = self.ctx.file("playlist_sort.json");
        let mut map: HashMap<String, PlaylistSort> = read_json(&path);
        if sort == PlaylistSort::Custom {
            map.remove(&id);
        } else {
            map.insert(id, sort);
        }
        if let Ok(s) = serde_json::to_string(&map) {
            write_atomic(&path, &s);
        }
    }

    pub async fn import_playlist(self: Arc<Self>, playlist: ParsedPlaylist, strict_album: bool, listener: Option<Arc<dyn ImportProgressListener>>) -> Result<ImportResult> {
        let ctx = self.ctx.clone();
        let catalog = self.catalog.clone();
        run(async move {
            let found: Vec<Option<Track>> = match_all(&ctx, &catalog, &playlist.entries, strict_album, listener.as_ref()).await.into_iter().map(Lookup::track).collect();
            let playlists = split_playlists(&playlist, &found);
            let mut tracks = vec![];
            let mut missing = vec![];
            for (entry, hit) in playlist.entries.into_iter().zip(found) {
                match hit {
                    Some(t) => tracks.push(t),
                    None => missing.push(entry),
                }
            }
            if tracks.is_empty() {
                return Err(no_tracks(playlist.format.unwrap_or(ImportFormat::Csv)));
            }
            Ok(ImportResult { tracks, playlists, missing })
        })
        .await
    }

    pub async fn export_playlist_csv(self: Arc<Self>, playlist: UserPlaylist) -> Result<String> {
        let catalog = self.catalog.clone();
        run(async move {
            let albums = enrich(&catalog, &playlist.tracks).await;
            Ok(playlist_csv(&playlist, &albums))
        })
        .await
    }

    pub async fn export_playlist_json(self: Arc<Self>, playlist: UserPlaylist) -> Result<String> {
        let catalog = self.catalog.clone();
        run(async move {
            let albums = enrich(&catalog, &playlist.tracks).await;
            Ok(playlist_json(&playlist, &albums, chrono::Utc::now().timestamp_millis()))
        })
        .await
    }
}

const EXPORT_DETAILS_WAIT: Duration = Duration::from_secs(30);

async fn enrich(catalog: &Arc<Catalog>, tracks: &[SavedTrack]) -> HashMap<String, AlbumPage> {
    let ids: indexmap::IndexSet<String> = tracks.iter().filter_map(|s| s.track.album_id.clone()).collect();
    futures::stream::iter(ids)
        .map(|id: String| {
            let c = catalog.clone();
            async move { c.album_inner(&id).await.ok().map(|p| (id, p)) }
        })
        .buffer_unordered(4)
        .take_until(tokio::time::sleep(EXPORT_DETAILS_WAIT))
        .filter_map(|x| async { x })
        .collect()
        .await
}

fn iso(ms: i64) -> Option<String> {
    (ms > 0).then(|| chrono::DateTime::from_timestamp_millis(ms)).flatten().map(|d| d.to_rfc3339_opts(chrono::SecondsFormat::Millis, true))
}

fn csv_escape(s: &str) -> String {
    if s.contains(['"', ',', '\n', '\r']) {
        format!("\"{}\"", s.replace('"', "\"\""))
    } else {
        s.to_string()
    }
}

fn track_number(s: &SavedTrack, page: Option<&AlbumPage>) -> Option<i32> {
    s.track.track_number.or_else(|| page.and_then(|p| p.tracks.iter().find(|t| t.id == s.track.id)).and_then(|t| t.track_number))
}

fn playlist_csv(playlist: &UserPlaylist, albums: &HashMap<String, AlbumPage>) -> String {
    let headers = [
        "Position", "Track Name", "Artist Name(s)", "Album", "Album Artist", "Track Number", "Duration (seconds)", "Duration", "ISRC", "Release Date", "Explicit", "Copyright", "Track ID", "Album ID", "Version", "Added At",
    ];
    let mut lines = vec![headers.map(csv_escape).join(",")];
    for (i, s) in playlist.tracks.iter().enumerate() {
        let t = &s.track;
        let page = t.album_id.as_ref().and_then(|id| albums.get(id));
        let secs = (t.duration_ms > 0).then(|| (t.duration_ms as f64 / 1000.0).round() as i64);
        let row = [
            (i + 1).to_string(),
            t.title.clone(),
            t.artist_line(),
            t.album_title.clone().or_else(|| page.map(|p| p.album.title.clone())).unwrap_or_default(),
            page.and_then(|p| p.album.artists.first()).map(|a| a.name.clone()).unwrap_or_default(),
            track_number(s, page).map(|n| n.to_string()).unwrap_or_default(),
            secs.map(|v| v.to_string()).unwrap_or_default(),
            secs.map(|v| format!("{}:{:02}", v / 60, v % 60)).unwrap_or_default(),
            t.isrc.clone().unwrap_or_default(),
            page.and_then(|p| p.album.release_date.clone()).unwrap_or_default(),
            t.explicit.to_string(),
            page.and_then(|p| p.copyright.clone()).unwrap_or_default(),
            t.id.clone(),
            t.album_id.clone().unwrap_or_default(),
            String::new(),
            iso(s.at).unwrap_or_default(),
        ];
        lines.push(row.iter().map(|v| csv_escape(v)).collect::<Vec<_>>().join(","));
    }
    lines.join("\n") + "\n"
}

fn playlist_json(playlist: &UserPlaylist, albums: &HashMap<String, AlbumPage>, now: i64) -> String {
    let tracks: Vec<Value> = playlist
        .tracks
        .iter()
        .enumerate()
        .map(|(i, s)| {
            let t = &s.track;
            let page = t.album_id.as_ref().and_then(|id| albums.get(id));
            let album = t.album_id.as_ref().map(|id| {
                json!({
                    "id": id,
                    "title": t.album_title.clone().or_else(|| page.map(|p| p.album.title.clone())),
                    "artist": page.and_then(|p| p.album.artists.first()).map(|a| a.name.clone()),
                    "releaseDate": page.and_then(|p| p.album.release_date.clone()),
                    "cover": page.and_then(|p| p.album.artwork.clone()).or_else(|| t.artwork.clone()),
                    "numberOfTracks": page.and_then(|p| p.album.track_count.or(Some(p.tracks.len() as i32))),
                })
            });
            json!({
                "position": i + 1,
                "id": t.id,
                "title": t.title,
                "artist": t.artist_line(),
                "artists": t.artists.iter().map(|a| json!({"id": a.id, "name": a.name})).collect::<Vec<_>>(),
                "album": album,
                "trackNumber": track_number(s, page).filter(|n| *n != 0),
                "duration": (t.duration_ms > 0).then(|| (t.duration_ms as f64 / 1000.0).round() as i64),
                "isrc": t.isrc,
                "explicit": t.explicit,
                "copyright": page.and_then(|p| p.copyright.clone()),
                "version": Value::Null,
                "streamStartDate": Value::Null,
                "addedAt": iso(s.at),
            })
        })
        .collect();
    let data = json!({
        "format": "monochrome-playlist-full",
        "version": "1.0",
        "type": "playlist",
        "generated": iso(now),
        "playlist": {
            "id": playlist.id,
            "name": playlist.name,
            "description": Some(playlist.description.clone()).filter(|d| !d.is_empty()),
            "cover": playlist.cover,
            "isPublic": playlist.is_public,
            "createdAt": iso(playlist.created_at),
            "updatedAt": iso(playlist.updated_at),
            "numberOfTracks": playlist.tracks.len(),
        },
        "tracks": tracks,
    });
    serde_json::to_string_pretty(&data).unwrap_or_default()
}

fn norm(s: &str) -> String {
    s.chars().filter(|c| c.is_alphanumeric()).flat_map(char::to_lowercase).collect()
}

fn tokens(s: &str) -> HashSet<String> {
    s.to_lowercase().split(|c: char| !c.is_alphanumeric()).filter(|t| !t.is_empty()).map(String::from).collect()
}

fn similarity(a: &str, b: &str) -> f64 {
    let (na, nb) = (norm(a), norm(b));
    if na.is_empty() || nb.is_empty() {
        return 0.0;
    }
    if na == nb {
        return 1.0;
    }
    if na.contains(&nb) || nb.contains(&na) {
        return 0.85;
    }
    let (ta, tb) = (tokens(a), tokens(b));
    if ta.is_empty() || tb.is_empty() {
        return 0.0;
    }
    ta.intersection(&tb).count() as f64 / ta.len().max(tb.len()) as f64
}

fn split_artists(s: &str) -> Vec<String> {
    static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)[,&]| and | feat\.? | featuring ").unwrap());
    RE.split(s).map(str::trim).filter(|p| !p.is_empty()).map(String::from).collect()
}

fn normalize_isrc(s: &str) -> String {
    s.chars().filter(|c| c.is_ascii_alphanumeric()).map(|c| c.to_ascii_uppercase()).collect()
}

fn isrc_match(track: &Track, isrc: &str) -> bool {
    let target = normalize_isrc(isrc);
    !target.is_empty() && track.isrc.as_deref().map(normalize_isrc).as_deref() == Some(target.as_str())
}

struct Score {
    total: f64,
    title: f64,
    artist: f64,
    album: f64,
}

fn score(t: &Track, entry: &ImportEntry, album_title: Option<&str>) -> Score {
    let title = similarity(&t.title, &entry.title);
    let names: Vec<&str> = t.artists.iter().map(|a| a.name.as_str()).filter(|n| !n.is_empty()).collect();
    let mut artist: f64 = 0.0;
    for ta in split_artists(&entry.artist) {
        for ia in &names {
            artist = artist.max(similarity(ia, &ta));
        }
    }
    if !names.is_empty() {
        artist = artist.max(similarity(&names.join(" "), &entry.artist));
    }
    let album = if entry.album.is_empty() { 0.0 } else { similarity(album_title.unwrap_or(""), &entry.album) };
    Score { total: title * 0.5 + artist * 0.4 + album * 0.1, title, artist, album }
}

fn group_entries(entries: &[ImportEntry]) -> Vec<Vec<usize>> {
    let mut groups: indexmap::IndexMap<_, Vec<usize>> = indexmap::IndexMap::new();
    for (i, e) in entries.iter().enumerate() {
        let lower = |s: &str| s.trim().to_lowercase();
        groups.entry((normalize_isrc(&e.isrc), lower(&e.title), lower(&e.artist), lower(&e.album), e.explicit)).or_default().push(i);
    }
    groups.into_values().collect()
}

fn split_playlists(playlist: &ParsedPlaylist, found: &[Option<Track>]) -> Vec<ImportedPlaylist> {
    let mut by_name: indexmap::IndexMap<&str, Vec<Track>> = indexmap::IndexMap::new();
    for (e, hit) in playlist.entries.iter().zip(found) {
        by_name.entry(e.playlist.as_str()).or_default().extend(hit.clone());
    }
    if by_name.len() < 2 {
        return vec![];
    }
    by_name.into_iter().filter(|(_, t)| !t.is_empty()).map(|(name, tracks)| ImportedPlaylist { name: name.to_string(), tracks }).collect()
}

fn explicit_bias(t: &Track, entry: &ImportEntry) -> f64 {
    match entry.explicit {
        Some(want) if want != t.explicit => -0.08,
        None if t.explicit => 0.001,
        _ => 0.0,
    }
}

fn best_match(items: &[Track], entry: &ImportEntry, strict_album: bool, albums: &HashMap<String, String>) -> Option<Track> {
    let mut same: Option<(&Track, f64)> = None;
    for t in items.iter().filter(|t| isrc_match(t, &entry.isrc)) {
        let rank = similarity(t.album_title.as_deref().unwrap_or(""), &entry.album) * 0.05 + explicit_bias(t, entry);
        if same.is_none_or(|(_, b)| rank > b) {
            same = Some((t, rank));
        }
    }
    if let Some((hit, _)) = same {
        return Some(hit.clone());
    }
    if entry.title.is_empty() {
        return None;
    }
    let mut best: Option<(&Track, f64)> = None;
    for t in items {
        let album_title = t.album_title.as_deref().or_else(|| t.album_id.as_ref().and_then(|id| albums.get(id)).map(String::as_str));
        let s = score(t, entry, album_title);
        if s.title < 0.5 || (!entry.artist.is_empty() && s.artist < 0.5) || (strict_album && !entry.album.is_empty() && s.album < 0.5) || s.total < 0.55 {
            continue;
        }
        let rank = s.total + explicit_bias(t, entry);
        if best.is_none_or(|(_, b)| rank > b) {
            best = Some((t, rank));
        }
    }
    best.map(|(t, _)| t.clone())
}

pub(crate) async fn search_tracks(ctx: &Ctx, catalog: &Catalog, q: &str) -> Result<Vec<Track>> {
    let url = format!("{}/catalog/search/tracks?q={}&limit=20", ctx.root(), enc(q));
    for attempt in 0..SEARCH_ATTEMPTS {
        let mut wait = Duration::from_millis(500 << attempt);
        if let Ok(res) = ctx.http.get(&url).header("Accept", "application/json").send().await {
            let code = res.status().as_u16();
            if res.status().is_success() {
                if let Ok(v) = res.text().await.map(|b| serde_json::from_str::<Value>(&b)) {
                    if let Some(o) = v.ok().as_ref().and_then(Value::as_object) {
                        return Ok(objects(arr_of(o, "tracks")).filter_map(parse_track).collect());
                    }
                }
                break;
            }
            if !(code == 429 || (502..=504).contains(&code)) {
                break;
            }
            if let Some(s) = res.headers().get("retry-after").and_then(|h| h.to_str().ok()).and_then(|h| h.trim().parse::<u64>().ok()) {
                wait = wait.max(Duration::from_secs(s.min(30)));
            }
        }
        tokio::time::sleep(wait).await;
    }
    Ok(catalog.search_inner(q).await?.tracks)
}

#[derive(Debug, Clone)]
pub(crate) enum Lookup {
    Found(Box<Track>),
    Missing,
    Failed,
}

impl Lookup {
    fn track(self) -> Option<Track> {
        match self {
            Lookup::Found(t) => Some(*t),
            _ => None,
        }
    }
}

pub(crate) async fn match_all(ctx: &Ctx, catalog: &Catalog, entries: &[ImportEntry], strict_album: bool, listener: Option<&Arc<dyn ImportProgressListener>>) -> Vec<Lookup> {
    let total = entries.len() as u32;
    let mut found = vec![Lookup::Missing; entries.len()];
    let mut done = 0u32;
    let mut lookups = futures::stream::iter(group_entries(entries))
        .map(|rows: Vec<usize>| {
            let entry = entries[rows[0]].clone();
            async move {
                let hit = match match_entry(ctx, catalog, &entry, strict_album).await {
                    Ok(Some(t)) => Lookup::Found(Box::new(t)),
                    Ok(None) => Lookup::Missing,
                    Err(_) => Lookup::Failed,
                };
                (rows, hit)
            }
        })
        .buffer_unordered(PARALLEL_LOOKUPS);
    while let Some((rows, hit)) = lookups.next().await {
        done += rows.len() as u32;
        if let Some(l) = listener {
            let e = &entries[rows[0]];
            l.on_progress(done, total, e.title.clone(), e.artist.clone());
        }
        for i in rows {
            found[i] = hit.clone();
        }
    }
    if let Some(l) = listener {
        l.on_progress(total, total, String::new(), String::new());
    }
    found
}

async fn match_entry(ctx: &Ctx, catalog: &Catalog, entry: &ImportEntry, strict_album: bool) -> Result<Option<Track>> {
    if entry.title.is_empty() {
        return Ok(None);
    }
    let q = format!("\"{}\" {}", entry.title, entry.artist).trim().to_string();
    let items = search_tracks(ctx, catalog, &q).await?;
    if items.is_empty() {
        return Ok(None);
    }
    let mut albums = HashMap::new();
    if !entry.album.is_empty() && !items.iter().any(|t| isrc_match(t, &entry.isrc)) {
        let ids: Vec<String> = items
            .iter()
            .filter(|t| t.album_title.is_none() && similarity(&t.title, &entry.title) >= 0.5)
            .filter_map(|t| t.album_id.clone())
            .collect::<indexmap::IndexSet<_>>()
            .into_iter()
            .take(4)
            .collect();
        for id in ids {
            if let Ok(p) = catalog.album_inner(&id).await {
                albums.insert(id, p.album.title);
            }
        }
    }
    Ok(best_match(&items, entry, strict_album, &albums))
}

fn normalize_header(h: &str) -> String {
    static RE: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"[_\s]+").unwrap());
    RE.replace_all(h.trim_start_matches('\u{feff}').to_lowercase().trim(), " ").to_string()
}

fn csv_records(text: &str) -> Vec<Vec<String>> {
    let mut rows = vec![];
    let mut row = vec![];
    let mut cur = String::new();
    let mut quoted = false;
    let mut chars = text.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '"' if quoted && chars.peek() == Some(&'"') => {
                cur.push('"');
                chars.next();
            }
            '"' => quoted = !quoted,
            ',' if !quoted => row.push(std::mem::take(&mut cur).trim().to_string()),
            '\r' if !quoted => {}
            '\n' if !quoted => {
                row.push(std::mem::take(&mut cur).trim().to_string());
                rows.push(std::mem::take(&mut row));
            }
            _ => cur.push(c),
        }
    }
    if !cur.is_empty() || !row.is_empty() {
        row.push(cur.trim().to_string());
        rows.push(row);
    }
    rows.retain(|r| r.iter().any(|v| !v.is_empty()));
    rows
}

fn parse_csv(text: &str) -> ParsedPlaylist {
    let mut rows = csv_records(text).into_iter();
    let mut p = ParsedPlaylist::default();
    let Some(headers) = rows.next() else { return p };
    let aliases: [(&str, &[&str]); 7] = [
        ("track", &["track name", "title", "song", "name", "track", "track title"]),
        ("artist", &["artist name(s)", "artist name", "artist", "artists", "creator", "artist names"]),
        ("album", &["album", "album name"]),
        ("type", &["type", "category", "kind"]),
        ("isrc", &["isrc", "isrc code"]),
        ("explicit", &["explicit", "is explicit", "explicit lyrics"]),
        ("playlist", &["playlist name", "playlist", "playlist title"]),
    ];
    let mut cols: HashMap<&str, usize> = HashMap::new();
    for (i, h) in headers.iter().enumerate() {
        let n = normalize_header(h);
        if let Some((k, _)) = aliases.iter().find(|(_, a)| a.contains(&n.as_str())) {
            cols.insert(*k, i);
        }
    }
    let get = |r: &[String], k: &str| cols.get(k).and_then(|&i| r.get(i)).cloned().unwrap_or_default();
    for r in rows {
        let kind = get(&r, "type").to_lowercase();
        if ["album", "favorite album", "artist", "favorite artist"].contains(&kind.as_str()) {
            continue;
        }
        let explicit = match get(&r, "explicit").to_lowercase().as_str() {
            "true" | "yes" | "1" | "explicit" => Some(true),
            "false" | "no" | "0" | "clean" => Some(false),
            _ => None,
        };
        let e = ImportEntry { title: get(&r, "track"), artist: get(&r, "artist"), album: get(&r, "album"), isrc: get(&r, "isrc"), explicit, playlist: get(&r, "playlist") };
        if p.name.is_empty() {
            p.name = e.playlist.clone();
        }
        if !e.title.is_empty() && (!e.artist.is_empty() || !normalize_isrc(&e.isrc).is_empty()) {
            p.entries.push(e);
        }
    }
    p
}

fn parse_jspf(text: &str) -> std::result::Result<ParsedPlaylist, String> {
    let v: Value = serde_json::from_str(text).map_err(|e| e.to_string())?;
    let pl = v.get("playlist").and_then(Value::as_object).ok_or("Invalid JSPF format: missing playlist or track array")?;
    let tracks = pl.get("track").and_then(Value::as_array).ok_or("Invalid JSPF format: missing playlist or track array")?;
    let mut p = ParsedPlaylist {
        name: str_of(pl, "title").unwrap_or_default(),
        description: str_of(pl, "annotation").unwrap_or_default(),
        cover: str_of(pl, "image"),
        ..Default::default()
    };
    for t in tracks.iter().filter_map(Value::as_object) {
        let e = ImportEntry {
            title: str_of(t, "title").unwrap_or_default(),
            artist: str_of(t, "creator").unwrap_or_default(),
            album: str_of(t, "album").unwrap_or_default(),
            ..Default::default()
        };
        if !e.title.is_empty() && !e.artist.is_empty() {
            p.entries.push(e);
        }
    }
    Ok(p)
}

#[derive(Default, Debug)]
struct Node {
    name: String,
    text: String,
    children: Vec<Node>,
}

impl Node {
    fn content(&self) -> String {
        let mut s = self.text.clone();
        for c in &self.children {
            s.push_str(&c.content());
        }
        s
    }

    fn descendants<'a>(&'a self, name: &str, out: &mut Vec<&'a Node>) {
        for c in &self.children {
            if c.name == name {
                out.push(c);
            }
            c.descendants(name, out);
        }
    }

    fn all(&self, name: &str) -> Vec<&Node> {
        let mut out = vec![];
        self.descendants(name, &mut out);
        out
    }

    fn find(&self, name: &str) -> String {
        self.all(name).first().map(|n| n.content().trim().to_string()).unwrap_or_default()
    }

    fn child(&self, name: &str) -> Option<&Node> {
        self.children.iter().find(|c| c.name == name)
    }

    fn dict_get(&self, key: &str) -> Option<&Node> {
        let i = self.children.iter().position(|c| c.name == "key" && c.content() == key)?;
        self.children.get(i + 1)
    }

    fn dict_str(&self, key: &str) -> String {
        self.dict_get(key).map(|n| n.content().trim().to_string()).unwrap_or_default()
    }
}

fn parse_dom(text: &str) -> std::result::Result<Node, String> {
    if text.len() > 10 * 1024 * 1024 {
        return Err("Invalid XML content".into());
    }
    if text.contains("<!ENTITY") {
        return Err("XML content contains potentially dangerous declarations".into());
    }
    let mut r = Reader::from_str(text);
    r.config_mut().expand_empty_elements = true;
    let mut stack = vec![Node::default()];
    loop {
        match r.read_event().map_err(|e| e.to_string())? {
            Event::Start(e) => stack.push(Node { name: String::from_utf8_lossy(e.local_name().as_ref()).to_lowercase(), ..Default::default() }),
            Event::End(_) => {
                let n = stack.pop().ok_or("Unexpected end tag")?;
                stack.last_mut().ok_or("Unexpected end tag")?.children.push(n);
            }
            Event::Text(t) => {
                if let (Ok(s), Some(n)) = (t.xml_content(), stack.last_mut()) {
                    n.text.push_str(&s);
                }
            }
            Event::CData(t) => {
                if let (Ok(s), Some(n)) = (t.decode(), stack.last_mut()) {
                    n.text.push_str(&s);
                }
            }
            Event::GeneralRef(g) => {
                let c = match g.resolve_char_ref() {
                    Ok(Some(c)) => Some(c.to_string()),
                    _ => g.decode().ok().and_then(|n| quick_xml::escape::resolve_predefined_entity(&n).map(String::from)),
                };
                if let (Some(c), Some(n)) = (c, stack.last_mut()) {
                    n.text.push_str(&c);
                }
            }
            Event::Eof => break,
            _ => {}
        }
    }
    if stack.len() != 1 {
        return Err("Unclosed tags".into());
    }
    Ok(stack.pop().unwrap_or_default())
}

fn parse_xspf(text: &str) -> std::result::Result<ParsedPlaylist, String> {
    let doc = parse_dom(text)?;
    let root = doc.child("playlist");
    let mut p = ParsedPlaylist {
        name: root.and_then(|r| r.child("title")).map(|n| n.content().trim().to_string()).unwrap_or_default(),
        description: root.and_then(|r| r.child("annotation")).map(|n| n.content().trim().to_string()).unwrap_or_default(),
        cover: root.and_then(|r| r.child("image")).map(|n| n.content().trim().to_string()).filter(|s| !s.is_empty()),
        ..Default::default()
    };
    for t in doc.all("track") {
        let e = ImportEntry { title: t.find("title"), artist: t.find("creator"), album: t.find("album"), ..Default::default() };
        if !e.title.is_empty() && !e.artist.is_empty() {
            p.entries.push(e);
        }
    }
    Ok(p)
}

fn parse_xml_playlist(text: &str) -> std::result::Result<ParsedPlaylist, String> {
    let doc = parse_dom(text)?;
    if let Some(dict) = doc.child("plist").and_then(|p| p.child("dict")) {
        return Ok(parse_plist(dict));
    }
    let mut p = ParsedPlaylist::default();
    if let Some(root) = doc.children.first() {
        p.name = root.child("name").or_else(|| root.child("title")).map(|n| n.content().trim().to_string()).unwrap_or_default();
    }
    let mut items = doc.all("track");
    if items.is_empty() {
        items = doc.all("song");
    }
    if items.is_empty() {
        items = doc.all("item");
    }
    let first = |n: &Node, keys: &[&str]| keys.iter().map(|k| n.find(k)).find(|v| !v.is_empty()).unwrap_or_default();
    for t in items {
        let e = ImportEntry { title: first(t, &["title", "name"]), artist: first(t, &["artist", "creator", "performer"]), album: t.find("album"), isrc: t.find("isrc"), ..Default::default() };
        if !e.title.is_empty() && !e.artist.is_empty() {
            p.entries.push(e);
        }
    }
    Ok(p)
}

fn parse_plist(root: &Node) -> ParsedPlaylist {
    let mut p = ParsedPlaylist::default();
    let Some(tracks) = root.dict_get("Tracks") else { return p };
    let mut by_id: HashMap<String, &Node> = HashMap::new();
    let mut ordered = vec![];
    for pair in tracks.children.chunks(2) {
        if let [k, v] = pair {
            by_id.insert(k.content().trim().to_string(), v);
            ordered.push(v);
        }
    }
    let playlist = root.dict_get("Playlists").and_then(|a| a.children.iter().find(|d| d.dict_get("Playlist Items").is_some()));
    if let Some(pl) = playlist {
        p.name = pl.dict_str("Name");
        p.description = pl.dict_str("Description");
        ordered = pl
            .dict_get("Playlist Items")
            .map(|a| a.children.iter().filter_map(|d| by_id.get(&d.dict_str("Track ID")).copied()).collect())
            .unwrap_or_default();
    }
    for t in ordered {
        let e = ImportEntry { title: t.dict_str("Name"), artist: t.dict_str("Artist"), album: t.dict_str("Album"), ..Default::default() };
        if !e.title.is_empty() && !e.artist.is_empty() {
            p.entries.push(e);
        }
    }
    p
}

fn split_display(s: &str) -> (String, String) {
    match s.split_once(" - ") {
        Some((a, t)) => (t.trim().to_string(), a.trim().to_string()),
        None => (s.trim().to_string(), String::new()),
    }
}

fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        let hex = (b[i] == b'%' && i + 2 < b.len()).then(|| std::str::from_utf8(&b[i + 1..i + 3]).ok().and_then(|h| u8::from_str_radix(h, 16).ok())).flatten();
        match hex {
            Some(v) => {
                out.push(v);
                i += 3;
            }
            None => {
                out.push(b[i]);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn parse_m3u(text: &str) -> ParsedPlaylist {
    static INF: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"^#EXTINF:[^,]*,(.+)$").unwrap());
    let mut p = ParsedPlaylist::default();
    let mut info: Option<(String, String)> = None;
    let mut album = String::new();
    for line in text.lines().map(str::trim).filter(|l| !l.is_empty()) {
        if let Some(c) = INF.captures(line) {
            info = Some(split_display(&c[1]));
        } else if let Some(name) = line.strip_prefix("#PLAYLIST:") {
            p.name = name.trim().to_string();
        } else if let Some(a) = line.strip_prefix("#EXTALB:") {
            album = a.trim().to_string();
        } else if !line.starts_with('#') {
            let (title, artist) = info.take().unwrap_or_else(|| {
                let file = line.rsplit(['/', '\\']).next().unwrap_or(line);
                let stem = file.rsplit_once('.').map_or(file, |(s, _)| s);
                split_display(&percent_decode(stem))
            });
            if !title.is_empty() {
                p.entries.push(ImportEntry { title, artist, album: std::mem::take(&mut album), ..Default::default() });
            }
        }
    }
    p
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(title: &str, artist: &str, album: &str) -> ImportEntry {
        ImportEntry { title: title.into(), artist: artist.into(), album: album.into(), ..Default::default() }
    }

    fn track(id: &str, title: &str, artist: &str, album: Option<&str>, isrc: Option<&str>) -> Track {
        Track {
            id: id.into(),
            title: title.into(),
            artists: vec![ArtistRef { id: "a".into(), name: artist.into() }],
            album_id: Some(format!("al{id}")),
            album_title: album.map(String::from),
            artwork: None,
            duration_ms: 200_000,
            explicit: false,
            track_number: Some(1),
            disc_number: None,
            playable: true,
            isrc: isrc.map(String::from),
            release_date: None,
        }
    }

    #[test]
    fn parses_exportify_csv() {
        let csv = "\u{feff}\"Track URI\",\"Track Name\",\"Album Name\",\"Artist Name(s)\",\"Duration (ms)\"\r\n\"spotify:track:1\",\"Hello, World\",\"Greatest \"\"Hits\"\"\",\"Adele\",\"295000\"\r\n\"spotify:track:2\",\"Line\nBreak\",\"B\",\"C & D\",\"1\"\r\n";
        let p = parse_playlist(ImportFormat::Csv, csv.into()).unwrap();
        assert_eq!(p.entries.len(), 2);
        assert_eq!(p.entries[0], entry("Hello, World", "Adele", "Greatest \"Hits\""));
        assert_eq!(p.entries[1].title, "Line\nBreak");
        assert_eq!(p.format, Some(ImportFormat::Csv));
    }

    #[test]
    fn parses_tunemymusic_csv() {
        let csv = "Track name,Artist name,Album,Playlist name,Type,ISRC\nSong,Artist,Record,My Mix,Playlist,US-AB1-23-45678\nAlbum Only,Artist,Record,My Mix,Album,\n";
        let p = parse_playlist(ImportFormat::Csv, csv.into()).unwrap();
        assert_eq!(p.name, "My Mix");
        assert_eq!(p.entries.len(), 1);
        assert_eq!(p.entries[0].isrc, "US-AB1-23-45678");
    }

    #[test]
    fn empty_csv_is_an_error() {
        let err = parse_playlist(ImportFormat::Csv, "Foo,Bar\n1,2\n".into()).unwrap_err();
        assert_eq!(err.to_string(), "No valid tracks found in the CSV file! Please check the format.");
    }

    #[test]
    fn parses_jspf() {
        let j = r#"{"playlist":{"title":"Road","annotation":"desc","image":"http://x/c.jpg","track":[{"title":"A","creator":"B","album":"C","identifier":["https://musicbrainz.org/recording/1"]},{"title":"NoArtist"}]}}"#;
        let p = parse_playlist(ImportFormat::Jspf, j.into()).unwrap();
        assert_eq!(p.name, "Road");
        assert_eq!(p.description, "desc");
        assert_eq!(p.cover.as_deref(), Some("http://x/c.jpg"));
        assert_eq!(p.entries, vec![entry("A", "B", "C")]);
        let err = parse_playlist(ImportFormat::Jspf, "{}".into()).unwrap_err();
        assert!(err.to_string().starts_with("Failed to parse JSPF file! Invalid JSPF format"));
    }

    #[test]
    fn parses_xspf() {
        let x = r#"<?xml version="1.0" encoding="UTF-8"?>
<playlist version="1" xmlns="http://xspf.org/ns/0/">
  <title>VLC &amp; Friends</title>
  <trackList>
    <track><location>file:///a.mp3</location><title>Tom &amp; Jerry</title><creator>Some One</creator><album><![CDATA[Al <b>]]></album><duration>1000</duration></track>
    <track><title>Lonely</title></track>
  </trackList>
</playlist>"#;
        let p = parse_playlist(ImportFormat::Xspf, x.into()).unwrap();
        assert_eq!(p.name, "VLC & Friends");
        assert_eq!(p.entries, vec![entry("Tom & Jerry", "Some One", "Al <b>")]);
    }

    #[test]
    fn parses_generic_xml() {
        let x = "<playlist><name>Mix</name><tracks><song><name>One</name><performer>U2</performer><album>Achtung Baby</album></song><song><title>Two</title><artist>Them</artist></song></tracks></playlist>";
        let p = parse_playlist(ImportFormat::Xml, x.into()).unwrap();
        assert_eq!(p.name, "Mix");
        assert_eq!(p.entries, vec![entry("One", "U2", "Achtung Baby"), entry("Two", "Them", "")]);
    }

    #[test]
    fn parses_itunes_plist() {
        let x = r#"<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple Computer//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>Tracks</key><dict>
<key>10</key><dict><key>Track ID</key><integer>10</integer><key>Name</key><string>First</string><key>Artist</key><string>Alpha</string><key>Album</key><string>X</string></dict>
<key>20</key><dict><key>Track ID</key><integer>20</integer><key>Name</key><string>Second</string><key>Artist</key><string>Beta</string></dict>
</dict>
<key>Playlists</key><array><dict><key>Name</key><string>Faves</string><key>Playlist Items</key><array>
<dict><key>Track ID</key><integer>20</integer></dict><dict><key>Track ID</key><integer>10</integer></dict>
</array></dict></array>
</dict></plist>"#;
        let p = parse_playlist(ImportFormat::Xml, x.into()).unwrap();
        assert_eq!(p.name, "Faves");
        assert_eq!(p.entries, vec![entry("Second", "Beta", ""), entry("First", "Alpha", "X")]);
    }

    #[test]
    fn rejects_xml_entities() {
        let x = r#"<!DOCTYPE x [<!ENTITY a "b">]><playlist/>"#;
        assert!(parse_playlist(ImportFormat::Xml, x.into()).is_err());
    }

    #[test]
    fn parses_m3u() {
        let m = "#EXTM3U\n#PLAYLIST:Car\n#EXTINF:123,Daft Punk - One More Time - Radio Edit\n/music/a.mp3\n#EXTINF:-1 tvg-id=\"x\",Solo\nb.flac\n#EXTALB:Album Z\nC%20Artist%20-%20Song%20Z.mp3\n#EXTINF:5,Dangling\n";
        let p = parse_playlist(ImportFormat::M3u, m.into()).unwrap();
        assert_eq!(p.name, "Car");
        assert_eq!(p.entries, vec![entry("One More Time - Radio Edit", "Daft Punk", ""), entry("Solo", "", ""), entry("Song Z", "C Artist", "Album Z")]);
    }

    #[test]
    fn detects_formats() {
        assert_eq!(detect_import_format("a.M3U8".into()), Some(ImportFormat::M3u));
        assert_eq!(detect_import_format("a.json".into()), Some(ImportFormat::Jspf));
        assert_eq!(detect_import_format("Library.xml".into()), Some(ImportFormat::Xml));
        assert_eq!(detect_import_format("a.txt".into()), None);
    }

    #[test]
    fn similarity_matches_web() {
        assert_eq!(similarity("Hello!", "hello"), 1.0);
        assert_eq!(similarity("Hello World (Remastered)", "Hello World"), 0.85);
        assert_eq!(similarity("one two three", "two three four five"), 0.5);
        assert_eq!(similarity("", "x"), 0.0);
        assert_eq!(split_artists("A, B & C feat. D and E"), vec!["A", "B", "C", "D", "E"]);
    }

    #[test]
    fn best_match_prefers_isrc_then_score() {
        let items = vec![
            track("1", "Blinding Lights", "Tribute Band", Some("Covers"), None),
            track("2", "Blinding Lights", "The Weeknd", Some("After Hours"), Some("USUG11904206")),
            track("3", "Blinding Lights - Remix", "The Weeknd", Some("Remixes"), None),
        ];
        let none = HashMap::new();
        let mut e = entry("Blinding Lights", "The Weeknd", "");
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "2");
        e.isrc = "us-ug1-19-04206".into();
        e.title = "Different".into();
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "2");
        let strict = entry("Blinding Lights", "The Weeknd", "Remixes");
        assert_eq!(best_match(&items, &strict, true, &none).unwrap().id, "3");
        let missing = entry("Blinding Lights", "The Weeknd", "Unknown Record");
        assert!(best_match(&items, &missing, true, &none).is_none());
        assert!(best_match(&items, &entry("Nothing Alike", "Nobody", ""), false, &none).is_none());
    }

    #[test]
    fn best_match_keeps_the_requested_edition() {
        let mut clean = track("1", "HUMBLE.", "Kendrick Lamar", Some("DAMN."), Some("USUM71703150"));
        let mut dirty = track("2", "HUMBLE.", "Kendrick Lamar", Some("DAMN."), Some("USUM71703085"));
        clean.explicit = false;
        dirty.explicit = true;
        let items = vec![clean, dirty];
        let none = HashMap::new();
        let mut e = entry("HUMBLE.", "Kendrick Lamar", "DAMN.");
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "2");
        e.explicit = Some(true);
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "2");
        e.explicit = Some(false);
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "1");
        e.explicit = None;
        e.isrc = "USUM71703150".into();
        assert_eq!(best_match(&items, &e, false, &none).unwrap().id, "1");
    }

    #[test]
    fn groups_repeats_and_splits_playlists() {
        let csv = "Track name,Artist name,Playlist name,Explicit\nA,X,One,true\nB,X,One,false\na,x,Two,TRUE\nC,X,Three,\n";
        let p = parse_playlist(ImportFormat::Csv, csv.into()).unwrap();
        assert_eq!(p.entries.iter().map(|e| e.explicit).collect::<Vec<_>>(), vec![Some(true), Some(false), Some(true), None]);
        assert_eq!(group_entries(&p.entries), vec![vec![0, 2], vec![1], vec![3]]);
        let a = track("a", "A", "X", None, None);
        let b = track("b", "B", "X", None, None);
        let out = split_playlists(&p, &[Some(a.clone()), Some(b), Some(a), None]);
        let names: Vec<_> = out.iter().map(|l| (l.name.as_str(), l.tracks.iter().map(|t| t.id.as_str()).collect::<Vec<_>>())).collect();
        assert_eq!(names, vec![("One", vec!["a", "b"]), ("Two", vec!["a"])]);
        let single = parse_playlist(ImportFormat::Csv, "Title,Artist\nA,X\n".into()).unwrap();
        assert!(split_playlists(&single, &[None]).is_empty());
    }

    #[test]
    fn sorts_and_filters_playlist() {
        let saved = |id: &str, title: &str, artist: &str, album: &str, n: i32, at: i64| {
            let mut t = track(id, title, artist, Some(album), None);
            t.track_number = Some(n);
            SavedTrack { track: t, at }
        };
        let tracks = vec![saved("1", "beta", "Zed", "B", 2, 30), saved("2", "Alpha", "amy", "B", 1, 10), saved("3", "gamma", "Bob", "A", 5, 20)];
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Custom, "".into()), vec![0, 1, 2]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::AddedNewest, "".into()), vec![0, 2, 1]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::AddedOldest, "".into()), vec![1, 2, 0]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Title, "".into()), vec![1, 0, 2]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Artist, "".into()), vec![1, 2, 0]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Album, "".into()), vec![2, 1, 0]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Title, "B".into()), vec![1, 0, 2]);
        assert_eq!(playlist_track_order(tracks.clone(), PlaylistSort::Custom, "zed".into()), vec![0]);
        let plain: Vec<Track> = tracks.into_iter().map(|s| s.track).collect();
        assert_eq!(filter_tracks(plain, "AL".into()), vec![1]);
    }

    #[test]
    fn exports_match_web_format() {
        let mut t = track("9", "Hi, \"there\"", "Me", Some("Rec"), Some("ISRC1"));
        t.duration_ms = 65_400;
        let pl = UserPlaylist {
            id: "p1".into(),
            name: "Mine".into(),
            tracks: vec![SavedTrack { track: t, at: 1_700_000_000_000 }],
            cover: None,
            description: String::new(),
            created_at: 1_700_000_000_000,
            updated_at: 0,
            is_public: false,
            smart: None,
            shared: None,
            link: None,
        };
        let csv = playlist_csv(&pl, &HashMap::new());
        let lines: Vec<&str> = csv.lines().collect();
        assert!(lines[0].starts_with("Position,Track Name,Artist Name(s),Album,Album Artist"));
        assert_eq!(lines[1], "1,\"Hi, \"\"there\"\"\",Me,Rec,,1,65,1:05,ISRC1,,false,,9,al9,,2023-11-14T22:13:20.000Z");
        assert!(csv.ends_with('\n'));
        let v: Value = serde_json::from_str(&playlist_json(&pl, &HashMap::new(), 1_700_000_000_000)).unwrap();
        assert_eq!(v["format"], "monochrome-playlist-full");
        assert_eq!(v["playlist"]["description"], Value::Null);
        assert_eq!(v["playlist"]["numberOfTracks"], 1);
        assert_eq!(v["tracks"][0]["duration"], 65);
        assert_eq!(v["tracks"][0]["album"]["title"], "Rec");
        assert_eq!(v["tracks"][0]["addedAt"], "2023-11-14T22:13:20.000Z");
        assert_eq!(export_file_name("a/b:  c?".into(), "csv".into()), "a_b_ c_.csv");
        assert_eq!(missing_tracks_file_name("My Mix!".into()), "my_mix__missing_tracks.csv");
        let missing = vec![entry("T", "A", "\"X\""), entry("Solo", "", "")];
        assert_eq!(missing_tracks_text("Mix".into(), missing.clone()), "Missing songs from Mix import:\n\nA - T\nSolo");
        assert_eq!(missing_tracks_csv(missing), "Artist,Title,Album\n\"A\",\"T\",\"\"\"X\"\"\"\n\"\",\"Solo\",\"\"\n");
    }
}
