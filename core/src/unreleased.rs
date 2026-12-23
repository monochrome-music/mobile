use crate::error::{CoreError, Result};
use crate::http::{enc_component, send_proxied, Ctx};
use crate::json::*;
use crate::messages::CoreMessage;
use crate::models::{Album, AlbumPage, ArtistRef, Track};
use crate::podcasts::is_episode_id;
use crate::recommendations::shuffled;
use crate::rt::run;
use crate::store::JsonFile;
use futures::StreamExt;
use regex::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashSet};
use std::sync::{Arc, LazyLock, Mutex, OnceLock};
use std::time::{Duration, Instant};

const ARTISTS_URL: &str = "https://artists.artistgrid.cx/artists.csv";
const PROJECT_URL: &str = "https://trackerapi.artistgrid.cx/sh/";
const IMAGE_URL: &str = "https://assets.artistgrid.cx/jpg/";
const PREFIX: &str = "tracker-";
const TTL: Duration = Duration::from_secs(60 * 60);
const EXPIRING_COVER: &str = "/sheets-images-rt/";
const COVER_CHECK: Duration = Duration::from_millis(2500);
const MAX_PROJECTS: usize = 3;
const MAX_RESULTS: usize = 200;
const MAX_SHUFFLE: usize = 500;
const AUDIO_EXTENSIONS: [&str; 6] = [".mp3", ".m4a", ".flac", ".wav", ".ogg", ".aac"];
const BLOCKED_PROJECTS: [(&str, &str); 1] = [("MXl2Mnlud2JqbnlydjQ1ajRsbjBpMmY4MHBuY3NtcF93X2R2aWItdXRheHc=", "dmll")];
const BLOCKED_TRACKS: [&str; 1] = ["dHJhY2tlci0xeXYyeW53YmpueXJ2NDVqNGxuMGkyZjgwcG5jc21wX3dfZHZpYi11dGF4dy12aWUtNQ=="];

static SHEET: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"spreadsheets/d/([a-zA-Z0-9_-]+)").unwrap());
static PILLOWS: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^https?://(?:www\.)?pillows\.su/f/([a-f0-9]+)").unwrap());
static VARIANT: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\s*[\[(][^\])]*[\])]\s*$").unwrap());
static ARTISTS: Mutex<Option<(Instant, Arc<Vec<UnreleasedArtist>>)>> = Mutex::new(None);
static PROJECTS: Mutex<Vec<(Instant, Arc<Sheet>)>> = Mutex::new(Vec::new());
static KEPT: OnceLock<JsonFile<BTreeMap<String, TrackerInfo>>> = OnceLock::new();

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UnreleasedArtist {
    pub sheet_id: String,
    pub name: String,
    pub image: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UnreleasedEra {
    pub name: String,
    pub timeline: Option<String>,
    pub description: Option<String>,
    pub cover: Option<String>,
    pub track_count: u32,
    pub available_count: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UnreleasedArtistPage {
    pub artist: UnreleasedArtist,
    pub eras: Vec<UnreleasedEra>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UnreleasedProject {
    pub artist: UnreleasedArtist,
    pub era: UnreleasedEra,
    pub tracks: Vec<Track>,
    pub others: Vec<UnreleasedEra>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UnreleasedRef {
    pub sheet_id: String,
    pub era: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub(crate) struct TrackerInfo {
    sheet_id: String,
    artist_name: String,
    era: String,
    timeline: String,
    description: String,
    source_url: String,
    category: String,
    quality: String,
    available_length: String,
}

struct Entry {
    track: Track,
    info: TrackerInfo,
}

struct EraData {
    era: UnreleasedEra,
    entries: Vec<Entry>,
}

struct Sheet {
    artist: UnreleasedArtist,
    eras: Vec<EraData>,
}

impl Sheet {
    fn filled(&self) -> impl Iterator<Item = &EraData> {
        self.eras.iter().filter(|e| !e.entries.is_empty())
    }

    fn info(&self, id: &str) -> Option<TrackerInfo> {
        let (rest, _) = split_index(id)?;
        let era = rest.strip_prefix(self.artist.sheet_id.as_str())?.strip_prefix('-')?;
        let data = self.eras.iter().find(|e| e.era.name == era)?;
        let entry = data.entries.iter().find(|e| e.track.id == id)?;
        Some(TrackerInfo { description: data.era.description.clone().unwrap_or_default(), ..entry.info.clone() })
    }
}

#[derive(uniffi::Object)]
pub struct Unreleased {
    ctx: Arc<Ctx>,
}

impl Unreleased {
    pub fn new(ctx: Arc<Ctx>) -> Self {
        let _ = KEPT.set(JsonFile::load(ctx.file("unreleased.json")));
        Unreleased { ctx }
    }
}

#[uniffi::export]
impl Unreleased {
    pub async fn artists(self: Arc<Self>) -> Result<Vec<UnreleasedArtist>> {
        run(async move { Ok(artists(&self.ctx).await?.to_vec()) }).await
    }

    pub async fn find_artist(self: Arc<Self>, name: String) -> Result<Option<UnreleasedArtist>> {
        run(async move { Ok(match_artist(&name, &artists(&self.ctx).await?).cloned()) }).await
    }

    pub async fn artist(self: Arc<Self>, sheet_id: String) -> Result<UnreleasedArtistPage> {
        run(async move {
            let s = sheet(&self.ctx, &sheet_id).await?;
            Ok(UnreleasedArtistPage { artist: s.artist.clone(), eras: s.filled().map(|e| e.era.clone()).collect() })
        })
        .await
    }

    pub async fn project(self: Arc<Self>, sheet_id: String, era: String) -> Result<UnreleasedProject> {
        run(async move {
            let s = sheet(&self.ctx, &sheet_id).await?;
            let data = s.eras.iter().find(|e| e.era.name == era).ok_or_else(|| CoreError::api(404, CoreMessage::RequestFailedCode { code: 404 }))?;
            Ok(UnreleasedProject {
                artist: s.artist.clone(),
                era: data.era.clone(),
                tracks: data.entries.iter().map(|e| e.track.clone()).collect(),
                others: s.filled().filter(|e| e.era.name != era).map(|e| e.era.clone()).collect(),
            })
        })
        .await
    }

    pub async fn search(self: Arc<Self>, sheet_id: String, query: String) -> Result<Vec<Track>> {
        run(async move {
            let q = query.trim().to_lowercase();
            if q.is_empty() {
                return Ok(vec![]);
            }
            let s = sheet(&self.ctx, &sheet_id).await?;
            let hits = s.eras.iter().flat_map(|e| {
                let whole = e.era.name.to_lowercase().contains(&q);
                e.entries.iter().filter(|t| whole || t.track.title.to_lowercase().contains(&q)).map(|t| t.track.clone()).collect::<Vec<_>>()
            });
            Ok(hits.take(MAX_RESULTS).collect())
        })
        .await
    }

    pub async fn shuffle(self: Arc<Self>, sheet_id: String) -> Result<Vec<Track>> {
        run(async move {
            let s = sheet(&self.ctx, &sheet_id).await?;
            let all = s.eras.iter().flat_map(|e| &e.entries).filter(|t| t.track.playable).map(|t| t.track.clone()).collect();
            let mut list = shuffled(all);
            list.truncate(MAX_SHUFFLE);
            Ok(list)
        })
        .await
    }
}

pub(crate) async fn album_page(ctx: &Ctx, r: &UnreleasedRef) -> Result<AlbumPage> {
    let s = sheet(ctx, &r.sheet_id).await?;
    let data = s.eras.iter().find(|e| e.era.name == r.era).ok_or_else(|| CoreError::api(404, CoreMessage::RequestFailedCode { code: 404 }))?;
    Ok(AlbumPage {
        album: Album {
            id: format!("{}/{}", r.sheet_id, r.era),
            title: data.era.name.clone(),
            artists: vec![ArtistRef { id: String::new(), name: s.artist.name.clone() }],
            artwork: data.era.cover.clone(),
            release_date: None,
            release_type: None,
            explicit: false,
            label: None,
            track_count: Some(data.entries.len() as i32),
        },
        tracks: data.entries.iter().map(|e| e.track.clone()).collect(),
        copyright: None,
    })
}

#[uniffi::export]
pub fn is_unreleased_track(id: String) -> bool {
    is_tracker_id(&id)
}

#[uniffi::export]
pub fn unreleased_ref(album_id: String) -> Option<UnreleasedRef> {
    let (sheet_id, era) = album_id.split_once('/')?;
    let valid = !sheet_id.is_empty() && !era.is_empty() && !sheet_id.contains(':');
    valid.then(|| UnreleasedRef { sheet_id: sheet_id.into(), era: era.into() })
}

pub(crate) fn is_tracker_id(id: &str) -> bool {
    id.starts_with(PREFIX)
}

pub(crate) fn off_catalog(id: &str) -> bool {
    is_episode_id(id) || is_tracker_id(id)
}

pub(crate) fn safe_stem(id: &str) -> String {
    let stem: String = id.chars().map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' }).collect();
    if !is_tracker_id(id) {
        return stem;
    }
    let hash = id.bytes().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ b as u64).wrapping_mul(0x0100_0000_01b3));
    format!("{}-{hash:016x}", stem.chars().take(80).collect::<String>())
}

pub(crate) fn keep<'a>(ids: impl IntoIterator<Item = &'a str>) {
    let Some(kept) = KEPT.get() else { return };
    let mut missing: Vec<&str> = ids.into_iter().filter(|id| is_tracker_id(id)).collect();
    if missing.is_empty() {
        return;
    }
    kept.read(|m| missing.retain(|id| !m.contains_key(*id)));
    let found: Vec<(String, TrackerInfo)> = missing.into_iter().filter_map(|id| loaded(id).map(|i| (id.to_string(), i))).collect();
    if !found.is_empty() {
        kept.update(|m| {
            m.extend(found);
            true
        });
    }
}

pub(crate) fn note_wire(id: &str, o: &Obj) {
    let Some(kept) = KEPT.get().filter(|_| is_tracker_id(id)) else { return };
    let mut info: TrackerInfo = obj_of(o, "trackerInfo").map(read_info).unwrap_or_default();
    if info.source_url.is_empty() {
        info.source_url = str_of(o, "audioUrl").unwrap_or_default();
    }
    if info.source_url.is_empty() || kept.read(|m| m.contains_key(id)) {
        return;
    }
    kept.update(|m| {
        m.insert(id.to_string(), info);
        true
    });
}

pub(crate) fn add_wire(id: &str, o: &mut Obj) {
    if !is_tracker_id(id) {
        return;
    }
    o.insert("isTracker".into(), json!(true));
    if let Some(info) = known(id) {
        o.insert("audioUrl".into(), json!(audio_url(&info.source_url)));
        o.insert("trackerInfo".into(), serde_json::to_value(&info).unwrap_or(Value::Null));
    }
}

pub(crate) async fn locate(ctx: &Ctx, id: &str) -> Result<Option<String>> {
    if let Some(info) = known(id) {
        keep([id]);
        return Ok(audio_url(&info.source_url));
    }
    let Some((rest, _)) = split_index(id) else { return Ok(None) };
    let list = artists(ctx).await?;
    let owner = list.iter().filter(|a| rest.strip_prefix(a.sheet_id.as_str()).is_some_and(|r| r.starts_with('-'))).max_by_key(|a| a.sheet_id.len());
    let Some(owner) = owner else { return Ok(None) };
    let info = sheet(ctx, &owner.sheet_id).await?.info(id);
    keep([id]);
    Ok(info.and_then(|i| audio_url(&i.source_url)))
}

fn loaded(id: &str) -> Option<TrackerInfo> {
    PROJECTS.lock().unwrap().iter().find_map(|(_, s)| s.info(id))
}

fn known(id: &str) -> Option<TrackerInfo> {
    KEPT.get().and_then(|k| k.read(|m| m.get(id).cloned())).or_else(|| loaded(id))
}

fn read_info(o: &Obj) -> TrackerInfo {
    let s = |k: &str| str_of(o, k).unwrap_or_default();
    TrackerInfo {
        sheet_id: s("sheetId"),
        artist_name: s("artistName"),
        era: s("era"),
        timeline: s("timeline"),
        description: s("description"),
        source_url: s("sourceUrl"),
        category: s("category"),
        quality: s("quality"),
        available_length: s("availableLength"),
    }
}

fn split_index(id: &str) -> Option<(&str, usize)> {
    let (rest, n) = id.strip_prefix(PREFIX)?.rsplit_once('-')?;
    Some((rest, n.parse().ok()?))
}

fn malformed() -> CoreError {
    CoreError::Malformed(CoreMessage::MalformedResponse.into())
}

async fn fetch(ctx: &Ctx, url: &str) -> Result<String> {
    let mut last: Option<CoreError> = None;
    for attempt in 0..3u64 {
        match send_proxied(&ctx.http, ctx.http.get(url), None).await {
            Ok(res) => {
                let code = res.status().as_u16();
                if (code == 429 || (500..=504).contains(&code)) && attempt < 2 {
                    last = Some(CoreError::api(code, CoreMessage::ServerBusy));
                } else if !res.status().is_success() {
                    return Err(CoreError::api(code, CoreMessage::RequestFailedCode { code }));
                } else {
                    match res.text().await {
                        Ok(body) => return Ok(body),
                        Err(e) => last = Some(e.into()),
                    }
                }
            }
            Err(e) => last = Some(e.into()),
        }
        tokio::time::sleep(Duration::from_millis(400 * (attempt + 1))).await;
    }
    Err(last.unwrap_or_else(|| CoreError::msg(CoreMessage::RequestFailed)))
}

async fn artists(ctx: &Ctx) -> Result<Arc<Vec<UnreleasedArtist>>> {
    if let Some((_, list)) = ARTISTS.lock().unwrap().as_ref().filter(|(at, _)| at.elapsed() < TTL) {
        return Ok(list.clone());
    }
    let list = parse_artists(&fetch(ctx, ARTISTS_URL).await?);
    if list.is_empty() {
        return Err(malformed());
    }
    let list = Arc::new(list);
    *ARTISTS.lock().unwrap() = Some((Instant::now(), list.clone()));
    Ok(list)
}

async fn sheet(ctx: &Ctx, id: &str) -> Result<Arc<Sheet>> {
    if let Some((_, s)) = PROJECTS.lock().unwrap().iter().find(|(at, s)| s.artist.sheet_id == id && at.elapsed() < TTL) {
        return Ok(s.clone());
    }
    let url = format!("{PROJECT_URL}{}/", enc_component(id));
    let (body, list) = futures::join!(fetch(ctx, &url), artists(ctx));
    let artist = list.ok().and_then(|l| l.iter().find(|a| a.sheet_id == id).cloned());
    let root: Value = serde_json::from_str(&body?)?;
    let mut parsed = parse_sheet(root.as_object().ok_or_else(malformed)?, id, artist);
    let expired = expired_covers(ctx, &parsed).await;
    replace_covers(&mut parsed, &expired);
    let parsed = Arc::new(parsed);
    let mut held = PROJECTS.lock().unwrap();
    held.retain(|(_, s)| s.artist.sheet_id != id);
    held.insert(0, (Instant::now(), parsed.clone()));
    held.truncate(MAX_PROJECTS);
    Ok(parsed)
}

async fn expired_covers(ctx: &Ctx, sheet: &Sheet) -> HashSet<String> {
    let mut suspect: HashSet<String> = sheet.filled().filter_map(|e| e.era.cover.clone()).filter(|u| u.contains(EXPIRING_COVER)).collect();
    let checks = futures::stream::iter(suspect.clone()).map(|url| async move {
        for _ in 0..2 {
            if !ctx.http.get(&url).send().await.is_ok_and(|r| r.status().is_success()) {
                return None;
            }
        }
        Some(url)
    });
    let _ = tokio::time::timeout(COVER_CHECK, checks.buffer_unordered(12).for_each(|alive| {
        if let Some(url) = alive {
            suspect.remove(&url);
        }
        futures::future::ready(())
    }))
    .await;
    suspect
}

fn replace_covers(sheet: &mut Sheet, expired: &HashSet<String>) {
    let image = sheet.artist.image.clone();
    for data in &mut sheet.eras {
        let slots = std::iter::once(&mut data.era.cover).chain(data.entries.iter_mut().map(|e| &mut e.track.artwork));
        for slot in slots.filter(|s| s.as_ref().is_some_and(|u| expired.contains(u))) {
            *slot = image.clone();
        }
    }
}

fn parse_csv(text: &str) -> Vec<Vec<String>> {
    let mut rows = vec![];
    let mut row: Vec<String> = vec![];
    let mut cell = String::new();
    let mut quoted = false;
    let mut it = text.trim_start_matches('\u{feff}').chars().peekable();
    while let Some(c) = it.next() {
        match c {
            '"' if quoted && it.peek() == Some(&'"') => {
                it.next();
                cell.push('"');
            }
            '"' => quoted = !quoted,
            ',' if !quoted => row.push(std::mem::take(&mut cell)),
            '\r' | '\n' if !quoted => {
                if c == '\r' && it.peek() == Some(&'\n') {
                    it.next();
                }
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            c => cell.push(c),
        }
    }
    if !cell.is_empty() || !row.is_empty() {
        row.push(cell);
        rows.push(row);
    }
    rows
}

fn sheet_id_of(url: &str) -> String {
    SHEET.captures(url).map(|c| c[1].to_string()).unwrap_or_else(|| url.trim().to_string())
}

fn image_of(name: &str) -> Option<String> {
    let slug: String = name.to_lowercase().chars().filter(char::is_ascii_alphanumeric).collect();
    (!slug.is_empty()).then(|| format!("{IMAGE_URL}{slug}.jpg"))
}

fn parse_artists(text: &str) -> Vec<UnreleasedArtist> {
    let mut rows = parse_csv(text).into_iter();
    let Some(head) = rows.next() else { return vec![] };
    let col = |k: &str| head.iter().position(|h| h.trim().eq_ignore_ascii_case(k));
    let (Some(name), Some(url)) = (col("name"), col("url")) else { return vec![] };
    rows.filter_map(|r| {
        let name = r.get(name)?.trim().to_string();
        let sheet_id = sheet_id_of(r.get(url)?);
        (!name.is_empty() && !sheet_id.is_empty()).then(|| UnreleasedArtist { image: image_of(&name), sheet_id, name })
    })
    .collect()
}

fn plain_name(s: &str) -> String {
    s.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

fn match_artist<'a>(name: &str, list: &'a [UnreleasedArtist]) -> Option<&'a UnreleasedArtist> {
    let exact = name.trim().to_lowercase();
    let want = plain_name(name);
    if want.is_empty() {
        return None;
    }
    list.iter()
        .find(|a| a.name.to_lowercase() == exact)
        .or_else(|| list.iter().find(|a| plain_name(&a.name) == want))
        .or_else(|| list.iter().find(|a| plain_name(&VARIANT.replace(&a.name, "")) == want))
}

fn audio_url(source: &str) -> Option<String> {
    let source = source.trim();
    if let Some(c) = PILLOWS.captures(source) {
        return Some(format!("https://api.pillows.su/api/download/{}", &c[1]));
    }
    let lower = source.to_lowercase();
    (lower.starts_with("https://") && AUDIO_EXTENSIONS.iter().any(|e| lower.contains(e))).then(|| source.to_string())
}

fn decode(s: &str) -> String {
    let value = |b: u8| match b {
        b'A'..=b'Z' => b - b'A',
        b'a'..=b'z' => b - b'a' + 26,
        b'0'..=b'9' => b - b'0' + 52,
        b'+' => 62,
        _ => 63,
    };
    let (mut out, mut acc, mut bits) = (vec![], 0u32, 0);
    for b in s.bytes().filter(|b| *b != b'=') {
        acc = (acc << 6) | value(b) as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    String::from_utf8(out).unwrap_or_default()
}

fn blocked_project(sheet_id: &str, era: &str) -> bool {
    let (sheet_id, era) = (sheet_id.to_lowercase(), era.to_lowercase());
    BLOCKED_PROJECTS.iter().any(|(s, e)| decode(s) == sheet_id && decode(e) == era)
}

fn blocked_track(id: &str) -> bool {
    let id = id.to_lowercase();
    BLOCKED_TRACKS.iter().any(|t| decode(t) == id)
}

fn duration_ms(raw: &str) -> i64 {
    let clean: String = raw.chars().filter(|c| c.is_ascii_digit() || *c == ':').collect();
    let parts: Option<Vec<i64>> = clean.split(':').map(|p| p.parse().ok()).collect();
    match parts {
        Some(p) if (2..=3).contains(&p.len()) && p.iter().all(|n| *n < 1000) => p.iter().fold(0, |t, n| t * 60 + n) * 1000,
        _ => 0,
    }
}

fn text(o: &Obj, key: &str) -> Option<String> {
    str_of(o, key).map(|s| s.trim().to_string()).filter(|s| !s.is_empty())
}

fn parse_sheet(root: &Obj, id: &str, artist: Option<UnreleasedArtist>) -> Sheet {
    let artist = artist.unwrap_or_else(|| {
        let name = text(root, "name").unwrap_or_else(|| "Unknown".into());
        UnreleasedArtist { sheet_id: id.into(), image: image_of(&name), name }
    });
    let eras = objects(arr_of(root, "eras")).filter_map(|e| parse_era(e, &artist)).collect();
    Sheet { artist, eras }
}

fn parse_era(o: &Obj, artist: &UnreleasedArtist) -> Option<EraData> {
    let name = str_of(o, "name")?;
    if blocked_project(&artist.sheet_id, &name) {
        return None;
    }
    let timeline = arr_of(o, "aka").first().and_then(content).map(|s| s.trim().to_string()).filter(|s| !s.is_empty());
    let cover = text(o, "cover_art").filter(|u| u.starts_with("http"));
    let artwork = cover.clone().or_else(|| artist.image.clone());
    let entries: Vec<Entry> = arr_of(o, "tracks")
        .iter()
        .enumerate()
        .filter_map(|(i, t)| {
            let t = t.as_object()?;
            let id = format!("{PREFIX}{}-{name}-{i}", artist.sheet_id);
            if blocked_track(&id) {
                return None;
            }
            let named = obj_of(t, "name");
            let title = named.and_then(|n| text(n, "title").or_else(|| text(n, "raw"))).or_else(|| text(t, "name")).unwrap_or_else(|| "Unknown".into());
            let source_url = objects(arr_of(t, "links")).find_map(|l| text(l, "url")).unwrap_or_default();
            let quality = text(t, "quality").filter(|q| q != "Not Available").unwrap_or_default();
            let available_length = text(t, "available_length").unwrap_or_default();
            let track = Track {
                id,
                title,
                artists: vec![ArtistRef { id: String::new(), name: artist.name.clone() }],
                album_id: Some(format!("{}/{name}", artist.sheet_id)),
                album_title: Some(name.clone()),
                artwork: artwork.clone(),
                duration_ms: text(t, "track_length").map(|d| duration_ms(&d)).unwrap_or(0),
                explicit: false,
                track_number: Some(i as i32 + 1),
                disc_number: Some(1),
                playable: audio_url(&source_url).is_some(),
                isrc: None,
                release_date: None,
            };
            let info = TrackerInfo {
                sheet_id: artist.sheet_id.clone(),
                artist_name: artist.name.clone(),
                era: name.clone(),
                timeline: timeline.clone().unwrap_or_else(|| "Unreleased".into()),
                description: String::new(),
                source_url,
                category: if quality.is_empty() { available_length.clone() } else { quality.clone() },
                quality,
                available_length,
            };
            Some(Entry { track, info })
        })
        .collect();
    let era = UnreleasedEra {
        timeline,
        description: text(o, "description"),
        cover: artwork,
        track_count: entries.len() as u32,
        available_count: entries.iter().filter(|e| e.track.playable).count() as u32,
        name,
    };
    Some(EraData { era, entries })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Sheet {
        let v = json!({"name": "Tracker", "eras": [
            {"name": "Era - One", "aka": ["(Alt)"], "description": "About", "cover_art": "https://x.test/c.png", "tracks": [
                {"name": {"title": "First", "raw": "First raw"}, "track_length": "2:05", "quality": "Not Available", "available_length": "Full", "links": [{"url": " "}, {"url": "https://pillows.su/f/00ab"}]},
                {"name": {"title": "", "raw": "Raw"}, "track_length": "?:??", "links": []}
            ]},
            {"name": "Empty", "tracks": []}
        ]});
        let artist = UnreleasedArtist { sheet_id: "ab-c".into(), name: "Artist".into(), image: None };
        parse_sheet(v.as_object().unwrap(), "ab-c", Some(artist))
    }

    #[test]
    fn expired_covers_fall_back_to_the_artist() {
        let mut s = sample();
        s.artist.image = Some("https://x.test/a.png".into());
        replace_covers(&mut s, &HashSet::from(["https://x.test/other.png".into()]));
        assert_eq!(s.eras[0].era.cover.as_deref(), Some("https://x.test/c.png"));
        replace_covers(&mut s, &HashSet::from(["https://x.test/c.png".into()]));
        assert_eq!(s.eras[0].era.cover, s.artist.image);
        assert!(s.eras[0].entries.iter().all(|e| e.track.artwork == s.artist.image));
    }

    #[test]
    fn parses_artists_csv() {
        let a = parse_artists("name,url,credit\r\n\"A, \"\"B\"\"\",https://docs.google.com/spreadsheets/d/x_1-2/edit,me\r\nFrank Ocean,franktracker.net,\r\n,none,\r\n");
        assert_eq!(a.len(), 2);
        assert_eq!((a[0].name.as_str(), a[0].sheet_id.as_str()), ("A, \"B\"", "x_1-2"));
        assert_eq!(a[1].image.as_deref(), Some("https://assets.artistgrid.cx/jpg/frankocean.jpg"));
    }

    #[test]
    fn parses_sheet() {
        let s = sample();
        assert_eq!(s.filled().count(), 1);
        let e = &s.eras[0];
        assert_eq!((e.era.track_count, e.era.available_count), (2, 1));
        assert_eq!(e.entries[0].track.id, "tracker-ab-c-Era - One-0");
        assert_eq!(e.entries[0].track.duration_ms, 125_000);
        assert_eq!(e.entries[0].track.album_id.as_deref(), Some("ab-c/Era - One"));
        assert_eq!(e.entries[1].track.title, "Raw");
        assert!(!e.entries[1].track.playable);
        let info = s.info("tracker-ab-c-Era - One-0").unwrap();
        assert_eq!((info.category.as_str(), info.quality.as_str(), info.description.as_str()), ("Full", "", "About"));
        assert_eq!(audio_url(&info.source_url).as_deref(), Some("https://api.pillows.su/api/download/00ab"));
        assert!(s.info("tracker-ab-c-Era - One-9").is_none());
    }

    #[test]
    fn matches_artists_without_partial_hits() {
        let of = |n: &str| UnreleasedArtist { sheet_id: n.into(), name: n.into(), image: None };
        let list = [of("Che"), of("Playboi Carti [Alt]"), of("A$AP Rocky"), of("Taylor Swift [Alt]"), of("Playboi Carti")];
        assert_eq!(match_artist("playboi carti", &list).unwrap().name, "Playboi Carti");
        assert_eq!(match_artist("Taylor Swift", &list).unwrap().name, "Taylor Swift [Alt]");
        assert_eq!(match_artist("A$ap  Rocky", &list).unwrap().name, "A$AP Rocky");
        assert!(match_artist("Cher", &list).is_none());
        assert!(match_artist("!!!", &list).is_none());
    }

    #[test]
    fn hides_blocked() {
        let (sheet_id, era) = (decode(BLOCKED_PROJECTS[0].0), decode(BLOCKED_PROJECTS[0].1));
        assert!(blocked_project(&sheet_id.to_uppercase(), &era));
        assert_eq!(decode(BLOCKED_TRACKS[0]), format!("tracker-{sheet_id}-{era}-5"));
        assert!(!blocked_project(&sheet_id, "other"));
    }

    #[test]
    fn reads_refs_and_links() {
        let r = unreleased_ref("sheet/AC/DC".into()).unwrap();
        assert_eq!((r.sheet_id.as_str(), r.era.as_str()), ("sheet", "AC/DC"));
        assert!(unreleased_ref("pod:1".into()).is_none());
        assert!(unreleased_ref("12345".into()).is_none());
        assert!(audio_url("https://x.com/post/1").is_none());
        assert!(audio_url("http://x.test/a.mp3").is_none());
        assert_eq!(duration_ms("1:00:01"), 3_601_000);
        assert_eq!(duration_ms("?:??"), 0);
    }

    #[test]
    fn stems_are_unique_and_short() {
        let long = format!("tracker-s-{}-1", "あ".repeat(300));
        assert!(safe_stem(&long).len() < 110);
        assert_ne!(safe_stem("tracker-s-あ-1"), safe_stem("tracker-s-い-1"));
        assert_eq!(safe_stem("ep:1.a"), "ep_1_a");
    }

    #[tokio::test]
    #[ignore]
    async fn live() {
        let ctx = Ctx::new(std::env::temp_dir(), "mono-test", String::new(), crate::http::DEFAULT_API_ROOT.into());
        let list = artists(&ctx).await.unwrap();
        let a = match_artist("Frank Ocean", &list).unwrap();
        let began = Instant::now();
        let s = sheet(&ctx, &a.sheet_id).await.unwrap();
        println!("sheet in {:?}, {} covers replaced", began.elapsed(), s.filled().filter(|e| e.era.cover == s.artist.image).count());
        let t = s.eras.iter().flat_map(|e| &e.entries).find(|e| e.track.playable).unwrap();
        let id = t.track.id.clone();
        PROJECTS.lock().unwrap().clear();
        let url = locate(&ctx, &id).await.unwrap().unwrap();
        let res = ctx.http.get(url).header("Range", "bytes=0-0").send().await.unwrap();
        println!("{} artists, {} eras, {id} -> {} {:?}", list.len(), s.eras.len(), res.status(), res.headers().get("content-type"));
        assert!(res.status().is_success());
    }
}
